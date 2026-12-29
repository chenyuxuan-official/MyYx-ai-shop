package cn.mayouye.shop.app;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.fulfillment.DeliveryEmailOutboxHandler;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentCallbackService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.InventoryLogEntity;
import cn.mayouye.shop.infra.persistence.entity.NotificationRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentCallbackLogEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.InventoryLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.NotificationRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentCallbackLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M1-A 5 类真库 MySQL 8 + 真 Redis 7 并发与幂等集成测试（禁止 H2 / 内存假实现）：
 * 1. 仅剩 1 张卡密的多线程并发防超发（FOR UPDATE SKIP LOCKED + 缺货转 OUT_OF_STOCK）；
 * 2. 同订单多线程重复支付回调幂等（SELECT ... FOR UPDATE，只发 1 卡 + 只写 1 条 Outbox）；
 * 3. 相同幂等键并发下单防重单（数据库唯一索引 + 真实价格快照 + 强制 quantity=1）；
 * 4. Outbox 同事务一致性/回滚与脱敏 Mock 发信不重发（严禁日志与 payload 出现明文卡密）；
 * 5. Redis 5s 主动查单冷却与 6 位验证码 60s 冷却/5 次锁定（含真实 Redis 与降级双路径）。
 */
@SpringBootTest
@ActiveProfiles("test")
class M1AConcurrencyIntegrationTest {

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private CategoryMapper categoryMapper;
    @Autowired private ProductBrandMapper productBrandMapper;
    @Autowired private ProductSpecMapper productSpecMapper;
    @Autowired private FulfillmentMethodMapper fulfillmentMethodMapper;
    @Autowired private SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    @Autowired private PaymentMethodMapper paymentMethodMapper;
    @Autowired private SpecPaymentMethodMapper specPaymentMethodMapper;
    @Autowired private VoucherPoolMapper voucherPoolMapper;
    @Autowired private VoucherCodeMapper voucherCodeMapper;
    @Autowired private InventoryLogMapper inventoryLogMapper;
    @Autowired private ShopOrderMapper shopOrderMapper;
    @Autowired private PaymentRecordMapper paymentRecordMapper;
    @Autowired private PaymentCallbackLogMapper paymentCallbackLogMapper;
    @Autowired private OutboxTaskMapper outboxTaskMapper;
    @Autowired private NotificationRecordMapper notificationRecordMapper;
    @Autowired private VoucherInventoryService voucherInventoryService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentConfirmService paymentConfirmService;
    @Autowired private PaymentCallbackService paymentCallbackService;
    @Autowired private PaymentGatewayRegistry paymentGatewayRegistry;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private DeliveryEmailOutboxHandler deliveryEmailOutboxHandler;
    @Autowired private LogMockMailSender logMockMailSender;
    @Autowired private RedisGuardService redisGuardService;
    @Autowired private ZPayConfig zPayConfig;
    @Autowired private PlatformTransactionManager transactionManager;

    private Long specId;
    private Long voucherMethodId;
    private Long zpayPaymentMethodId;
    private Long mockPaymentMethodId;
    private Long poolId;

    @BeforeEach
    void resetDatabaseAndSeedFixture() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Prior outbox async tasks must drain before test reset");
        redisGuardService.setForceDegradedForTest(false);
        logMockMailSender.clearRecords();

        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : new String[] {
            "notification_record",
            "outbox_task",
            "order_status_log",
            "manual_work_order",
            "payment_callback_log",
            "payment_proof",
            "refund_record",
            "payment_record",
            "inventory_log",
            "voucher_code",
            "voucher_pool",
            "shop_order",
            "spec_payment_method",
            "spec_fulfillment_method",
            "fulfillment_method",
            "product_spec",
            "product_brand",
            "category"
        }) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
        // 清理上轮测试插入的 MOCK 支付方式，保留 V1 种子记录
        jdbcTemplate.execute("DELETE FROM payment_method WHERE provider_code = 'MOCK'");
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");

        Instant now = Instant.now();

        CategoryEntity category = new CategoryEntity();
        category.setName("AI 会员代充");
        category.setIconUrl("");
        category.setSortOrder(10);
        category.setStatus("ACTIVE");
        category.setCreatedAt(now);
        category.setUpdatedAt(now);
        categoryMapper.insert(category);

        ProductBrandEntity brand = new ProductBrandEntity();
        brand.setCategoryId(category.getId());
        brand.setName("ChatGPT · OpenAI");
        brand.setSubtitle("真库并发测试品牌");
        brand.setDescription("M1-A 并发与幂等集成测试专用");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setSortOrder(10);
        brand.setStatus("ON_SALE");
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);

        ProductSpecEntity spec = new ProductSpecEntity();
        spec.setBrandId(brand.getId());
        spec.setName("ChatGPT Plus 独享月卡");
        spec.setDescription("自动发卡 + 自定义兑换页");
        spec.setIntro("测试规格");
        spec.setPrice(new BigDecimal("89.00"));
        spec.setCostPrice(new BigDecimal("60.00"));
        spec.setUpstreamCode("GPT-PLUS-TEST");
        spec.setMustRead("请确认账号无活跃订阅");
        spec.setMustReadAck(1);
        spec.setRedeemUrl("https://redeem.example.com/gpt");
        spec.setRedeemBtnText("前往合作兑换页");
        spec.setRedeemGuide("复制卡密后在兑换页粘贴激活");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(10);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        this.specId = spec.getId();

        FulfillmentMethodEntity fm = new FulfillmentMethodEntity();
        fm.setName("卡密自动发货");
        fm.setType("VOUCHER");
        fm.setDescription("付款后即时发卡密");
        fm.setPriceDelta(BigDecimal.ZERO);
        fm.setRequiredFieldsJson("[]");
        fm.setIsActive(1);
        fm.setSortOrder(10);
        fm.setCreatedAt(now);
        fm.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(fm);
        this.voucherMethodId = fm.getId();

        SpecFulfillmentMethodEntity sfm = new SpecFulfillmentMethodEntity();
        sfm.setSpecId(spec.getId());
        sfm.setMethodId(fm.getId());
        sfm.setPriceDeltaOverride(new BigDecimal("10.00")); // 验证非硬编码价格快照：89 + 10 = 99.00
        sfm.setManualStockMode("UNLIMITED");
        sfm.setManualStockQty(0);
        sfm.setIsActive(1);
        sfm.setSortOrder(10);
        specFulfillmentMethodMapper.insert(sfm);

        PaymentMethodEntity zpayPm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY")
                .last("LIMIT 1"));
        assertNotNull(zpayPm, "ZPAY payment_method seed must exist");
        this.zpayPaymentMethodId = zpayPm.getId();

        PaymentMethodEntity mockPm = new PaymentMethodEntity();
        mockPm.setName("模拟聚合支付");
        mockPm.setChannelType("AGGREGATE_PAY");
        mockPm.setProviderCode("MOCK");
        mockPm.setSubChannel("ALIPAY");
        mockPm.setDescription("测试期模拟聚合通道");
        mockPm.setConfigCiphertext("{}");
        mockPm.setKeyVersion(1);
        mockPm.setIsActive(1);
        mockPm.setSortOrder(5);
        mockPm.setCreatedAt(now);
        mockPm.setUpdatedAt(now);
        paymentMethodMapper.insert(mockPm);
        this.mockPaymentMethodId = mockPm.getId();

        SpecPaymentMethodEntity spmZpay = new SpecPaymentMethodEntity();
        spmZpay.setSpecId(spec.getId());
        spmZpay.setPaymentMethodId(zpayPm.getId());
        spmZpay.setIsActive(1);
        spmZpay.setSortOrder(10);
        specPaymentMethodMapper.insert(spmZpay);

        SpecPaymentMethodEntity spmMock = new SpecPaymentMethodEntity();
        spmMock.setSpecId(spec.getId());
        spmMock.setPaymentMethodId(mockPm.getId());
        spmMock.setIsActive(1);
        spmMock.setSortOrder(5);
        specPaymentMethodMapper.insert(spmMock);

        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(spec.getId());
        pool.setName("GPT Plus 并发库存池");
        pool.setLowStockThreshold(5);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        this.poolId = pool.getId();
    }

    @AfterEach
    void awaitOutboxAsyncDrain() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Outbox async tasks must finish before leaving test");
    }

    private String seedCheckoutCode(String email) {
        String hash = orderService.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, java.time.Duration.ofMinutes(10));
        return code;
    }

    /**
     * 场景 ①：仅剩 1 张卡密时，10 笔已创建订单多线程并发支付确认，严防超发（FOR UPDATE SKIP LOCKED），
     * 必须恰好 1 笔 DELIVERED、9 笔 OUT_OF_STOCK + needs_attention=1，且卡密密文可正常解密。
     */
    @Test
    void scenario1_lastSingleVoucherConcurrentConfirmPreventsOversell() throws Exception {
        String onlySecretCode = "GPT-LAST-CARD-2026-ONLY1";
        VoucherCodeEntity seeded = voucherInventoryService.importVoucherCode(
                poolId, "BATCH-LAST-1", onlySecretCode, null);
        // 确保存储在数据库中的是 AES-256-GCM 密文而非明文
        assertFalse(new String(seeded.getCodeCiphertext()).contains(onlySecretCode));

        int concurrency = 10;
        List<OrderService.CreateResponse> createdOrders = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            String buyerEmail = "buyer" + i + "@example.com";
            String verifyCode = seedCheckoutCode(buyerEmail);
            createdOrders.add(orderService.create(
                    new OrderService.CreateRequest(
                            String.valueOf(specId),
                            String.valueOf(voucherMethodId),
                            String.valueOf(zpayPaymentMethodId),
                            1,
                            buyerEmail,
                            true,
                            Map.of(),
                            verifyCode),
                    "idem-oversell-" + i + "-" + UUID.randomUUID()));
        }

        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PaymentConfirmService.ConfirmResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < concurrency; i++) {
                final OrderService.CreateResponse order = createdOrders.get(i);
                final String tradeNo = "ZP-CONC-" + i + "-" + UUID.randomUUID().toString().substring(0, 8);
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return paymentConfirmService.confirm(
                            order.payment().paymentNo(), new BigDecimal("99.00"), tradeNo, "CALLBACK");
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            List<PaymentConfirmService.ConfirmResult> results = new ArrayList<>();
            for (Future<PaymentConfirmService.ConfirmResult> f : futures) {
                results.add(f.get(15, TimeUnit.SECONDS));
            }

            long deliveredCount = results.stream()
                    .filter(r -> r.outcome() == PaymentConfirmService.ConfirmOutcome.DELIVERED)
                    .count();
            long outOfStockCount = results.stream()
                    .filter(r -> r.outcome() == PaymentConfirmService.ConfirmOutcome.OUT_OF_STOCK)
                    .count();

            assertEquals(1L, deliveredCount, "Only 1 order may claim the last voucher");
            assertEquals(concurrency - 1L, outOfStockCount, "All remaining orders must become OUT_OF_STOCK");

            List<VoucherCodeEntity> deliveredVouchers = voucherCodeMapper.selectList(
                    new LambdaQueryWrapper<VoucherCodeEntity>().eq(VoucherCodeEntity::getStatus, "DELIVERED"));
            assertEquals(1, deliveredVouchers.size());
            assertEquals(0L, voucherCodeMapper.countAvailableByPoolId(poolId));

            List<ShopOrderEntity> allOrders = shopOrderMapper.selectList(null);
            long dbCompleted = allOrders.stream()
                    .filter(o -> "COMPLETED".equals(o.getOrderStatus()) && "DELIVERED".equals(o.getFulfillmentStatus()))
                    .count();
            long dbOos = allOrders.stream()
                    .filter(o -> "PAID".equals(o.getOrderStatus())
                            && "OUT_OF_STOCK".equals(o.getFulfillmentStatus())
                            && Integer.valueOf(1).equals(o.getNeedsAttention())
                            && "OUT_OF_STOCK".equals(o.getAttentionReason()))
                    .count();
            assertEquals(1L, dbCompleted);
            assertEquals(concurrency - 1L, dbOos);

            String winnerOrderNo = results.stream()
                    .filter(r -> r.outcome() == PaymentConfirmService.ConfirmOutcome.DELIVERED)
                    .findFirst()
                    .orElseThrow()
                    .orderNo();
            OrderService.Reveal reveal = orderService.reveal(winnerOrderNo);
            assertEquals(onlySecretCode, reveal.voucherCode());
            assertEquals("https://redeem.example.com/gpt", reveal.redeemUrl());
            assertNotNull(orderService.detail(winnerOrderNo).voucherViewedAt());
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 场景 ②：同一订单多线程并发重复 ZPay 支付回调，必须严格幂等：
     * 只分配 1 张卡密、只写 1 条 Outbox、其余 4 张库存保持 AVAILABLE。
     */
    @Test
    void scenario2_duplicatePaymentCallbackConcurrencyIsStrictlyIdempotent() throws Exception {
        for (int i = 1; i <= 5; i++) {
            voucherInventoryService.importVoucherCode(poolId, "BATCH-DUP", "DUP-TEST-VOUCHER-00" + i, null);
        }

        String dupVerifyCode = seedCheckoutCode("dup-buyer@example.com");
        OrderService.CreateResponse created = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "dup-buyer@example.com",
                        true,
                        Map.of(),
                        dupVerifyCode),
                "idem-dup-cb-" + UUID.randomUUID());

        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", zPayConfig.pid());
        params.put("out_trade_no", created.payment().paymentNo());
        params.put("trade_no", "ZP-DUP-TRADE-9001");
        params.put("money", "99.00");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("type", "alipay");
        params.put("sign_type", "MD5");
        params.put("sign", ZPayGatewayAdapter.sign(params, zPayConfig.key()));

        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return paymentCallbackService.verifyZPayCallback(Collections.unmodifiableMap(params));
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            for (Future<Boolean> f : futures) {
                assertTrue(f.get(15, TimeUnit.SECONDS), "Idempotent duplicate callbacks must all return true");
            }

            ShopOrderEntity order = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getOrderNo, created.orderNo()));
            assertEquals("COMPLETED", order.getOrderStatus());
            assertEquals("PAID", order.getPaymentStatus());
            assertEquals("DELIVERED", order.getFulfillmentStatus());

            Long deliveredForOrder = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                    .eq(VoucherCodeEntity::getOrderId, order.getId())
                    .eq(VoucherCodeEntity::getStatus, "DELIVERED"));
            assertEquals(1L, deliveredForOrder, "Must deliver exactly 1 voucher");
            assertEquals(4L, voucherCodeMapper.countAvailableByPoolId(poolId), "Remaining 4 vouchers must stay AVAILABLE");

            Long deliverLogs = inventoryLogMapper.selectCount(new LambdaQueryWrapper<InventoryLogEntity>()
                    .eq(InventoryLogEntity::getOrderId, order.getId())
                    .eq(InventoryLogEntity::getAction, "DELIVER"));
            assertEquals(1L, deliverLogs, "Must record exactly 1 DELIVER inventory log");

            Long outboxCount = outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                    .eq(OutboxTaskEntity::getBusinessId, created.orderNo()));
            assertEquals(1L, outboxCount, "Must create exactly 1 Outbox task");

            List<PaymentCallbackLogEntity> cbLogs = paymentCallbackLogMapper.selectList(
                    new LambdaQueryWrapper<PaymentCallbackLogEntity>()
                            .eq(PaymentCallbackLogEntity::getPaymentNo, created.payment().paymentNo()));
            assertEquals(threads, cbLogs.size());
            assertEquals(1L, cbLogs.stream().filter(l -> "SUCCESS".equals(l.getProcessResult())).count());
            assertEquals(threads - 1L, cbLogs.stream().filter(l -> "DUPLICATE".equals(l.getProcessResult())).count());
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 场景 ③：相同幂等键并发下单防重单，验证数据库唯一索引防并发竞态、价格快照准确且强制 quantity=1。
     */
    @Test
    void scenario3_concurrentOrderCreationWithSameIdempotencyKeyCreatesSingleOrder() throws Exception {
        voucherInventoryService.importVoucherCode(poolId, "BATCH-IDEM", "IDEM-VOUCHER-001", null);

        // 先验证 quantity != 1 被强制拒绝
        BusinessException qtyEx = assertThrows(
                BusinessException.class,
                () -> orderService.create(
                        new OrderService.CreateRequest(
                                String.valueOf(specId),
                                String.valueOf(voucherMethodId),
                                String.valueOf(zpayPaymentMethodId),
                                2,
                                "qty@example.com",
                                true),
                        "idem-qty-reject-" + UUID.randomUUID()));
        assertEquals(ErrorCode.QUANTITY_LIMITED_TO_ONE, qtyEx.errorCode());

        String sharedIdemKey = "idem-shared-" + UUID.randomUUID();
        String sharedVerifyCode = seedCheckoutCode("IDEM-BUYER@EXAMPLE.COM");
        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<OrderService.CreateResponse>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return orderService.create(
                            new OrderService.CreateRequest(
                                    String.valueOf(specId),
                                    String.valueOf(voucherMethodId),
                                    String.valueOf(zpayPaymentMethodId),
                                    1,
                                    "IDEM-BUYER@EXAMPLE.COM",
                                    true,
                                    Map.of(),
                                    sharedVerifyCode),
                            sharedIdemKey,
                            "127.0.0.1");
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            List<OrderService.CreateResponse> responses = new ArrayList<>();
            for (Future<OrderService.CreateResponse> f : futures) {
                responses.add(f.get(15, TimeUnit.SECONDS));
            }

            Set<String> distinctOrderNos = responses.stream()
                    .map(OrderService.CreateResponse::orderNo)
                    .collect(Collectors.toSet());
            Set<String> distinctPaymentNos = responses.stream()
                    .map(r -> r.payment().paymentNo())
                    .collect(Collectors.toSet());

            assertEquals(1, distinctOrderNos.size(), "All concurrent calls must return the same orderNo");
            assertEquals(1, distinctPaymentNos.size(), "All concurrent calls must return the same paymentNo");
            assertEquals("99.00", responses.get(0).totalAmount(), "Server price snapshot must equal 89.00 + 10.00");

            Long orderCount = shopOrderMapper.selectCount(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getIdempotencyKey, sharedIdemKey));
            assertEquals(1L, orderCount);

            ShopOrderEntity persisted = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getIdempotencyKey, sharedIdemKey));
            assertEquals("idem-buyer@example.com", persisted.getEmail());
            assertEquals(1, persisted.getQuantity());
            assertNull(persisted.getUserId());
            assertEquals("https://redeem.example.com/gpt", persisted.getRedeemUrlSnapshot());

            Long paymentCount = paymentRecordMapper.selectCount(new LambdaQueryWrapper<PaymentRecordEntity>()
                    .eq(PaymentRecordEntity::getOrderId, persisted.getId()));
            assertEquals(1L, paymentCount);
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 场景 ④：Outbox 同事务一致性/回滚 + 脱敏 Mock 发信不重发（严禁日志和 Outbox 载荷出现明文卡密）。
     */
    @Test
    void scenario4_outboxSameTransactionRollbackAndRedactedMockMailNoDoubleSend() throws Exception {
        // Part A：同事务写入 shop_order + outbox_task 后抛异常回滚，验证两者原子回滚且 afterCommit 不触发
        String rollbackKey = "EMAIL:ROLLBACK:" + UUID.randomUUID();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        assertThrows(RuntimeException.class, () -> txTemplate.executeWithoutResult(status -> {
            Instant now = Instant.now();
            OutboxTaskEntity task = new OutboxTaskEntity();
            task.setIdempotencyKey(rollbackKey);
            task.setTaskType("SEND_EMAIL");
            task.setBusinessId("ORD-ROLLBACK-TEST");
            task.setPayloadJson("{\"orderId\":999999,\"templateCode\":\"ORDER_DELIVERED\"}");
            task.setStatus("PENDING");
            task.setAttempts(0);
            task.setMaxAttempts(5);
            task.setNextRetryAt(now);
            task.setLastError("");
            task.setCreatedAt(now);
            task.setUpdatedAt(now);
            outboxTaskMapper.insert(task);
            outboxDispatcher.triggerAfterCommit(task.getId());
            throw new RuntimeException("Simulated business failure to verify rollback atomicity");
        }));

        Long rolledBackTaskCount = outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                .eq(OutboxTaskEntity::getIdempotencyKey, rollbackKey));
        assertEquals(0L, rolledBackTaskCount, "Outbox task must roll back with enclosing transaction");
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(5, TimeUnit.SECONDS),
                "Outbox async executor must stay idle after rollback");
        assertTrue(logMockMailSender.recentRedactedRecords().isEmpty(), "afterCommit must not fire on rollback");

        // Part B：正常支付确认提交 -> Outbox 载荷无明文卡密 -> 脱敏 Mock 发信仅发 1 次且日志严禁出现明文卡密
        String secretVoucher = "ULTRA-SECRET-GPT-KEY-987654";
        voucherInventoryService.importVoucherCode(poolId, "BATCH-OUTBOX", secretVoucher, null);

        Logger mailLogger = (Logger) LoggerFactory.getLogger(LogMockMailSender.class);
        ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
        logAppender.start();
        mailLogger.addAppender(logAppender);

        try {
            String outboxVerifyCode = seedCheckoutCode("secret-recipient@example.com");
            OrderService.CreateResponse created = orderService.create(
                    new OrderService.CreateRequest(
                            String.valueOf(specId),
                            String.valueOf(voucherMethodId),
                            String.valueOf(zpayPaymentMethodId),
                            1,
                            "secret-recipient@example.com",
                            true,
                            Map.of(),
                            outboxVerifyCode),
                    "idem-outbox-" + UUID.randomUUID());

            PaymentConfirmService.ConfirmResult confirmResult = paymentConfirmService.confirm(
                    created.payment().paymentNo(), new BigDecimal("99.00"), "ZP-OUTBOX-001", "CALLBACK");
            assertEquals(PaymentConfirmService.ConfirmOutcome.DELIVERED, confirmResult.outcome());
            assertNotNull(confirmResult.outboxTaskId());

            OutboxTaskEntity taskRow = outboxTaskMapper.selectById(confirmResult.outboxTaskId());
            assertNotNull(taskRow);
            assertFalse(taskRow.getPayloadJson().contains(secretVoucher),
                    "Outbox payload_json must NEVER store plaintext voucher code");

            // 等待 afterCommit 异步投递完成（或主动补触发一次确保完成）
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                OutboxTaskEntity latest = outboxTaskMapper.selectById(confirmResult.outboxTaskId());
                if (latest != null && "SUCCEEDED".equals(latest.getStatus())) {
                    break;
                }
                Thread.sleep(50L);
            }
            // 反复调用调度器与处理器模拟重复消费，验证发信级幂等绝不重发
            outboxDispatcher.dispatchTaskById(confirmResult.outboxTaskId());
            outboxDispatcher.dispatchBatch(10);
            deliveryEmailOutboxHandler.handle(outboxTaskMapper.selectById(confirmResult.outboxTaskId()));

            OutboxTaskEntity finalTask = outboxTaskMapper.selectById(confirmResult.outboxTaskId());
            assertEquals("SUCCEEDED", finalTask.getStatus());

            long deliveredMails = logMockMailSender.recentRedactedRecords().stream()
                    .filter(r -> "ORDER_DELIVERED".equals(r.templateCode())
                            && confirmResult.orderId().equals(r.orderId()))
                    .count();
            assertEquals(1L, deliveredMails, "Mock mail sender must send delivery email strictly once");

            Long notifSentCount = notificationRecordMapper.selectCount(new LambdaQueryWrapper<NotificationRecordEntity>()
                    .eq(NotificationRecordEntity::getOrderId, confirmResult.orderId())
                    .eq(NotificationRecordEntity::getTemplateCode, "ORDER_DELIVERED")
                    .eq(NotificationRecordEntity::getStatus, "SENT"));
            assertEquals(1L, notifSentCount);

            ShopOrderEntity updatedOrder = shopOrderMapper.selectById(confirmResult.orderId());
            assertNotNull(updatedOrder.getDeliveryEmailSentAt(), "delivery_email_sent_at must be updated");

            // 校验日志脱敏：所有日志行严禁包含明文卡密或未脱敏完整收件邮箱
            assertFalse(logAppender.list.isEmpty(), "Expected redacted mock mail log output");
            for (ILoggingEvent evt : logAppender.list) {
                String msg = evt.getFormattedMessage();
                assertFalse(msg.contains(secretVoucher), "Log must NEVER contain plaintext voucher code: " + msg);
                assertFalse(msg.contains("secret-recipient@example.com"), "Log must mask recipient email: " + msg);
            }
        } finally {
            mailLogger.detachAppender(logAppender);
        }
    }

    /**
     * 场景 ⑤：Redis 5 秒主动查单冷却与 6 位找回验证码（60s 冷却 + 5 次失败锁定），
     * 同时覆盖真实 Redis 7（vm-test:16379）与本地降级路径。
     */
    @Test
    void scenario5_redisPaySyncCooldownAndRecoveryLockoutWithDegradation() {
        voucherInventoryService.importVoucherCode(poolId, "BATCH-REDIS", "REDIS-VOUCHER-001", null);
        voucherInventoryService.importVoucherCode(poolId, "BATCH-REDIS", "REDIS-VOUCHER-002", null);

        // Part A：验证真实 Redis 7 连通并生效
        assertTrue(redisGuardService.pingRedis(), "Real Redis 7 on vm-test must be reachable and active");
        verifyCooldownAndRecoveryFlow("redis-real-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com");

        // Part B：验证 Redis 不可用时的本地内存平滑降级路径
        redisGuardService.setForceDegradedForTest(true);
        try {
            assertFalse(redisGuardService.pingRedis(), "Degraded mode must bypass real Redis");
            verifyCooldownAndRecoveryFlow("redis-degraded-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com");
        } finally {
            redisGuardService.setForceDegradedForTest(false);
        }
    }

    private void verifyCooldownAndRecoveryFlow(String buyerEmail) {
        String verifyCode = seedCheckoutCode(buyerEmail);
        OrderService.CreateResponse created = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(mockPaymentMethodId),
                        1,
                        buyerEmail,
                        true,
                        Map.of(),
                        verifyCode),
                "idem-redis-" + UUID.randomUUID());

        String paymentNo = created.payment().paymentNo();
        String orderNo = created.orderNo();
        String emailHash = orderService.recoveryEmailHash(buyerEmail);
        String codeKey = orderService.recoveryCodeKey(emailHash, null);

        try {
            // 1. 首次主动查单：拿到 5 秒冷却键，上游此时未付款，返回剩余冷却秒数 > 0
            OrderService.Status firstStatus = orderService.status(orderNo, true);
            assertEquals("PENDING_PAYMENT", firstStatus.orderStatus());
            assertTrue(firstStatus.syncCooldownRemainingSec() > 0 && firstStatus.syncCooldownRemainingSec() <= 5);

            // 2. 模拟上游此时已付款，但在 5 秒冷却期内再次轮询：必须跳过上游调用，防止击穿
            paymentGatewayRegistry.mock().markPaid(paymentNo, "MOCK-TRADE-" + paymentNo, new BigDecimal("99.00"));
            OrderService.Status cooledStatus = orderService.status(orderNo, true);
            assertEquals("PENDING_PAYMENT", cooledStatus.orderStatus(), "Cooldown must prevent immediate upstream query");
            assertTrue(cooledStatus.syncCooldownRemainingSec() > 0);

            // 3. 清除冷却键模拟 5 秒到期后再查：事务外查单命中已付款并经 PaymentConfirmService 自动发卡
            redisGuardService.clearPaySyncCooldownForTest(paymentNo);
            OrderService.Status syncedStatus = orderService.status(orderNo, true);
            assertEquals("COMPLETED", syncedStatus.orderStatus());
            assertEquals("PAID", syncedStatus.paymentStatus());
            assertEquals("DELIVERED", syncedStatus.fulfillmentStatus());
            assertTrue(syncedStatus.canRevealDelivery());

            // 4. 邮箱找回 6 位验证码：60 秒发送冷却
            orderService.sendCode(buyerEmail, null);
            String realCode = redisGuardService.getRecoveryCode(codeKey);
            assertNotNull(realCode);
            assertTrue(realCode.matches("^\\d{6}$"), "Recovery code must be 6 numeric digits");

            BusinessException cooldownEx = assertThrows(
                    BusinessException.class, () -> orderService.sendCode(buyerEmail, null));
            assertEquals(ErrorCode.TOO_MANY_REQUESTS, cooldownEx.errorCode());

            // 5. 连续 5 次输错验证码触发锁定（前 4 次 10004，第 5 次 10002 锁定）
            String wrongCode = "000000".equals(realCode) ? "111111" : "000000";
            for (int attempt = 1; attempt <= 4; attempt++) {
                BusinessException ex = assertThrows(
                        BusinessException.class, () -> orderService.verifyCode(buyerEmail, wrongCode, null));
                assertEquals(ErrorCode.INVALID_VERIFY_CODE, ex.errorCode());
            }
            BusinessException lockEx = assertThrows(
                    BusinessException.class, () -> orderService.verifyCode(buyerEmail, wrongCode, null));
            assertEquals(ErrorCode.TOO_MANY_REQUESTS, lockEx.errorCode());

            // 锁定期间即使输入正确验证码也必须拦截
            BusinessException stillLockedEx = assertThrows(
                    BusinessException.class, () -> orderService.verifyCode(buyerEmail, realCode, null));
            assertEquals(ErrorCode.TOO_MANY_REQUESTS, stillLockedEx.errorCode());

            // 6. 清理锁定后验证正确验证码可一次通过并找回订单，且用完即焚
            redisGuardService.clearRecoveryAllForTest(emailHash, codeKey);
            orderService.sendCode(buyerEmail, null);
            String freshCode = redisGuardService.getRecoveryCode(codeKey);
            List<OrderService.Summary> recovered = orderService.verifyCode(buyerEmail, freshCode, null);
            assertFalse(recovered.isEmpty());
            assertTrue(recovered.stream().anyMatch(s -> orderNo.equals(s.orderNo())));

            BusinessException replayEx = assertThrows(
                    BusinessException.class, () -> orderService.verifyCode(buyerEmail, freshCode, null));
            assertEquals(ErrorCode.INVALID_VERIFY_CODE, replayEx.errorCode());
        } finally {
            redisGuardService.clearPaySyncCooldownForTest(paymentNo);
            redisGuardService.clearRecoveryAllForTest(emailHash, codeKey);
        }
    }
}
