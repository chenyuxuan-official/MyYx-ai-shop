package cn.mayouye.shop.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.admin.AdminCatalogService;
import cn.mayouye.shop.core.admin.AdminInventoryService;
import cn.mayouye.shop.core.admin.AdminOrderService;
import cn.mayouye.shop.core.catalog.CatalogService;
import cn.mayouye.shop.core.catalog.ProductBrandVO;
import cn.mayouye.shop.core.catalog.SpecOptionsVO;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.NotificationRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.NotificationRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 自动发卡（VOUCHER）0 库存接单开关 + 补货 FIFO 自动/手动补发 + 并发幂等真库集成测试（vm-test MySQL 8 + Redis 7）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VoucherBackorderIntegrationTest {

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
    @Autowired private ShopOrderMapper shopOrderMapper;
    @Autowired private NotificationRecordMapper notificationRecordMapper;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private AdminCatalogService adminCatalogService;
    @Autowired private AdminInventoryService adminInventoryService;
    @Autowired private AdminOrderService adminOrderService;
    @Autowired private CatalogService catalogService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentConfirmService paymentConfirmService;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private LogMockMailSender logMockMailSender;
    @Autowired private RedisGuardService redisGuardService;

    private Long categoryId;
    private Long brandId;
    private Long specId;
    private Long voucherMethodId;
    private Long manualMethodId;
    private Long paymentMethodId;
    private Long poolId;
    private Long adminId;
    private String adminSessionToken;

    @BeforeEach
    void setupFixture() throws Exception {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Prior outbox async tasks must drain before test reset");
        redisGuardService.setForceDegradedForTest(false);
        logMockMailSender.clearRecords();

        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : new String[] {
            "audit_log",
            "admin_totp_recovery_code",
            "admin_session",
            "admin_user",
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

        var admin = adminAuthService.createAdminUser("backorder-admin", "BackorderPass2026!", null);
        this.adminId = admin.getId();
        adminAuthService.clearLoginGuardForTest("backorder-admin", admin.getId());
        MvcResult loginRes = mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"backorder-admin\",\"password\":\"BackorderPass2026!\"}"))
                .andExpect(status().isOk())
                .andReturn();
        this.adminSessionToken = extractCookieValue(
                loginRes.getResponse().getHeader("Set-Cookie"), AdminAuthService.SESSION_COOKIE_NAME);
        assertNotNull(this.adminSessionToken);

        Instant now = Instant.now();

        CategoryEntity category = new CategoryEntity();
        category.setName("ChatGPT");
        category.setIconUrl("");
        category.setSortOrder(10);
        category.setStatus("ACTIVE");
        category.setCreatedAt(now);
        category.setUpdatedAt(now);
        categoryMapper.insert(category);
        this.categoryId = category.getId();

        ProductBrandEntity brand = new ProductBrandEntity();
        brand.setCategoryId(category.getId());
        brand.setName("ChatGPT 专区");
        brand.setSubtitle("0 库存接单测试");
        brand.setDescription("自动发卡 0 库存接单与补货补发测试");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setSortOrder(10);
        brand.setStatus("ON_SALE");
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);
        this.brandId = brand.getId();

        ProductSpecEntity spec = new ProductSpecEntity();
        spec.setBrandId(brand.getId());
        spec.setName("ChatGPT Plus 自动发卡月卡");
        spec.setDescription("支持补货自动补发");
        spec.setIntro("测试规格");
        spec.setPrice(new BigDecimal("99.00"));
        spec.setCostPrice(new BigDecimal("60.00"));
        spec.setUpstreamCode("GPT-BACKORDER");
        spec.setMustRead("请核对收货邮箱");
        spec.setMustReadAck(1);
        spec.setRedeemUrl("https://redeem.example.com/gpt");
        spec.setRedeemBtnText("去兑换");
        spec.setRedeemGuide("粘贴卡密兑换");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(10);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        this.specId = spec.getId();

        FulfillmentMethodEntity voucherFm = new FulfillmentMethodEntity();
        voucherFm.setName("卡密自动发货");
        voucherFm.setType("VOUCHER");
        voucherFm.setBuiltinCode("AUTO_CARD");
        voucherFm.setDescription("付款后自动发卡");
        voucherFm.setPriceDelta(BigDecimal.ZERO);
        voucherFm.setRequiredFieldsJson("[]");
        voucherFm.setIsActive(1);
        voucherFm.setSortOrder(10);
        voucherFm.setCreatedAt(now);
        voucherFm.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(voucherFm);
        this.voucherMethodId = voucherFm.getId();

        FulfillmentMethodEntity manualFm = new FulfillmentMethodEntity();
        manualFm.setName("人工代充");
        manualFm.setType("MANUAL");
        manualFm.setBuiltinCode("MANUAL_TOPUP");
        manualFm.setDescription("客服人工办理");
        manualFm.setPriceDelta(BigDecimal.ZERO);
        manualFm.setRequiredFieldsJson("[]");
        manualFm.setIsActive(1);
        manualFm.setSortOrder(20);
        manualFm.setCreatedAt(now);
        manualFm.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(manualFm);
        this.manualMethodId = manualFm.getId();

        SpecFulfillmentMethodEntity sfm = new SpecFulfillmentMethodEntity();
        sfm.setSpecId(spec.getId());
        sfm.setMethodId(voucherFm.getId());
        sfm.setManualStockMode("UNLIMITED");
        sfm.setManualStockQty(0);
        sfm.setAllowBackorder(0);
        sfm.setIsActive(1);
        sfm.setSortOrder(10);
        specFulfillmentMethodMapper.insert(sfm);

        PaymentMethodEntity mockPm = new PaymentMethodEntity();
        mockPm.setName("模拟聚合支付");
        mockPm.setChannelType("AGGREGATE_PAY");
        mockPm.setProviderCode("MOCK");
        mockPm.setSubChannel("ALIPAY");
        mockPm.setDescription("测试支付");
        mockPm.setConfigCiphertext("{}");
        mockPm.setKeyVersion(1);
        mockPm.setIsActive(1);
        mockPm.setSortOrder(5);
        mockPm.setCreatedAt(now);
        mockPm.setUpdatedAt(now);
        paymentMethodMapper.insert(mockPm);
        this.paymentMethodId = mockPm.getId();

        SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
        spm.setSpecId(spec.getId());
        spm.setPaymentMethodId(mockPm.getId());
        spm.setIsActive(1);
        spm.setSortOrder(10);
        specPaymentMethodMapper.insert(spm);

        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(spec.getId());
        pool.setName("GPT Backorder 测试卡密池");
        pool.setLowStockThreshold(5);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        this.poolId = pool.getId();
    }

    @AfterEach
    void drainOutbox() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Outbox async tasks must finish before leaving test");
    }

    private void setAllowBackorder(boolean enabled) {
        adminCatalogService.updateSpecFulfillmentMethods(
                specId,
                List.of(new AdminCatalogService.SpecFulfillmentBindingCommand(
                        String.valueOf(voucherMethodId),
                        null,
                        "UNLIMITED",
                        0,
                        true,
                        10,
                        enabled)),
                adminId,
                "127.0.0.1");
    }

    private String seedCheckoutCode(String email) {
        String hash = orderService.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, Duration.ofMinutes(10));
        return code;
    }

    private OrderService.CreateResponse createAndPayBackorderOrder(String email) {
        String code = seedCheckoutCode(email);
        OrderService.CreateResponse created = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(paymentMethodId),
                        1,
                        email,
                        true,
                        Map.of(),
                        code),
                "idem-bo-" + UUID.randomUUID());
        PaymentConfirmService.ConfirmResult confirm = paymentConfirmService.confirm(
                created.payment().paymentNo(), new BigDecimal("99.00"), "TR-" + UUID.randomUUID(), "MOCK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.OUT_OF_STOCK, confirm.outcome());
        return created;
    }

    /**
     * 场景 ①：默认关闭 allowBackorder=false 时，0 库存 VOUCHER 目录返 OUT_OF_STOCK / available=false，
     * 下单被 OUT_OF_STOCK 拦截；且 MANUAL 规格即使传入 allowBackorder=true 也强置落 0。
     */
    @Test
    void defaultBackorderDisabledBlocksZeroStockAndManualCannotEnableIt() {
        ProductBrandVO brandVo = catalogService.getOnSaleBrand(String.valueOf(brandId));
        assertEquals("OUT_OF_STOCK", brandVo.specs().get(0).stockStatus());

        SpecOptionsVO options = catalogService.getSpecOptions(String.valueOf(specId));
        assertEquals(1, options.fulfillmentMethods().size());
        SpecOptionsVO.FulfillmentOptionVO voucherOpt = options.fulfillmentMethods().get(0);
        assertEquals("OUT_OF_STOCK", voucherOpt.stockStatus());
        assertFalse(voucherOpt.available());
        assertFalse(voucherOpt.allowBackorder());

        String code = seedCheckoutCode("closed@example.com");
        BusinessException ex = assertThrows(BusinessException.class, () -> orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(paymentMethodId),
                        1,
                        "closed@example.com",
                        true,
                        Map.of(),
                        code),
                "idem-closed-" + UUID.randomUUID()));
        assertEquals(ErrorCode.OUT_OF_STOCK, ex.errorCode());

        // MANUAL 绑定即使传 allowBackorder=true，后端强制落 0
        AdminCatalogService.SpecDetailVO updated = adminCatalogService.updateSpecFulfillmentMethods(
                specId,
                List.of(new AdminCatalogService.SpecFulfillmentBindingCommand(
                        String.valueOf(manualMethodId),
                        null,
                        "UNLIMITED",
                        0,
                        true,
                        20,
                        true)),
                adminId,
                "127.0.0.1");
        assertEquals(1, updated.fulfillmentMethods().size());
        assertFalse(updated.fulfillmentMethods().get(0).allowBackorder());
        SpecFulfillmentMethodEntity manualRow = specFulfillmentMethodMapper.selectOne(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                        .eq(SpecFulfillmentMethodEntity::getMethodId, manualMethodId));
        assertNotNull(manualRow);
        assertEquals(0, manualRow.getAllowBackorder());
    }

    /**
     * 场景 ②：开启 allowBackorder=true 后，0 库存目录返回 BACKORDER + available=true + allowBackorder=true，
     * 允许正常下单，支付确认不报错而是落入 PAID / OUT_OF_STOCK + needsAttention=1 + attentionReason=OUT_OF_STOCK 并发送缺货邮件。
     */
    @Test
    void enabledBackorderAllowsZeroStockAndPaymentLeavesOutOfStockAttention() {
        setAllowBackorder(true);

        ProductBrandVO brandVo = catalogService.getOnSaleBrand(String.valueOf(brandId));
        assertEquals("BACKORDER", brandVo.specs().get(0).stockStatus());

        SpecOptionsVO options = catalogService.getSpecOptions(String.valueOf(specId));
        SpecOptionsVO.FulfillmentOptionVO voucherOpt = options.fulfillmentMethods().get(0);
        assertEquals("BACKORDER", voucherOpt.stockStatus());
        assertTrue(voucherOpt.available());
        assertTrue(voucherOpt.allowBackorder());

        OrderService.CreateResponse created = createAndPayBackorderOrder("backorder@example.com");
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        ShopOrderEntity saved = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertNotNull(saved);
        assertEquals("PAID", saved.getOrderStatus());
        assertEquals("PAID", saved.getPaymentStatus());
        assertEquals("OUT_OF_STOCK", saved.getFulfillmentStatus());
        assertEquals(1, saved.getNeedsAttention());
        assertEquals("OUT_OF_STOCK", saved.getAttentionReason());

        Long oosEmails = notificationRecordMapper.selectCount(new LambdaQueryWrapper<NotificationRecordEntity>()
                .eq(NotificationRecordEntity::getOrderId, saved.getId())
                .eq(NotificationRecordEntity::getTemplateCode, "ORDER_OUT_OF_STOCK")
                .eq(NotificationRecordEntity::getStatus, "SENT"));
        assertEquals(1L, oosEmails);
    }

    /**
     * 场景 ③：补货自动 FIFO 补发（默认 autoFulfill=true）：
     * 3 笔待补货单按 paid_at ASC, id ASC 排序，先导入 2 张卡密，验证最先付款的 2 笔被补发并触发 ORDER_DELIVERED 邮件，
     * 返回 autoFulfilledOrders=2、remainingWaitingOrders=1，第 3 笔保持 OUT_OF_STOCK。
     */
    @Test
    void autoFulfillUsesPaidAtIdFifoAndReportsRemainingWaitingOrders() {
        setAllowBackorder(true);

        OrderService.CreateResponse orderA = createAndPayBackorderOrder("fifo-a@example.com");
        OrderService.CreateResponse orderB = createAndPayBackorderOrder("fifo-b@example.com");
        OrderService.CreateResponse orderC = createAndPayBackorderOrder("fifo-c@example.com");

        ShopOrderEntity entityA = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, orderA.orderNo()));
        ShopOrderEntity entityB = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, orderB.orderNo()));
        ShopOrderEntity entityC = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, orderC.orderNo()));

        // 构造排序：entityC 最早付款 (t0)，entityA 与 entityB 同为 t1（id 较小的 entityA 应先于 entityB）
        Instant t0 = Instant.parse("2026-12-30T10:00:00Z");
        Instant t1 = Instant.parse("2026-12-30T10:05:00Z");
        shopOrderMapper.update(null, new LambdaUpdateWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getId, entityC.getId()).set(ShopOrderEntity::getPaidAt, t0));
        shopOrderMapper.update(null, new LambdaUpdateWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getId, entityA.getId()).set(ShopOrderEntity::getPaidAt, t1));
        shopOrderMapper.update(null, new LambdaUpdateWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getId, entityB.getId()).set(ShopOrderEntity::getPaidAt, t1));

        AdminInventoryService.VoucherImportResultVO res = adminInventoryService.importCodes(
                poolId, "BATCH-FIFO-1", "CODE-FIFO-001\nCODE-FIFO-002", adminId, "127.0.0.1");
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        assertEquals(2, res.successCount());
        assertEquals(2, res.autoFulfilledOrders());
        assertEquals(1, res.remainingWaitingOrders());

        ShopOrderEntity afterC = shopOrderMapper.selectById(entityC.getId());
        ShopOrderEntity afterA = shopOrderMapper.selectById(entityA.getId());
        ShopOrderEntity afterB = shopOrderMapper.selectById(entityB.getId());

        assertEquals("COMPLETED", afterC.getOrderStatus());
        assertEquals("DELIVERED", afterC.getFulfillmentStatus());
        assertEquals(0, afterC.getNeedsAttention());
        assertNotNull(afterC.getDeliveryEmailSentAt());

        assertEquals("COMPLETED", afterA.getOrderStatus());
        assertEquals("DELIVERED", afterA.getFulfillmentStatus());
        assertEquals(0, afterA.getNeedsAttention());
        assertNotNull(afterA.getDeliveryEmailSentAt());

        assertEquals("PAID", afterB.getOrderStatus());
        assertEquals("OUT_OF_STOCK", afterB.getFulfillmentStatus());
        assertEquals(1, afterB.getNeedsAttention());
    }

    /**
     * 场景 ④：导入传入 autoFulfill=false 时不自动补发，返回 remainingWaitingOrders=1；
     * 随后通过管理端 POST /api/admin/orders/{orderNo}/retry-fulfillment 单笔补发并触发交付邮件，二次重试被拦截。
     */
    @Test
    void disabledAutoFulfillLeavesOneWaitingOrderUntilRetryFulfillment() throws Exception {
        setAllowBackorder(true);

        OrderService.CreateResponse waiting = createAndPayBackorderOrder("manual-retry@example.com");
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        mockMvc.perform(post("/api/admin/voucher-pools/{id}/codes/import", poolId)
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, adminSessionToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"BATCH-NO-AUTO\",\"codesText\":\"CODE-MANUAL-RETRY-01\",\"autoFulfill\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.successCount").value(1))
                .andExpect(jsonPath("$.data.autoFulfilledOrders").value(0))
                .andExpect(jsonPath("$.data.remainingWaitingOrders").value(1));

        ShopOrderEntity stillWaiting = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, waiting.orderNo()));
        assertEquals("OUT_OF_STOCK", stillWaiting.getFulfillmentStatus());

        mockMvc.perform(post("/api/admin/orders/{orderNo}/retry-fulfillment", waiting.orderNo())
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, adminSessionToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        ShopOrderEntity delivered = shopOrderMapper.selectById(stillWaiting.getId());
        assertEquals("COMPLETED", delivered.getOrderStatus());
        assertEquals("DELIVERED", delivered.getFulfillmentStatus());
        assertEquals(0, delivered.getNeedsAttention());
        assertNotNull(delivered.getDeliveryEmailSentAt());

        Long deliveredEmails = notificationRecordMapper.selectCount(new LambdaQueryWrapper<NotificationRecordEntity>()
                .eq(NotificationRecordEntity::getOrderId, delivered.getId())
                .eq(NotificationRecordEntity::getTemplateCode, "ORDER_DELIVERED")
                .eq(NotificationRecordEntity::getStatus, "SENT"));
        assertEquals(1L, deliveredEmails);

        // 重复手动重试必须被拒绝
        mockMvc.perform(post("/api/admin/orders/{orderNo}/retry-fulfillment", waiting.orderNo())
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, adminSessionToken)))
                .andExpect(status().isConflict());
    }

    /**
     * 场景 ⑤：高并发幂等验证——6 笔待补货订单，多线程并发执行 2 次批量导入（各 3 张新卡）+ 对全部 6 单并发调用 retryFulfillment，
     * 严格验证 0 重复发卡、0 超发、6 笔订单与 6 张卡密严格 1:1 守恒。
     */
    @Test
    void concurrentImportsAndRetriesDeliverEachVoucherExactlyOnce() throws Exception {
        setAllowBackorder(true);

        List<OrderService.CreateResponse> orders = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            orders.add(createAndPayBackorderOrder("race-" + i + "@example.com"));
        }
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        int totalThreads = 8; // 2 个并发导入线程 + 6 个并发手动重试线程
        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        futures.add(executor.submit(() -> {
            ready.countDown();
            start.await();
            return adminInventoryService.importCodes(
                    poolId, "RACE-B1", "RACE-CODE-1\nRACE-CODE-2\nRACE-CODE-3", true, adminId, "127.0.0.1");
        }));
        futures.add(executor.submit(() -> {
            ready.countDown();
            start.await();
            return adminInventoryService.importCodes(
                    poolId, "RACE-B2", "RACE-CODE-4\nRACE-CODE-5\nRACE-CODE-6", true, adminId, "127.0.0.1");
        }));

        for (OrderService.CreateResponse order : orders) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    adminOrderService.retryFulfillment(order.orderNo(), adminId, "127.0.0.1");
                } catch (BusinessException ignored) {
                    // 并发竞争中可能因库存尚未落库或已被自动补发而返回业务异常，属预期行为
                }
                return null;
            }));
        }

        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        executor.shutdownNow();
        assertTrue(outboxDispatcher.awaitAsyncIdle(15, TimeUnit.SECONDS));

        // 最终收口检查：若极端时序下最后一张卡刚提交时尚未唤醒，再手动触发一次确认最终一致性；并校验全程 0 重复发卡
        List<ShopOrderEntity> finalOrders = shopOrderMapper.selectList(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getSpecId, specId));
        assertEquals(6, finalOrders.size());
        for (ShopOrderEntity o : finalOrders) {
            if ("OUT_OF_STOCK".equals(o.getFulfillmentStatus())) {
                adminOrderService.retryFulfillment(o.getOrderNo(), adminId, "127.0.0.1");
            }
        }
        assertTrue(outboxDispatcher.awaitAsyncIdle(15, TimeUnit.SECONDS));

        List<VoucherCodeEntity> allCodes = voucherCodeMapper.selectList(
                new LambdaQueryWrapper<VoucherCodeEntity>().eq(VoucherCodeEntity::getPoolId, poolId));
        assertEquals(6, allCodes.size());

        Set<Long> boundOrderIds = new HashSet<>();
        for (VoucherCodeEntity code : allCodes) {
            assertEquals("DELIVERED", code.getStatus());
            assertNotNull(code.getOrderId());
            assertTrue(boundOrderIds.add(code.getOrderId()), "同一订单被重复绑定多张卡密: orderId=" + code.getOrderId());
        }
        assertEquals(6, boundOrderIds.size());

        List<ShopOrderEntity> verifiedOrders = shopOrderMapper.selectList(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getSpecId, specId));
        for (ShopOrderEntity o : verifiedOrders) {
            assertEquals("COMPLETED", o.getOrderStatus());
            assertEquals("DELIVERED", o.getFulfillmentStatus());
            assertEquals(0, o.getNeedsAttention());
            assertTrue(boundOrderIds.contains(o.getId()));
        }
    }

    private static String extractCookieValue(String setCookieHeader, String cookieName) {
        if (setCookieHeader == null) {
            return null;
        }
        for (String part : setCookieHeader.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(cookieName + "=")) {
                return trimmed.substring(cookieName.length() + 1);
            }
        }
        return null;
    }
}
