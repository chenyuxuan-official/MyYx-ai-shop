package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 针对代充-QA 独立验收全部 P0 / P1 / P2 缺陷的真库 MySQL 8 + 真 Redis 7 回归测试：
 * - P0：同幂等键异参重放与已付订单重放均返回 409，禁止签发原单 Token/Cookie；
 * - P1-1：找回接口 IP 小时限流 + 单邮箱小时上限 + 并发 Lua 原子消费验证码（严格仅 1 路成功）；
 * - P1-2：Outbox 末次领取崩溃租约过期自动转 DEAD + 过期执行者 CAS 防覆写 + 过期租约拒发邮件；
 * - P1-3：真实签名回调与主动查单金额不符均拒发并落单 needs_attention=1 / AMOUNT_MISMATCH；伪造签名不污染订单；
 * - P2：真实支付确认同事务整体回滚、关单后到账 EXCEPTION/PAID_AFTER_CANCEL、Redis 自然过期与真实断连降级。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class M1AQaRegressionIntegrationTest {

    @Autowired private MockMvc mockMvc;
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

    private Long specId1;
    private Long specId2;
    private Long voucherMethodId;
    private Long zpayPaymentMethodId;
    private Long poolId1;
    private Long poolId2;

    @BeforeEach
    void resetAndSeed() {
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
        brand.setSubtitle("QA 回归测试品牌");
        brand.setDescription("M1-A QA P0/P1/P2 回归验证");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setSortOrder(10);
        brand.setStatus("ON_SALE");
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);

        ProductSpecEntity s1 = createSpec(brand.getId(), "ChatGPT Plus 月卡", new BigDecimal("89.00"), now);
        ProductSpecEntity s2 = createSpec(brand.getId(), "ChatGPT Plus 季卡", new BigDecimal("249.00"), now);
        this.specId1 = s1.getId();
        this.specId2 = s2.getId();

        FulfillmentMethodEntity fm = new FulfillmentMethodEntity();
        fm.setName("卡密自动发货");
        fm.setType("VOUCHER");
        fm.setDescription("付款即发");
        fm.setPriceDelta(BigDecimal.ZERO);
        fm.setRequiredFieldsJson("[]");
        fm.setIsActive(1);
        fm.setSortOrder(10);
        fm.setCreatedAt(now);
        fm.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(fm);
        this.voucherMethodId = fm.getId();

        PaymentMethodEntity zpayPm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY")
                .last("LIMIT 1"));
        assertNotNull(zpayPm);
        this.zpayPaymentMethodId = zpayPm.getId();

        for (Long sid : new Long[] {specId1, specId2}) {
            SpecFulfillmentMethodEntity sfm = new SpecFulfillmentMethodEntity();
            sfm.setSpecId(sid);
            sfm.setMethodId(fm.getId());
            sfm.setPriceDeltaOverride(null);
            sfm.setManualStockMode("UNLIMITED");
            sfm.setManualStockQty(0);
            sfm.setIsActive(1);
            sfm.setSortOrder(10);
            specFulfillmentMethodMapper.insert(sfm);

            SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
            spm.setSpecId(sid);
            spm.setPaymentMethodId(zpayPm.getId());
            spm.setIsActive(1);
            spm.setSortOrder(10);
            specPaymentMethodMapper.insert(spm);
        }

        VoucherPoolEntity p1 = createPool(specId1, "QA-Pool-1", now);
        VoucherPoolEntity p2 = createPool(specId2, "QA-Pool-2", now);
        this.poolId1 = p1.getId();
        this.poolId2 = p2.getId();

        voucherInventoryService.importVoucherCode(poolId1, "BATCH-QA", "QA-CODE-101", null);
        voucherInventoryService.importVoucherCode(poolId1, "BATCH-QA", "QA-CODE-102", null);
        voucherInventoryService.importVoucherCode(poolId2, "BATCH-QA", "QA-CODE-201", null);
    }

    @AfterEach
    void awaitOutboxAsyncDrain() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Outbox async tasks must finish before leaving test");
    }

    @Test
    void p0_idempotencyKeyMismatchAndPaidReplayReturns409WithoutIssuingCredentials() throws Exception {
        String idemKey = "idem-p0-" + UUID.randomUUID();
        String victimCode = seedCheckoutCode("victim@example.com");
        String originalBody = """
                {
                  "specId": "%d",
                  "fulfillmentMethodId": "%d",
                  "paymentMethodId": "%d",
                  "quantity": 1,
                  "email": "victim@example.com",
                  "emailVerifyCode": "%s",
                  "mustReadAck": true
                }
                """.formatted(specId1, voucherMethodId, zpayPaymentMethodId, victimCode);

        // 1. 原始下单成功签发 Cookie 与 Token
        mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(originalBody))
                .andExpect(status().isCreated())
                .andExpect(header().string("Set-Cookie", containsString("shop_order_ctx=")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderAccessToken", not(emptyOrNullString())));

        // 2. 换邮箱重放同幂等键 -> 必须 409，绝不签发 Cookie 或 Token
        String differentEmailBody = originalBody.replace("victim@example.com", "attacker@example.com");
        mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentEmailBody))
                .andExpect(status().isConflict())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.code").value(ErrorCode.IDEMPOTENCY_CONFLICT.code()))
                .andExpect(jsonPath("$.data").doesNotExist());

        // 3. 换规格重放同幂等键 -> 必须 409，绝不签发 Cookie 或 Token
        String differentSpecBody = """
                {
                  "specId": "%d",
                  "fulfillmentMethodId": "%d",
                  "paymentMethodId": "%d",
                  "quantity": 1,
                  "email": "victim@example.com",
                  "emailVerifyCode": "%s",
                  "mustReadAck": true
                }
                """.formatted(specId2, voucherMethodId, zpayPaymentMethodId, victimCode);
        mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentSpecBody))
                .andExpect(status().isConflict())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.code").value(ErrorCode.IDEMPOTENCY_CONFLICT.code()))
                .andExpect(jsonPath("$.data").doesNotExist());

        // 4. 订单支付完成后即使同参重放旧幂等键 -> 也必须 409，禁止重签已交付订单凭证
        ShopOrderEntity persisted = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getIdempotencyKey, idemKey));
        PaymentRecordEntity payRec = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getOrderId, persisted.getId()));
        PaymentConfirmService.ConfirmResult paid = paymentConfirmService.confirm(
                payRec.getPaymentNo(), new BigDecimal("89.00"), "ZP-P0-PAID-1", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.DELIVERED, paid.outcome());

        mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(originalBody))
                .andExpect(status().isConflict())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.code").value(ErrorCode.IDEMPOTENCY_CONFLICT.code()));

        // 5. 并发异参同幂等键竞态（DuplicateKeyException 回查路径）：异参方必须收到 IDEMPOTENCY_CONFLICT
        String raceKey = "idem-p0-race-" + UUID.randomUUID();
        String aliceCode = seedCheckoutCode("alice-race@example.com");
        String bobCode = seedCheckoutCode("bob-race@example.com");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger successCount = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final String email = (i % 2 == 0) ? "alice-race@example.com" : "bob-race@example.com";
                final String verifyCode = (i % 2 == 0) ? aliceCode : bobCode;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        orderService.create(
                                new OrderService.CreateRequest(
                                        String.valueOf(specId1),
                                        String.valueOf(voucherMethodId),
                                        String.valueOf(zpayPaymentMethodId),
                                        1,
                                        email,
                                        true,
                                        Map.of(),
                                        verifyCode),
                                raceKey);
                        successCount.incrementAndGet();
                    } catch (BusinessException ex) {
                        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, ex.errorCode());
                        conflictCount.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        fail("Interrupted");
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
            assertEquals(4, successCount.get(), "Only threads matching winning email may succeed");
            assertEquals(4, conflictCount.get(), "All mismatched-email threads must get 409 IDEMPOTENCY_CONFLICT");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void p1_recoveryRateLimitsIpAndEmailHourlyAndAtomicConcurrentVerify() throws Exception {
        assertTrue(redisGuardService.pingRedis(), "Real Redis 7 must be active for P1-1 regression");

        // 1. 单邮箱每小时上限（5 次）
        String hourlyEmail = "hourly-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String hourlyEmailHash = orderService.recoveryEmailHash(hourlyEmail);
        String hourlyCodeKey = orderService.recoveryCodeKey(hourlyEmailHash, null);
        try {
            for (int i = 1; i <= 5; i++) {
                orderService.sendCode(hourlyEmail, null, "");
                // 仅清除 60s 冷却以隔离测试小时配额
                redisGuardService.deleteKey("recovery:cd:" + hourlyEmailHash);
            }
            BusinessException hourEx = assertThrows(
                    BusinessException.class, () -> orderService.sendCode(hourlyEmail, null, ""));
            assertEquals(ErrorCode.TOO_MANY_REQUESTS, hourEx.errorCode());
        } finally {
            redisGuardService.clearRecoveryAllForTest(hourlyEmailHash, hourlyCodeKey);
        }

        // 2. IP 每小时限流（20 次）
        String testIp = "203.0.113." + (10 + (int) (System.nanoTime() % 200));
        String ipHash = orderService.recoveryIpHash(testIp);
        List<String> createdHashes = new ArrayList<>();
        try {
            for (int i = 1; i <= 20; i++) {
                String e = "ip-" + i + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
                createdHashes.add(orderService.recoveryEmailHash(e));
                orderService.sendCode(e, null, testIp);
            }
            String extraEmail = "ip-21-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com";
            BusinessException ipEx = assertThrows(
                    BusinessException.class, () -> orderService.sendCode(extraEmail, null, testIp));
            assertEquals(ErrorCode.TOO_MANY_REQUESTS, ipEx.errorCode());
        } finally {
            redisGuardService.clearRecoveryIpLimitForTest(ipHash);
            for (String h : createdHashes) {
                redisGuardService.clearRecoveryAllForTest(h, orderService.recoveryCodeKey(h, null));
            }
        }

        // 3. 并发核验同一个有效 6 位验证码：Lua 原子消费，严格仅 1 个线程成功
        String concEmail = "atomic-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String concHash = orderService.recoveryEmailHash(concEmail);
        String concCodeKey = orderService.recoveryCodeKey(concHash, null);
        try {
            orderService.sendCode(concEmail, null, "");
            String validCode = redisGuardService.getRecoveryCode(concCodeKey);
            assertNotNull(validCode);

            int threads = 10;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger wins = new AtomicInteger();
            AtomicInteger losses = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        try {
                            assertTrue(start.await(5, TimeUnit.SECONDS));
                            orderService.verifyCode(concEmail, validCode, null);
                            wins.incrementAndGet();
                        } catch (BusinessException ex) {
                            losses.incrementAndGet();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            fail("Interrupted");
                        }
                    }));
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                start.countDown();
                for (Future<?> f : futures) {
                    f.get(15, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
            assertEquals(1, wins.get(), "Exactly 1 concurrent thread may consume a one-time recovery code");
            assertEquals(threads - 1, losses.get());
        } finally {
            redisGuardService.clearRecoveryAllForTest(concHash, concCodeKey);
        }
    }

    @Test
    void p1_outboxLastAttemptLeaseExpiryTransitionsToDeadAndStaleWorkerCannotOverwrite() {
        Instant now = Instant.now();

        // 1. 末次领取后进程崩溃（attempts=5, max_attempts=5, status=PROCESSING, locked_until 已过期）-> 自动转 DEAD
        OutboxTaskEntity exhausted = new OutboxTaskEntity();
        exhausted.setIdempotencyKey("DEAD-CRASH-" + UUID.randomUUID());
        exhausted.setTaskType("SEND_EMAIL");
        exhausted.setBusinessId("ORD-CRASH-DEAD");
        exhausted.setPayloadJson("{\"orderId\":999999,\"templateCode\":\"ORDER_DELIVERED\"}");
        exhausted.setStatus("PROCESSING");
        exhausted.setAttempts(5);
        exhausted.setMaxAttempts(5);
        exhausted.setNextRetryAt(now.minusSeconds(120));
        exhausted.setLockedBy("worker-crashed:dead01");
        exhausted.setLockedUntil(now.minusSeconds(10));
        exhausted.setLastError("");
        exhausted.setCreatedAt(now.minusSeconds(180));
        exhausted.setUpdatedAt(now.minusSeconds(60));
        outboxTaskMapper.insert(exhausted);

        outboxDispatcher.dispatchBatch(10);
        OutboxTaskEntity afterSweep = outboxTaskMapper.selectById(exhausted.getId());
        assertEquals("DEAD", afterSweep.getStatus(), "Expired exhausted PROCESSING task must transition to DEAD");
        assertNull(afterSweep.getLockedBy());
        assertNull(afterSweep.getLockedUntil());
        assertEquals(0L, outboxTaskMapper.countBacklog());

        // 2. 租约过期被新执行者接管后，旧执行者无法覆写状态，且过期租约在 Handler 中拒绝发信
        OrderService.CreateResponse created = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId1),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "lease-test@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("lease-test@example.com")),
                "idem-lease-" + UUID.randomUUID());
        ShopOrderEntity order = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, created.orderNo()));

        OutboxTaskEntity leased = new OutboxTaskEntity();
        leased.setIdempotencyKey("LEASE-FENCE-" + UUID.randomUUID());
        leased.setTaskType("SEND_EMAIL");
        leased.setBusinessId(order.getOrderNo());
        leased.setPayloadJson("{\"orderId\":" + order.getId() + ",\"templateCode\":\"ORDER_OUT_OF_STOCK\"}");
        leased.setStatus("PROCESSING");
        leased.setAttempts(1);
        leased.setMaxAttempts(5);
        leased.setNextRetryAt(now.minusSeconds(60));
        leased.setLockedBy("worker-stale:old001");
        leased.setLockedUntil(now.minusSeconds(5));
        leased.setLastError("");
        leased.setCreatedAt(now.minusSeconds(90));
        leased.setUpdatedAt(now.minusSeconds(60));
        outboxTaskMapper.insert(leased);

        // 过期租约执行者进 Handler 必须被拦截，不得发信
        deliveryEmailOutboxHandler.handle(leased);
        assertTrue(logMockMailSender.recentRedactedRecords().isEmpty(), "Expired lease worker must not send email");

        // 新执行者接管并完成任务
        assertTrue(outboxDispatcher.dispatchTaskById(leased.getId()));
        OutboxTaskEntity succeeded = outboxTaskMapper.selectById(leased.getId());
        assertEquals("SUCCEEDED", succeeded.getStatus());
        assertEquals(1, logMockMailSender.recentRedactedRecords().size());

        // 旧执行者迟到回写失败或成功均返回 false，不能覆写 SUCCEEDED
        assertFalse(outboxDispatcher.markFailedOrDead(leased.getId(), "worker-stale:old001", 1, 5, "stale fail"));
        assertFalse(outboxDispatcher.markSucceeded(leased.getId(), "worker-stale:old001"));
        assertEquals("SUCCEEDED", outboxTaskMapper.selectById(leased.getId()).getStatus());
    }

    @Test
    void p1_amountMismatchOnSignedCallbackAndActiveSyncFlagsOrderAndRefusesDelivery() {
        // 1. 伪造签名 + 金额不符：仅记 REJECTED_SIGN，不得污染订单 needs_attention
        OrderService.CreateResponse order1 = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId1),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "amt1@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("amt1@example.com")),
                "idem-amt-forged-" + UUID.randomUUID());
        Map<String, String> forged = new LinkedHashMap<>();
        forged.put("pid", zPayConfig.pid());
        forged.put("out_trade_no", order1.payment().paymentNo());
        forged.put("trade_no", "ZP-FORGED-1");
        forged.put("money", "1.00");
        forged.put("trade_status", "TRADE_SUCCESS");
        forged.put("sign_type", "MD5");
        forged.put("sign", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        assertFalse(paymentCallbackService.verifyZPayCallback(forged));

        ShopOrderEntity dbOrder1 = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, order1.orderNo()));
        assertEquals(0, dbOrder1.getNeedsAttention(), "Forged signature must not flag order needs_attention");

        // 2. 真实合法签名 + 金额不符（1.00 vs 89.00）：拒发并写入 AMOUNT_MISMATCH 待处理标记
        Map<String, String> signedWrongAmt = new LinkedHashMap<>();
        signedWrongAmt.put("pid", zPayConfig.pid());
        signedWrongAmt.put("out_trade_no", order1.payment().paymentNo());
        signedWrongAmt.put("trade_no", "ZP-WRONG-AMT-1");
        signedWrongAmt.put("money", "1.00");
        signedWrongAmt.put("trade_status", "TRADE_SUCCESS");
        signedWrongAmt.put("type", "alipay");
        signedWrongAmt.put("sign_type", "MD5");
        signedWrongAmt.put("sign", ZPayGatewayAdapter.sign(signedWrongAmt, zPayConfig.key()));

        assertFalse(paymentCallbackService.verifyZPayCallback(signedWrongAmt));

        ShopOrderEntity flagged1 = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, order1.orderNo()));
        assertEquals("PENDING_PAYMENT", flagged1.getOrderStatus());
        assertEquals("NOT_STARTED", flagged1.getFulfillmentStatus());
        assertEquals(1, flagged1.getNeedsAttention());
        assertEquals("AMOUNT_MISMATCH", flagged1.getAttentionReason());
        assertEquals(2L, voucherCodeMapper.countAvailableByPoolId(poolId1), "Must not deduct voucher on mismatch");

        PaymentCallbackLogEntity cbLog = paymentCallbackLogMapper.selectOne(
                new LambdaQueryWrapper<PaymentCallbackLogEntity>()
                        .eq(PaymentCallbackLogEntity::getPaymentNo, order1.payment().paymentNo())
                        .eq(PaymentCallbackLogEntity::getProcessResult, "REJECTED_AMOUNT")
                        .last("LIMIT 1"));
        assertNotNull(cbLog);
        assertEquals(1, cbLog.getSignatureValid());
        assertEquals(0, cbLog.getAmountValid());

        // 3. 主动查单路径金额不符：OrderService.status 不抛 500、拒发并落单 AMOUNT_MISMATCH
        OrderService.CreateResponse order2 = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId1),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "amt2@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("amt2@example.com")),
                "idem-amt-sync-" + UUID.randomUUID());
        String p2 = order2.payment().paymentNo();
        paymentGatewayRegistry.mock().markPaid(p2, "MOCK-WRONG-AMT", new BigDecimal("0.01"));
        try {
            OrderService.Status st = orderService.status(order2.orderNo(), true);
            assertEquals("PENDING_PAYMENT", st.orderStatus());
            assertFalse(st.canRevealDelivery());

            ShopOrderEntity flagged2 = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getOrderNo, order2.orderNo()));
            assertEquals(1, flagged2.getNeedsAttention());
            assertEquals("AMOUNT_MISMATCH", flagged2.getAttentionReason());
            assertEquals(2L, voucherCodeMapper.countAvailableByPoolId(poolId1));
        } finally {
            redisGuardService.clearPaySyncCooldownForTest(p2);
        }
    }

    @Test
    void p2_realPaymentConfirmRollbackPaidAfterCancelAndRedisNaturalExpiryAndRealDisconnectFallback() throws Exception {
        // 1. 真实支付确认链路同事务回滚（支付流水 + 卡密 + inventory_log + outbox_task 整体原子回滚）
        OrderService.CreateResponse orderRb = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId1),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "rollback-real@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("rollback-real@example.com")),
                "idem-real-rb-" + UUID.randomUUID());
        long availBefore = voucherCodeMapper.countAvailableByPoolId(poolId1);

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> txTemplate.executeWithoutResult(status -> {
            PaymentConfirmService.ConfirmResult res = paymentConfirmService.confirm(
                    orderRb.payment().paymentNo(), new BigDecimal("89.00"), "ZP-RB-1", "CALLBACK");
            assertEquals(PaymentConfirmService.ConfirmOutcome.DELIVERED, res.outcome());
            throw new IllegalStateException("Injected post-confirm failure to verify atomic rollback");
        }));

        ShopOrderEntity afterRb = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, orderRb.orderNo()));
        PaymentRecordEntity payAfterRb = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, orderRb.payment().paymentNo()));
        assertEquals("PENDING_PAYMENT", afterRb.getOrderStatus());
        assertEquals("UNPAID", afterRb.getPaymentStatus());
        assertEquals("NOT_STARTED", afterRb.getFulfillmentStatus());
        assertEquals("PENDING", payAfterRb.getStatus());
        assertEquals(availBefore, voucherCodeMapper.countAvailableByPoolId(poolId1));
        assertEquals(0L, inventoryLogMapper.selectCount(new LambdaQueryWrapper<InventoryLogEntity>()
                .eq(InventoryLogEntity::getOrderId, afterRb.getId())));
        assertEquals(0L, outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                .eq(OutboxTaskEntity::getBusinessId, orderRb.orderNo())));
        assertTrue(logMockMailSender.recentRedactedRecords().isEmpty());

        // 2. 关单后收到付款：转 EXCEPTION + PAID_AFTER_CANCEL，绝不自动发卡
        afterRb.setOrderStatus("CANCELLED");
        shopOrderMapper.updateById(afterRb);
        PaymentConfirmService.ConfirmResult latePay = paymentConfirmService.confirm(
                orderRb.payment().paymentNo(), new BigDecimal("89.00"), "ZP-LATE-1", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.PAID_AFTER_CANCEL, latePay.outcome());
        ShopOrderEntity afterLate = shopOrderMapper.selectById(afterRb.getId());
        assertEquals("EXCEPTION", afterLate.getOrderStatus());
        assertEquals("PAID", afterLate.getPaymentStatus());
        assertEquals("NOT_STARTED", afterLate.getFulfillmentStatus());
        assertEquals(1, afterLate.getNeedsAttention());
        assertEquals("PAID_AFTER_CANCEL", afterLate.getAttentionReason());
        assertEquals(availBefore, voucherCodeMapper.countAvailableByPoolId(poolId1));

        // 3. Redis 短 TTL 自然过期实测（不手动删键）
        String naturalKey = "nat-exp-" + UUID.randomUUID().toString().substring(0, 8);
        assertTrue(redisGuardService.tryAcquirePaySyncCooldown(naturalKey, Duration.ofSeconds(1)));
        assertFalse(redisGuardService.tryAcquirePaySyncCooldown(naturalKey, Duration.ofSeconds(1)));
        Thread.sleep(1300L);
        assertTrue(redisGuardService.tryAcquirePaySyncCooldown(naturalKey, Duration.ofSeconds(1)),
                "Real Redis cooldown key must expire naturally after TTL");
        redisGuardService.clearPaySyncCooldownForTest(naturalKey);

        // 4. 真实 Redis 不可达连接自动降级（非 forceDegraded 标志，而是真实连接异常触发降级）
        RedisStandaloneConfiguration badConfig = new RedisStandaloneConfiguration("127.0.0.1", 1);
        LettuceClientConfiguration clientCfg = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(250))
                .build();
        LettuceConnectionFactory badFactory = new LettuceConnectionFactory(badConfig, clientCfg);
        badFactory.afterPropertiesSet();
        try {
            StringRedisTemplate badTemplate = new StringRedisTemplate(badFactory);
            badTemplate.afterPropertiesSet();
            ObjectProvider<StringRedisTemplate> provider = new ObjectProvider<>() {
                @Override public StringRedisTemplate getObject(Object... args) { return badTemplate; }
                @Override public StringRedisTemplate getIfAvailable() { return badTemplate; }
                @Override public StringRedisTemplate getIfUnique() { return badTemplate; }
                @Override public StringRedisTemplate getObject() { return badTemplate; }
            };
            RedisGuardService realDisconnectGuard = new RedisGuardService(provider, true);
            assertFalse(realDisconnectGuard.pingRedis());
            assertTrue(realDisconnectGuard.tryAcquirePaySyncCooldown("disconnect-cd", Duration.ofSeconds(5)));
            assertFalse(realDisconnectGuard.tryAcquirePaySyncCooldown("disconnect-cd", Duration.ofSeconds(5)));
            realDisconnectGuard.storeRecoveryCode("disc:key", "654321", Duration.ofMinutes(1));
            assertTrue(realDisconnectGuard.consumeRecoveryCodeIfMatches("disc:key", "654321"));
            assertFalse(realDisconnectGuard.consumeRecoveryCodeIfMatches("disc:key", "654321"));
        } finally {
            badFactory.destroy();
        }
    }

    private ProductSpecEntity createSpec(Long brandId, String name, BigDecimal price, Instant now) {
        ProductSpecEntity spec = new ProductSpecEntity();
        spec.setBrandId(brandId);
        spec.setName(name);
        spec.setDescription("QA 回归规格");
        spec.setIntro("详情");
        spec.setPrice(price);
        spec.setCostPrice(new BigDecimal("50.00"));
        spec.setUpstreamCode("QA-UPSTREAM");
        spec.setMustRead("购买须知");
        spec.setMustReadAck(1);
        spec.setRedeemUrl("https://redeem.example.com/");
        spec.setRedeemBtnText("去兑换");
        spec.setRedeemGuide("复制卡密兑换");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(10);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        return spec;
    }

    private VoucherPoolEntity createPool(Long specId, String name, Instant now) {
        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(specId);
        pool.setName(name);
        pool.setLowStockThreshold(1);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        return pool;
    }

    private String seedCheckoutCode(String email) {
        String hash = orderService.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, Duration.ofMinutes(10));
        return code;
    }
}
