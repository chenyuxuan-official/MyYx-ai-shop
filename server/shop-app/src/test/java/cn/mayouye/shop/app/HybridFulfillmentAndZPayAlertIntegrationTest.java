package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.upstream.OwnerAlertService;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import cn.mayouye.shop.paymentgateway.PaymentGatewayException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
 * 迭代 1（v1.0.5）真库集成与并发测试：
 * 1. 混合自动发卡：本地优先 + 事务外 card_status 复检 + redeemMode 透传 + V8 台账零污染；
 * 2. 坏卡自动作废跳过 & 本地空池无缝回退上游拉新卡（source_type=UPSTREAM_API）；
 * 3. 复检超时/异常 Fail-Closed（释放租约 + 转待办 + 告警 + 重试仍优先本地）；
 * 4. 并发支付确认混合规格（不超发本地卡，余单自动回退上游）；
 * 5. ZPay 手续费余额不足秒发 + 30min 冷却 & 5min 连续 3 次拒单兜底告警。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HybridFulfillmentAndZPayAlertIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MOCK_KEY = "mock_hybrid_key_alpha";
    private static final String MOCK_SECRET = "mock_hybrid_secret_beta";

    private static HttpServer mockUpstreamServer;
    private static String mockBaseUrl;

    private static final AtomicInteger createOrderCallCount = new AtomicInteger(0);
    private static final AtomicInteger cardStatusCallCount = new AtomicInteger(0);
    private static final AtomicReference<String> mockCardStatusMode = new AtomicReference<>("MAP");
    private static final Map<String, String> cardStageMap = new ConcurrentHashMap<>();
    private static final Map<String, String> issuedUpstreamOrders = new ConcurrentHashMap<>();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentConfirmService paymentConfirmService;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private VoucherInventoryService voucherInventoryService;
    @Autowired private OwnerAlertService ownerAlertService;
    @Autowired private RedisGuardService redisGuardService;
    @Autowired private LogMockMailSender logMockMailSender;

    @Autowired private CategoryMapper categoryMapper;
    @Autowired private ProductBrandMapper productBrandMapper;
    @Autowired private FulfillmentMethodMapper fulfillmentMethodMapper;
    @Autowired private PaymentMethodMapper paymentMethodMapper;
    @Autowired private SpecPaymentMethodMapper specPaymentMethodMapper;
    @Autowired private VoucherPoolMapper voucherPoolMapper;
    @Autowired private VoucherCodeMapper voucherCodeMapper;
    @Autowired private ShopOrderMapper shopOrderMapper;
    @Autowired private UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;

    private Cookie adminCookie;
    private Long categoryId;
    private Long brandId;
    private Long paymentMethodId;
    private Long autoCardMethodId;

    @BeforeAll
    static void startMockUpstream() throws IOException {
        mockUpstreamServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockUpstreamServer.setExecutor(Executors.newFixedThreadPool(8));

        mockUpstreamServer.createContext("/api/v1/upstream/ping", ex -> {
            String raw = readBody(ex);
            if (!verifyHmac(ex, "/api/v1/upstream/ping", raw)) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"balance\":\"500.00\",\"currency\":\"CNY\"}}");
        });

        mockUpstreamServer.createContext("/api/v1/upstream/products", ex -> {
            String path = ex.getRequestURI().getPath();
            if (!verifyHmac(ex, path, "")) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            if (path.endsWith("/prod-gpt")) {
                sendJson(ex, 200, "{\"ok\":true,\"data\":{\"id\":\"prod-gpt\",\"name\":\"ChatGPT Plus\","
                        + "\"skus\":[{\"id\":\"sku-gpt-plus\",\"name\":\"Plus 月卡\",\"price\":\"110.00\",\"currency\":\"CNY\",\"stock\":99}]}}");
                return;
            }
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"total\":1,\"page_size\":50,\"items\":["
                    + "{\"id\":\"prod-gpt\",\"category_id\":\"cat-1\",\"name\":\"ChatGPT Plus\","
                    + "\"skus\":[{\"id\":\"sku-gpt-plus\",\"name\":\"Plus 月卡\",\"price\":\"110.00\",\"currency\":\"CNY\",\"stock\":99}]}]}}");
        });

        mockUpstreamServer.createContext("/api/v1/upstream/orders", ex -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if ("POST".equalsIgnoreCase(method)) {
                String raw = readBody(ex);
                if (!verifyHmac(ex, path, raw)) {
                    sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                    return;
                }
                createOrderCallCount.incrementAndGet();
                JsonNode body = JSON.readTree(raw);
                String downstreamOrderNo = body.path("downstream_order_no").asText("");
                String card = issuedUpstreamOrders.computeIfAbsent(
                        downstreamOrderNo,
                        k -> "HYB-UP-" + k.substring(Math.max(0, k.length() - 6)));
                sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_id\":\"UPORD-" + downstreamOrderNo
                        + "\",\"status\":\"completed\",\"card_codes\":[\"" + card
                        + "\"],\"cost_price\":\"110.00\",\"remaining_balance\":\"390.00\"}}");
                return;
            }
            if (!verifyHmac(ex, path, "")) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            String query = ex.getRequestURI().getQuery();
            String downstream = "";
            if (query != null && query.contains("downstream_order_no=")) {
                downstream = query.substring(query.indexOf("downstream_order_no=") + "downstream_order_no=".length()).split("&")[0];
            }
            String foundCard = issuedUpstreamOrders.get(downstream);
            if (foundCard == null) {
                sendJson(ex, 404, "{\"ok\":false,\"message\":\"not found\"}");
                return;
            }
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_id\":\"UPORD-" + downstream
                    + "\",\"status\":\"completed\",\"card_codes\":[\"" + foundCard + "\"],\"cost_price\":\"110.00\"}}");
        });

        mockUpstreamServer.createContext("/api/reseller/open", ex -> {
            String key = ex.getRequestHeaders().getFirst("X-Api-Key");
            String sec = ex.getRequestHeaders().getFirst("X-Api-Secret");
            if (!MOCK_KEY.equals(key) || !MOCK_SECRET.equals(sec)) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"unauthorized\"}");
                return;
            }
            JsonNode req = JSON.readTree(readBody(ex));
            if (!"card_status".equals(req.path("action").asText(""))) {
                sendJson(ex, 400, "{\"ok\":false,\"message\":\"unsupported\"}");
                return;
            }
            cardStatusCallCount.incrementAndGet();
            if ("HTTP_500".equals(mockCardStatusMode.get())) {
                sendJson(ex, 500, "{\"ok\":false,\"message\":\"upstream temporary error\"}");
                return;
            }
            StringBuilder cardsJson = new StringBuilder("[");
            boolean first = true;
            for (JsonNode c : req.path("codes")) {
                String code = c.asText("");
                String st = cardStageMap.getOrDefault(code, "unused");
                if (!first) cardsJson.append(',');
                first = false;
                cardsJson.append("{\"code\":\"").append(code).append("\",\"codeStatus\":\"").append(st).append("\"}");
            }
            cardsJson.append("]");
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"cards\":" + cardsJson + "}}");
        });

        mockUpstreamServer.start();
        mockBaseUrl = "http://127.0.0.1:" + mockUpstreamServer.getAddress().getPort();
    }

    @AfterAll
    static void stopMockUpstream() {
        if (mockUpstreamServer != null) {
            mockUpstreamServer.stop(0);
        }
    }

    @BeforeEach
    void resetFixture() {
        createOrderCallCount.set(0);
        cardStatusCallCount.set(0);
        mockCardStatusMode.set("MAP");
        cardStageMap.clear();
        issuedUpstreamOrders.clear();
        logMockMailSender.clearRecords();
        redisGuardService.deleteKey("pay:alert:lowbal:ZPAY");
        redisGuardService.deleteKey("pay:alert:outage:ZPAY");
        redisGuardService.deleteKey("pay:alert:failcnt:ZPAY");

        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : new String[] {
            "upstream_fulfillment_record",
            "upstream_sku_cache",
            "upstream_channel",
            "audit_log",
            "admin_totp_recovery_code",
            "admin_session",
            "admin_user",
            "file_asset",
            "notification_record",
            "outbox_task",
            "order_status_log",
            "refund_record",
            "manual_work_order",
            "payment_callback_log",
            "payment_proof",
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
        jdbcTemplate.execute("DELETE FROM site_setting WHERE setting_key = 'owner_alert_email'");
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");

        jdbcTemplate.update("""
                INSERT INTO fulfillment_method
                    (builtin_code, name, type, required_fields_json, sort_order, created_at, updated_at)
                VALUES ('AUTO_CARD','自动发卡','VOUCHER','[]',10,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('UPSTREAM_API','上游自动发卡','UPSTREAM_API','[]',15,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('MANUAL_TOPUP','人工代充','MANUAL','[]',20,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """);
        FulfillmentMethodEntity autoFm = fulfillmentMethodMapper.selectOne(
                new LambdaQueryWrapper<FulfillmentMethodEntity>()
                        .eq(FulfillmentMethodEntity::getBuiltinCode, "AUTO_CARD")
                        .last("LIMIT 1"));
        autoCardMethodId = autoFm.getId();

        var adminUser = adminAuthService.createAdminUser("hybrid-admin", "AdminPass123!", null);
        adminAuthService.clearLoginGuardForTest("hybrid-admin", adminUser.getId());
        var login = adminAuthService.login("hybrid-admin", "AdminPass123!", "127.0.0.1", "junit");
        adminCookie = new Cookie(AdminAuthService.SESSION_COOKIE_NAME, login.rawSessionToken());

        Instant now = Instant.now();
        CategoryEntity cat = new CategoryEntity();
        cat.setName("AI 会员");
        cat.setIconUrl("");
        cat.setSortOrder(1);
        cat.setStatus("ACTIVE");
        cat.setCreatedAt(now);
        cat.setUpdatedAt(now);
        categoryMapper.insert(cat);
        categoryId = cat.getId();

        ProductBrandEntity brand = new ProductBrandEntity();
        brand.setCategoryId(categoryId);
        brand.setName("ChatGPT");
        brand.setSubtitle("直充");
        brand.setDescription("desc");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setSortOrder(1);
        brand.setStatus("ON_SALE");
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);
        brandId = brand.getId();

        PaymentMethodEntity pm = new PaymentMethodEntity();
        pm.setName("模拟聚合支付");
        pm.setChannelType("AGGREGATE_PAY");
        pm.setProviderCode("MOCK");
        pm.setSubChannel("ALIPAY");
        pm.setDescription("mock");
        pm.setConfigCiphertext("{}");
        pm.setKeyVersion(1);
        pm.setIsActive(1);
        pm.setSortOrder(1);
        pm.setCreatedAt(now);
        pm.setUpdatedAt(now);
        paymentMethodMapper.insert(pm);
        paymentMethodId = pm.getId();
    }

    @Test
    void hybridLocalPriorityDeliversLocalCardWithInSiteRedeemAndKeepsV8VaultClean() throws Exception {
        configureOwnerAlertEmail("owner@example.com");
        String channelId = createAndSyncUpstreamChannel();
        Long specId = createAndPublishHybridSpec(channelId);

        VoucherPoolEntity pool = voucherPoolMapper.selectOne(
                new LambdaQueryWrapper<VoucherPoolEntity>().eq(VoucherPoolEntity::getSpecId, specId).last("LIMIT 1"));
        assertNotNull(pool, "混合规格应自动建好本地卡密池");
        voucherInventoryService.importVoucherCode(pool.getId(), "RECYCLE-OLD-1", "LOC-GOOD-0001", null);
        cardStageMap.put("LOC-GOOD-0001", "unused");

        // 核验管理端接口返回 hybridEnabled=true 且 allowBackorder=false（与混合模式强制互斥）
        mockMvc.perform(get("/api/admin/specs/{id}", specId).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].hybridEnabled").value(true))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].allowBackorder").value(false));

        OrderService.CreateResponse created = createPaidOrder(specId, "buyer-local@example.com");
        dispatchAllPendingOutbox();

        assertEquals(0, createOrderCallCount.get(), "本地有可用卡时绝不应调用上游采购扣款");
        assertEquals(1, cardStatusCallCount.get(), "发前应执行一次上游 card_status 复检");

        ShopOrderEntity order = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertEquals("COMPLETED", order.getOrderStatus());
        assertEquals("DELIVERED", order.getFulfillmentStatus());

        // 顾客显密拿到本地卡且携带 IN_SITE_PROXY
        mockMvc.perform(post("/api/shop/orders/{orderNo}/delivery/reveal", created.orderNo())
                        .header("X-Order-Token", created.orderAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.voucherCode").value("LOC-GOOD-0001"))
                .andExpect(jsonPath("$.data.redeemMode").value("IN_SITE_PROXY"));

        // 交付邮件成功发出
        assertTrue(logMockMailSender.recentRedactedRecords().stream()
                .anyMatch(r -> "ORDER_DELIVERED".equals(r.templateCode()) && "bu***@example.com".equals(r.maskedRecipient())));

        // 管理端订单详情 deliverySource = LOCAL_POOL，V8 台账不包含 SKIPPED_LOCAL 占位记录
        mockMvc.perform(get("/api/admin/orders/{orderNo}", created.orderNo()).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliverySource").value("LOCAL_POOL"));

        mockMvc.perform(get("/api/admin/upstream-cards").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void hybridInvalidLocalCardIsAutoInvalidatedAndFallsBackToUpstreamWhenPoolEmpty() throws Exception {
        configureOwnerAlertEmail("owner@example.com");
        String channelId = createAndSyncUpstreamChannel();
        Long specId = createAndPublishHybridSpec(channelId);

        VoucherPoolEntity pool = voucherPoolMapper.selectOne(
                new LambdaQueryWrapper<VoucherPoolEntity>().eq(VoucherPoolEntity::getSpecId, specId).last("LIMIT 1"));
        voucherInventoryService.importVoucherCode(pool.getId(), "RECYCLE-BAD-1", "LOC-BAD-0001", null);
        cardStageMap.put("LOC-BAD-0001", "redeemed_succeeded");

        OrderService.CreateResponse created = createPaidOrder(specId, "buyer-fallback@example.com");
        dispatchAllPendingOutbox();

        // 坏卡被自动作废，空池无缝回退上游拉新卡
        VoucherCodeEntity badCard = voucherCodeMapper.selectOne(
                new LambdaQueryWrapper<VoucherCodeEntity>().eq(VoucherCodeEntity::getPoolId, pool.getId()).last("LIMIT 1"));
        assertEquals("INVALID", badCard.getStatus());
        assertEquals(1, createOrderCallCount.get(), "坏卡剔除后空池应无缝回退上游采购 1 次");

        ShopOrderEntity order = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertEquals("COMPLETED", order.getOrderStatus());
        assertEquals("DELIVERED", order.getFulfillmentStatus());

        mockMvc.perform(post("/api/shop/orders/{orderNo}/delivery/reveal", created.orderNo())
                        .header("X-Order-Token", created.orderAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.voucherCode", startsWith("HYB-UP-")))
                .andExpect(jsonPath("$.data.redeemMode").value("IN_SITE_PROXY"));

        // 管理端订单详情 deliverySource = UPSTREAM_API，且 V8 台账 sourceType = UPSTREAM_API（非 HYBRID_PENDING）
        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>().eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId()).last("LIMIT 1"));
        assertEquals("UPSTREAM_API", rec.getSourceType());
        assertEquals("SUCCEEDED", rec.getStatus());

        mockMvc.perform(get("/api/admin/orders/{orderNo}", created.orderNo()).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliverySource").value("UPSTREAM_API"));
    }

    @Test
    void hybridLocalCheckTimeoutFailsClosedAndAdminRetryStillPrefersLocalPool() throws Exception {
        configureOwnerAlertEmail("owner@example.com");
        String channelId = createAndSyncUpstreamChannel();
        Long specId = createAndPublishHybridSpec(channelId);

        VoucherPoolEntity pool = voucherPoolMapper.selectOne(
                new LambdaQueryWrapper<VoucherPoolEntity>().eq(VoucherPoolEntity::getSpecId, specId).last("LIMIT 1"));
        voucherInventoryService.importVoucherCode(pool.getId(), "RECYCLE-RETRY-1", "LOC-RETRY-0001", null);
        cardStageMap.put("LOC-RETRY-0001", "unused");
        mockCardStatusMode.set("HTTP_500");

        OrderService.CreateResponse created = createPaidOrder(specId, "buyer-timeout@example.com");
        dispatchAllPendingOutbox();

        // Fail-Closed：既不盲发，也不穿透花钱买新卡，且释放租约
        assertEquals(0, createOrderCallCount.get(), "复检异常 Fail-Closed 严禁穿透上游扣款");
        ShopOrderEntity order = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertEquals("PAID", order.getOrderStatus());
        assertEquals("OUT_OF_STOCK", order.getFulfillmentStatus());
        assertEquals(1, order.getNeedsAttention());
        assertEquals("LOCAL_CHECK_FAILED", order.getAttentionReason());

        VoucherCodeEntity v = voucherCodeMapper.selectOne(
                new LambdaQueryWrapper<VoucherCodeEntity>().eq(VoucherCodeEntity::getPoolId, pool.getId()).last("LIMIT 1"));
        assertEquals("AVAILABLE", v.getStatus());
        assertNull(v.getReservedOrderId(), "Fail-Closed 必须释放租约防止卡死库存");

        // 恢复上游查态后管理员点重试：仍应优先消费本地卡而非花钱买新卡
        mockCardStatusMode.set("MAP");
        mockMvc.perform(post("/api/admin/orders/{orderNo}/upstream-retry", created.orderNo()).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        dispatchAllPendingOutbox();

        assertEquals(0, createOrderCallCount.get(), "重试时本地卡复检恢复正常应优先发本地卡，不花钱买上游新卡");
        ShopOrderEntity afterRetry = shopOrderMapper.selectById(order.getId());
        assertEquals("COMPLETED", afterRetry.getOrderStatus());
        assertEquals("DELIVERED", afterRetry.getFulfillmentStatus());

        mockMvc.perform(post("/api/shop/orders/{orderNo}/delivery/reveal", created.orderNo())
                        .header("X-Order-Token", created.orderAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.voucherCode").value("LOC-RETRY-0001"));
    }

    @Test
    void hybridConcurrentPaymentConfirmDoesNotOversellLocalCardsAndFallsBackCleanly() throws Exception {
        configureOwnerAlertEmail("owner@example.com");
        String channelId = createAndSyncUpstreamChannel();
        Long specId = createAndPublishHybridSpec(channelId);

        VoucherPoolEntity pool = voucherPoolMapper.selectOne(
                new LambdaQueryWrapper<VoucherPoolEntity>().eq(VoucherPoolEntity::getSpecId, specId).last("LIMIT 1"));
        voucherInventoryService.importVoucherCode(pool.getId(), "BATCH-CONC", "CONC-LOC-1", null);
        voucherInventoryService.importVoucherCode(pool.getId(), "BATCH-CONC", "CONC-LOC-2", null);
        cardStageMap.put("CONC-LOC-1", "unused");
        cardStageMap.put("CONC-LOC-2", "unused");

        int orderCount = 5;
        List<OrderService.CreateResponse> orders = new ArrayList<>();
        for (int i = 0; i < orderCount; i++) {
            orders.add(createUnpaidOrder(specId, "conc-" + i + "@example.com"));
        }

        ExecutorService poolExec = Executors.newFixedThreadPool(orderCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Void>> futures = new ArrayList<>();
        for (int i = 0; i < orderCount; i++) {
            final OrderService.CreateResponse oc = orders.get(i);
            final int idx = i;
            futures.add(poolExec.submit((Callable<Void>) () -> {
                startLatch.await(5, TimeUnit.SECONDS);
                paymentConfirmService.confirm(oc.payment().paymentNo(), new BigDecimal("135.00"), "TRD-CONC-" + idx, "CALLBACK");
                return null;
            }));
        }
        startLatch.countDown();
        for (Future<Void> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        poolExec.shutdownNow();
        dispatchAllPendingOutbox();

        Set<String> deliveredCodes = new HashSet<>();
        int localCount = 0;
        int upstreamCount = 0;
        for (OrderService.CreateResponse oc : orders) {
            MvcResult revealRes = mockMvc.perform(post("/api/shop/orders/{orderNo}/delivery/reveal", oc.orderNo())
                            .header("X-Order-Token", oc.orderAccessToken()))
                    .andExpect(status().isOk())
                    .andReturn();
            String code = JSON.readTree(revealRes.getResponse().getContentAsString()).path("data").path("voucherCode").asText();
            assertTrue(deliveredCodes.add(code), "并发发卡绝不可重复发出同一张卡密: " + code);
            if (code.startsWith("CONC-LOC-")) localCount++;
            if (code.startsWith("HYB-UP-")) upstreamCount++;
        }
        assertEquals(2, localCount, "2 张本地卡应全部优先发出且不超发");
        assertEquals(3, upstreamCount, "其余 3 单应无缝回退上游拉卡");
        assertEquals(3, createOrderCallCount.get());
    }

    @Test
    void zpayInsufficientFeeBalanceAlertsImmediatelyWithCooldownAndOutageTriggersAfterThreeFailures() throws Exception {
        configureOwnerAlertEmail("owner@example.com");

        // 1. 余额不足：第 1 次立即发信，紧接第 2 次被 30min 冷却拦截
        ownerAlertService.notifyPaymentGatewayFailureAsync(
                "ZPAY",
                PaymentGatewayException.ErrorCategory.INSUFFICIENT_FEE_BALANCE,
                "商户手续费余额不足 key=SHOULD_REDACT",
                "ORD-ZPAY-1",
                "ChatGPT Plus",
                new BigDecimal("135.00"));
        waitForMailCount(1);

        ownerAlertService.notifyPaymentGatewayFailureAsync(
                "ZPAY",
                PaymentGatewayException.ErrorCategory.INSUFFICIENT_FEE_BALANCE,
                "商户手续费余额不足",
                "ORD-ZPAY-2",
                "ChatGPT Plus",
                new BigDecimal("135.00"));
        Thread.sleep(250L);
        assertEquals(1, logMockMailSender.recentRedactedRecords().size(), "30 分钟冷却期内余额不足不应重复轰炸");
        assertTrue(logMockMailSender.recentRedactedRecords().get(0).subject().contains("余额不足"));

        // 2. 其他通道拒单：5 分钟内前 2 次不发，第 3 次触发连续异常告警，第 4 次被冷却拦截
        for (int i = 1; i <= 2; i++) {
            ownerAlertService.notifyPaymentGatewayFailureAsync(
                    "ZPAY",
                    PaymentGatewayException.ErrorCategory.CHANNEL_REJECTED,
                    "通道维护中",
                    "ORD-OUT-" + i,
                    "ChatGPT Plus",
                    new BigDecimal("135.00"));
        }
        Thread.sleep(250L);
        assertEquals(1, logMockMailSender.recentRedactedRecords().size(), "普通通道错误前 2 次不应触发告警");

        ownerAlertService.notifyPaymentGatewayFailureAsync(
                "ZPAY",
                PaymentGatewayException.ErrorCategory.CHANNEL_REJECTED,
                "通道维护中",
                "ORD-OUT-3",
                "ChatGPT Plus",
                new BigDecimal("135.00"));
        waitForMailCount(2);

        ownerAlertService.notifyPaymentGatewayFailureAsync(
                "ZPAY",
                PaymentGatewayException.ErrorCategory.CHANNEL_REJECTED,
                "通道维护中",
                "ORD-OUT-4",
                "ChatGPT Plus",
                new BigDecimal("135.00"));
        Thread.sleep(250L);
        assertEquals(2, logMockMailSender.recentRedactedRecords().size(), "连续异常告警同样应受 30 分钟冷却保护");
        assertTrue(logMockMailSender.recentRedactedRecords().get(1).subject().contains("连续异常"));
    }

    private void waitForMailCount(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            if (logMockMailSender.recentRedactedRecords().size() >= expected) {
                return;
            }
            Thread.sleep(40L);
        }
        assertEquals(expected, logMockMailSender.recentRedactedRecords().size(), "等待异步告警邮件超时");
    }

    private void configureOwnerAlertEmail(String email) throws Exception {
        mockMvc.perform(put("/api/admin/site-config")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerAlertEmail\":\"" + email + "\"}"))
                .andExpect(status().isOk());
    }

    private String createAndSyncUpstreamChannel() throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/admin/upstream-channels")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "name", "主卡密上游渠道",
                                "baseUrl", mockBaseUrl,
                                "apiKey", MOCK_KEY,
                                "apiSecret", MOCK_SECRET,
                                "redeemMode", "IN_SITE_PROXY",
                                "deliveryMode", "code_only",
                                "lowBalanceThreshold", new BigDecimal("50.00")))))
                .andExpect(status().isCreated())
                .andReturn();
        String channelId = JSON.readTree(createRes.getResponse().getContentAsString()).path("data").path("id").asText();
        mockMvc.perform(post("/api/admin/upstream-channels/{id}/sync-skus", channelId).cookie(adminCookie))
                .andExpect(status().isOk());
        return channelId;
    }

    private Long createAndPublishHybridSpec(String channelId) throws Exception {
        Map<String, Object> body = Map.of(
                "brandId", String.valueOf(brandId),
                "name", "ChatGPT Plus 混合月卡",
                "description", "本地优先+上游兜底",
                "price", new BigDecimal("135.00"),
                "fulfillmentMethods", List.of(Map.of(
                        "fulfillmentType", "AUTO_CARD",
                        "allowBackorder", true,
                        "upstreamChannelId", channelId,
                        "upstreamProductId", "prod-gpt",
                        "upstreamSkuId", "sku-gpt-plus",
                        "maxCostPrice", new BigDecimal("120.00"),
                        "active", true)));
        MvcResult res = mockMvc.perform(post("/api/admin/specs")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        Long specId = Long.parseLong(JSON.readTree(res.getResponse().getContentAsString()).path("data").path("id").asText());

        SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
        spm.setSpecId(specId);
        spm.setPaymentMethodId(paymentMethodId);
        spm.setIsActive(1);
        spm.setSortOrder(1);
        specPaymentMethodMapper.insert(spm);

        mockMvc.perform(post("/api/admin/specs/{id}/publish", specId).cookie(adminCookie))
                .andExpect(status().isOk());
        return specId;
    }

    private OrderService.CreateResponse createUnpaidOrder(Long specId, String email) {
        String emailHash = orderService.checkoutEmailHash(email);
        String ipHash = orderService.checkoutIpHash("127.0.0.1");
        redisGuardService.clearCheckoutAllForTest(emailHash, ipHash);
        orderService.sendCheckoutEmailCode(email, "127.0.0.1");
        String code = redisGuardService.getCheckoutCode(emailHash);
        return orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(autoCardMethodId),
                        String.valueOf(paymentMethodId),
                        1,
                        email,
                        false,
                        Map.of(),
                        code),
                "idem-" + UUID.randomUUID(),
                "127.0.0.1");
    }

    private OrderService.CreateResponse createPaidOrder(Long specId, String email) {
        OrderService.CreateResponse created = createUnpaidOrder(specId, email);
        paymentConfirmService.confirm(
                created.payment().paymentNo(),
                new BigDecimal("135.00"),
                "TRD-" + UUID.randomUUID().toString().substring(0, 8),
                "CALLBACK");
        return created;
    }

    private void dispatchAllPendingOutbox() throws InterruptedException {
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        for (int i = 0; i < 4; i++) {
            outboxDispatcher.dispatchBatch(20);
            assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        }
    }

    private static boolean verifyHmac(HttpExchange ex, String pathname, String rawBody) {
        String key = ex.getRequestHeaders().getFirst("Dujiao-Next-Api-Key");
        String tsStr = ex.getRequestHeaders().getFirst("Dujiao-Next-Timestamp");
        String sig = ex.getRequestHeaders().getFirst("Dujiao-Next-Signature");
        if (!MOCK_KEY.equals(key) || tsStr == null || sig == null) {
            return false;
        }
        long ts = Long.parseLong(tsStr);
        String expected = DujiaoNextProtocolClient.hmacSignature(MOCK_SECRET, ex.getRequestMethod(), pathname, ts, rawBody);
        return expected.equals(sig);
    }

    private static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
