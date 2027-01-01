package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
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
import java.util.List;
import java.util.Map;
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
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 上游 API 自动发卡 + 模式 A 站内直充 /redeem 全链路真库集成、并发与安全红线测试。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UpstreamApiAndRedeemIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MOCK_KEY = "mock_upstream_key_alpha";
    private static final String MOCK_SECRET = "mock_upstream_secret_beta";

    private static HttpServer mockUpstreamServer;
    private static String mockBaseUrl;

    // Mock 上游可控状态
    private static final AtomicReference<BigDecimal> mockBalance = new AtomicReference<>(new BigDecimal("500.00"));
    private static final AtomicReference<BigDecimal> mockLivePrice = new AtomicReference<>(new BigDecimal("36.50"));
    private static final AtomicReference<String> mockOrderBehavior = new AtomicReference<>("OK");
    private static final AtomicReference<String> mockQueryBehavior = new AtomicReference<>("OK");
    private static final AtomicReference<String> mockExtContentType = new AtomicReference<>("application/zip");
    private static final AtomicReference<String> mockExtDisposition = new AtomicReference<>("attachment; filename=\"helper-ext.zip\"");
    private static final AtomicInteger createOrderCallCount = new AtomicInteger(0);
    private static final AtomicInteger queryOrderCallCount = new AtomicInteger(0);
    private static final Map<String, String> issuedUpstreamOrders = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> redeemPollCounter = new ConcurrentHashMap<>();
    private static final AtomicReference<String> mockRedeemOutcome = new AtomicReference<>("SUCCEED_AFTER_CAPTCHA");

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentConfirmService paymentConfirmService;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private VoucherInventoryService voucherInventoryService;
    @Autowired private RedisGuardService redisGuardService;
    @Autowired private HmacBlindIndexService hmacBlindIndexService;
    @Autowired private LogMockMailSender logMockMailSender;

    @Autowired private CategoryMapper categoryMapper;
    @Autowired private ProductBrandMapper productBrandMapper;
    @Autowired private ProductSpecMapper productSpecMapper;
    @Autowired private FulfillmentMethodMapper fulfillmentMethodMapper;
    @Autowired private PaymentMethodMapper paymentMethodMapper;
    @Autowired private SpecPaymentMethodMapper specPaymentMethodMapper;
    @Autowired private VoucherPoolMapper voucherPoolMapper;
    @Autowired private VoucherCodeMapper voucherCodeMapper;
    @Autowired private ShopOrderMapper shopOrderMapper;
    @Autowired private PaymentRecordMapper paymentRecordMapper;
    @Autowired private UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;

    private Cookie adminCookie;
    private Long categoryId;
    private Long brandId;
    private Long paymentMethodId;
    private Long upstreamMethodId;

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
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"balance\":\"" + mockBalance.get().toPlainString()
                    + "\",\"currency\":\"CNY\"}}");
        });

        mockUpstreamServer.createContext("/api/v1/upstream/categories", ex -> {
            if (!verifyHmac(ex, "/api/v1/upstream/categories", "")) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            sendJson(ex, 200, "{\"ok\":true,\"data\":[{\"id\":\"cat-1\",\"name\":\"AI 会员直充\"}]}");
        });

        mockUpstreamServer.createContext("/api/v1/upstream/products", ex -> {
            String path = ex.getRequestURI().getPath();
            if (!verifyHmac(ex, path, "")) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            String priceStr = mockLivePrice.get().toPlainString();
            if (path.endsWith("/prod-gpt")) {
                sendJson(ex, 200, "{\"ok\":true,\"data\":{\"id\":\"prod-gpt\",\"name\":\"ChatGPT Plus\","
                        + "\"skus\":[{\"id\":\"sku-gpt-plus\",\"name\":\"Plus 月卡直充\",\"price\":\"" + priceStr
                        + "\",\"currency\":\"CNY\",\"stock\":99}]}}");
                return;
            }
            sendJson(ex, 200, "{\"ok\":true,\"data\":{\"total\":1,\"page_size\":50,\"items\":["
                    + "{\"id\":\"prod-gpt\",\"category_id\":\"cat-1\",\"name\":\"ChatGPT Plus\","
                    + "\"skus\":[{\"id\":\"sku-gpt-plus\",\"name\":\"Plus 月卡直充\",\"price\":\"" + priceStr
                    + "\",\"currency\":\"CNY\",\"stock\":99}]}]}}");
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
                String behavior = mockOrderBehavior.get();

                if ("HTTP_402".equals(behavior)) {
                    sendJson(ex, 402, "{\"ok\":false,\"message\":\"insufficient balance\",\"data\":{\"balance\":\"12.00\"}}");
                    return;
                }
                if ("HTTP_403".equals(behavior)) {
                    sendJson(ex, 403, "{\"ok\":false,\"message\":\"IP not in allowlist\"}");
                    return;
                }
                if ("TIMEOUT_BUT_ISSUED".equals(behavior)) {
                    String card = "UP-RECOVERED-" + downstreamOrderNo.substring(Math.max(0, downstreamOrderNo.length() - 6));
                    issuedUpstreamOrders.put(downstreamOrderNo, card);
                    try {
                        Thread.sleep(4200L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    sendJson(ex, 200, "{\"ok\":true}");
                    return;
                }

                String card = issuedUpstreamOrders.computeIfAbsent(
                        downstreamOrderNo,
                        k -> "UP-CARD-" + k.substring(Math.max(0, k.length() - 6)));
                BigDecimal nextBal = mockBalance.updateAndGet(b -> b.subtract(mockLivePrice.get()));
                sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_id\":\"UPORD-" + downstreamOrderNo
                        + "\",\"status\":\"completed\",\"card_codes\":[\"" + card + "\"],\"cost_price\":\""
                        + mockLivePrice.get().toPlainString() + "\",\"remaining_balance\":\""
                        + nextBal.toPlainString() + "\"}}");
                return;
            }

            if (!verifyHmac(ex, path, "")) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"invalid signature\"}");
                return;
            }
            queryOrderCallCount.incrementAndGet();
            if ("HTTP_500".equals(mockQueryBehavior.get())) {
                sendJson(ex, 500, "{\"ok\":false,\"message\":\"upstream query temporary error\"}");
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
                    + "\",\"status\":\"completed\",\"card_codes\":[\"" + foundCard + "\"],\"cost_price\":\""
                    + mockLivePrice.get().toPlainString() + "\"}}");
        });

        mockUpstreamServer.createContext("/api/reseller/open", ex -> {
            String key = ex.getRequestHeaders().getFirst("X-Api-Key");
            String sec = ex.getRequestHeaders().getFirst("X-Api-Secret");
            if (!MOCK_KEY.equals(key) || !MOCK_SECRET.equals(sec)) {
                sendJson(ex, 401, "{\"ok\":false,\"message\":\"unauthorized\"}");
                return;
            }
            JsonNode req = JSON.readTree(readBody(ex));
            String action = req.path("action").asText("");
            String code = req.path("code").asText("");

            if ("redeem_lookup".equals(action)) {
                boolean isGoogle = code.startsWith("G1-");
                sendJson(ex, 200, "{\"ok\":true,\"data\":{"
                        + "\"codeInfo\":{\"valid\":true,\"status\":\"unused\",\"planName\":\""
                        + (isGoogle ? "Google One 2TB 年卡" : "ChatGPT Plus PH 月卡")
                        + "\",\"brandName\":\"" + (isGoogle ? "Google One" : "OpenAI")
                        + "\",\"brandCode\":\"" + (isGoogle ? "google_one" : "chatgpt")
                        + "\",\"region\":\"PH\"},"
                        + "\"activationGuide\":{\"title\":\"如何获取凭证\",\"brandTag\":\""
                        + (isGoogle ? "Google One 专用" : "ChatGPT 专用")
                        + "\",\"steps\":[\"登录官网账号\",\"获取一次性凭证并粘贴\"],"
                        + "\"sessionUrl\":\"https://chatgpt.com/api/auth/session\","
                        + "\"showExtensionDownload\":" + isGoogle + "}}}");
                return;
            }
            if ("redeem_submit".equals(action)) {
                redeemPollCounter.put(code, new AtomicInteger(0));
                sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_no\":\"RDM-" + code
                        + "\",\"status\":\"processing\",\"message\":\"submitted\"}}");
                return;
            }
            if ("redeem_poll".equals(action)) {
                int step = redeemPollCounter.computeIfAbsent(code, k -> new AtomicInteger(0)).incrementAndGet();
                if ("FAIL_RETURN".equals(mockRedeemOutcome.get())) {
                    sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_no\":\"RDM-" + code
                            + "\",\"status\":\"failed\",\"code_status\":\"unused_returned\","
                            + "\"message\":\"Session 凭证已过期，卡密已自动退回\"}}");
                    return;
                }
                if (step == 1) {
                    sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_no\":\"RDM-" + code
                            + "\",\"status\":\"processing\",\"code_status\":\"redeeming\",\"progress\":55,"
                            + "\"stageText\":\"正在对接官网结算通道\"}}");
                } else if (step == 2) {
                    sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_no\":\"RDM-" + code
                            + "\",\"status\":\"awaiting_captcha\",\"code_status\":\"redeeming\",\"progress\":75,"
                            + "\"captcha\":{\"url\":\"https://verify.example.com/challenge/1\",\"expiresAt\":\"2027-01-01T18:30:00Z\"}}}");
                } else {
                    sendJson(ex, 200, "{\"ok\":true,\"data\":{\"order_no\":\"RDM-" + code
                            + "\",\"status\":\"succeeded\",\"code_status\":\"redeemed_succeeded\",\"progress\":100,"
                            + "\"accountMasked\":\"bu***@example.com\",\"planName\":\"ChatGPT Plus PH 月卡\","
                            + "\"autoRenewDisabled\":true,\"completedAt\":\"2027-01-01T18:25:00Z\"}}");
                }
                return;
            }
            sendJson(ex, 400, "{\"ok\":false,\"message\":\"unknown action\"}");
        });

        mockUpstreamServer.createContext("/api/redeem/google-extension", ex -> {
            byte[] payload = "PK\003\004mock-google-extension-zip-binary".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", mockExtContentType.get());
            ex.getResponseHeaders().add("Content-Disposition", mockExtDisposition.get());
            ex.getResponseHeaders().add("X-Api-Secret", "SHOULD_NEVER_LEAK");
            ex.getResponseHeaders().add("Set-Cookie", "upstream_sid=leak_should_drop");
            ex.sendResponseHeaders(200, payload.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(payload);
            }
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
        mockBalance.set(new BigDecimal("500.00"));
        mockLivePrice.set(new BigDecimal("36.50"));
        mockOrderBehavior.set("OK");
        mockQueryBehavior.set("OK");
        mockExtContentType.set("application/zip");
        mockExtDisposition.set("attachment; filename=\"helper-ext.zip\"");
        mockRedeemOutcome.set("SUCCEED_AFTER_CAPTCHA");
        createOrderCallCount.set(0);
        queryOrderCallCount.set(0);
        issuedUpstreamOrders.clear();
        redeemPollCounter.clear();
        logMockMailSender.clearRecords();
        for (int cid = 1; cid <= 20; cid++) {
            redisGuardService.deleteKey("upstream:alert:lowbal:" + cid);
        }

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

        // 重建内置三种发货方式
        jdbcTemplate.update("""
                INSERT INTO fulfillment_method
                    (builtin_code, name, type, required_fields_json, sort_order, created_at, updated_at)
                VALUES ('AUTO_CARD','自动发卡','VOUCHER','[]',10,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('UPSTREAM_API','上游自动发卡','UPSTREAM_API','[]',15,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('MANUAL_TOPUP','人工代充','MANUAL','[]',20,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """);
        FulfillmentMethodEntity upFm = fulfillmentMethodMapper.selectOne(
                new LambdaQueryWrapper<FulfillmentMethodEntity>()
                        .eq(FulfillmentMethodEntity::getBuiltinCode, "UPSTREAM_API")
                        .last("LIMIT 1"));
        upstreamMethodId = upFm.getId();

        var adminUser = adminAuthService.createAdminUser("upstream-admin", "AdminPass123!", null);
        adminAuthService.clearLoginGuardForTest("upstream-admin", adminUser.getId());
        var login = adminAuthService.login("upstream-admin", "AdminPass123!", "127.0.0.1", "junit");
        adminCookie = new Cookie(AdminAuthService.SESSION_COOKIE_NAME, login.rawSessionToken());

        Instant now = Instant.now();
        CategoryEntity cat = new CategoryEntity();
        cat.setName("GPT 会员");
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

        PaymentMethodEntity pm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getChannelType, "AGGREGATE_PAY")
                .eq(PaymentMethodEntity::getIsActive, 1)
                .orderByAsc(PaymentMethodEntity::getId)
                .last("LIMIT 1"));
        if (pm == null) {
            pm = new PaymentMethodEntity();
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
        }
        paymentMethodId = pm.getId();
    }

    @Test
    void fullHappyPathAndLocalStockIsolationAndOwnerAlertPrivacy() throws Exception {
        // 1. 站点配置设置店主告警邮箱，校验顾客端不暴露
        mockMvc.perform(put("/api/admin/site-config")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerAlertEmail\":\"boss-alert@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerAlertEmail").value("boss-alert@example.com"));

        mockMvc.perform(get("/api/shop/site-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerAlertEmail").doesNotExist());

        // 2. 新增上游渠道（不返回明文 secret）、Ping 低余额告警、同步 SKU
        mockBalance.set(new BigDecimal("80.00"));
        String channelId = createChannelAndSync(new BigDecimal("100.00"));

        // 低余额告警邮件已发送至 boss-alert@example.com（脱敏 bo***@example.com）
        assertTrue(logMockMailSender.recentRedactedRecords().stream()
                .anyMatch(m -> "bo***@example.com".equals(m.maskedRecipient())
                        && "OWNER_UPSTREAM_LOW_BALANCE".equals(m.templateCode())));
        mockBalance.set(new BigDecimal("500.00"));

        // 3. 创建商品并先导入 2 张本地剩余卡密，再切到 UPSTREAM_API 验证 localAvailableVoucherCount=2 防呆数
        String specId = createUpstreamSpec(channelId, new BigDecimal("42.00"));
        VoucherPoolEntity localPool = new VoucherPoolEntity();
        localPool.setSpecId(Long.parseLong(specId));
        localPool.setName("legacy pool");
        localPool.setLowStockThreshold(5);
        localPool.setStatus("ACTIVE");
        localPool.setCreatedAt(Instant.now());
        localPool.setUpdatedAt(Instant.now());
        voucherPoolMapper.insert(localPool);
        voucherInventoryService.importVoucherCode(localPool.getId(), "B-LEGACY", "LOCAL-OLD-1", null);
        voucherInventoryService.importVoucherCode(localPool.getId(), "B-LEGACY", "LOCAL-OLD-2", null);

        mockMvc.perform(get("/api/admin/specs/" + specId).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.localAvailableVoucherCount").value(2))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].fulfillmentType").value("UPSTREAM_API"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].upstreamChannelId").value(channelId))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].upstreamCurrentPrice").value("36.50"));

        // 4. 顾客下单 + 支付确认（事务内零 HTTP I/O -> PROCESSING）-> Outbox 异步拉卡 -> DELIVERED
        OrderService.CreateResponse created = createOrder(specId, "buyer@example.com");
        assertEquals(0, createOrderCallCount.get(), "下单前绝不能调上游扣款");

        PaymentConfirmService.ConfirmResult confirmed = paymentConfirmService.confirm(
                created.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-T1", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.UPSTREAM_PENDING, confirmed.outcome());

        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        outboxDispatcher.dispatchBatch(10);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        assertEquals(1, createOrderCallCount.get());

        // 校验本地卡密池零污染（仍只有 2 张 AVAILABLE 的旧卡，绝不把上游卡塞进 voucher_code）
        Long localTotal = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>());
        assertEquals(2L, localTotal);
        assertEquals(2L, voucherCodeMapper.countAvailableByPoolId(localPool.getId()));

        // 校验独立表 upstream_fulfillment_record 落库且加密存储
        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderNo, created.orderNo()));
        assertNotNull(rec);
        assertEquals("SUCCEEDED", rec.getStatus());
        assertNotNull(rec.getCodeCiphertext());
        assertTrue(rec.getCodeCiphertext().length > 0);

        // 校验买家发卡邮件已触发（不存明文，校验模板、收件人与正文长度）
        assertTrue(logMockMailSender.recentRedactedRecords().stream()
                .anyMatch(m -> "bu***@example.com".equals(m.maskedRecipient())
                        && "ORDER_DELIVERED".equals(m.templateCode())
                        && m.bodyLength() > 40));

        // 校验顾客端详情含 redeemMode=IN_SITE_PROXY，且显密返回真实卡密并写 voucher_viewed_at
        mockMvc.perform(get("/api/shop/orders/" + created.orderNo())
                        .header("X-Order-Token", created.orderAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fulfillmentStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.data.redeemMode").value("IN_SITE_PROXY"));

        mockMvc.perform(post("/api/shop/orders/" + created.orderNo() + "/delivery/reveal")
                        .header("X-Order-Token", created.orderAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.voucherCode", startsWith("UP-CARD-")))
                .andExpect(jsonPath("$.data.redeemMode").value("IN_SITE_PROXY"));

        ShopOrderEntity afterReveal = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertNotNull(afterReveal.getVoucherViewedAt());

        // 已显密触发退款高危拦截 70004
        mockMvc.perform(post("/api/admin/orders/" + created.orderNo() + "/refund")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"test\",\"refundMode\":\"OFFLINE_RECORD\",\"highRiskAcknowledged\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(70004));
    }

    @Test
    void concurrent8ThreadPaymentCallbacksShouldOnlyPurchaseOnceFromUpstream() throws Exception {
        String channelId = createChannelAndSync(new BigDecimal("100.00"));
        String specId = createUpstreamSpec(channelId, new BigDecimal("42.00"));
        OrderService.CreateResponse created = createOrder(specId, "concurrent@example.com");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PaymentConfirmService.ConfirmResult>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit((Callable<PaymentConfirmService.ConfirmResult>) () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return paymentConfirmService.confirm(
                        created.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-CONC-" + idx, "CALLBACK");
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        int pendingWinners = 0;
        for (Future<PaymentConfirmService.ConfirmResult> f : futures) {
            if (f.get(10, TimeUnit.SECONDS).outcome() == PaymentConfirmService.ConfirmOutcome.UPSTREAM_PENDING) {
                pendingWinners++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, pendingWinners);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        outboxDispatcher.dispatchBatch(10);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        assertEquals(1, createOrderCallCount.get(), "8 并发回调上游下单必须严格仅扣款 1 次");
    }

    @Test
    void upstreamTimeoutMustQueryBeforeRetryingAndRecoverCardWithoutDoubleCharge() throws Exception {
        String channelId = createChannelAndSync(new BigDecimal("100.00"));
        String specId = createUpstreamSpec(channelId, new BigDecimal("42.00"));
        mockOrderBehavior.set("TIMEOUT_BUT_ISSUED");

        OrderService.CreateResponse created = createOrder(specId, "timeout@example.com");
        paymentConfirmService.confirm(created.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-TMO", "CALLBACK");

        assertTrue(outboxDispatcher.awaitAsyncIdle(15, TimeUnit.SECONDS));
        outboxDispatcher.dispatchBatch(10);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        assertEquals(1, createOrderCallCount.get(), "超时严禁盲目重发 POST /orders");
        assertTrue(queryOrderCallCount.get() >= 1, "超时必须先执行查单确认");

        ShopOrderEntity order = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertEquals("COMPLETED", order.getOrderStatus());
        assertEquals("DELIVERED", order.getFulfillmentStatus());
    }

    @Test
    void maxCostPriceCircuitBreakerShouldBlockPurchaseBeforeChargingAndAlertOwner() throws Exception {
        String channelId = createChannelAndSync(new BigDecimal("100.00"));
        String specId = createUpstreamSpec(channelId, new BigDecimal("40.00"));

        // 上游突然涨价至 45.00 > max_cost_price 40.00
        mockLivePrice.set(new BigDecimal("45.00"));
        OrderService.CreateResponse created = createOrder(specId, "breaker@example.com");
        paymentConfirmService.confirm(created.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-BRK", "CALLBACK");

        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        assertEquals(0, createOrderCallCount.get(), "涨价熔断必须直接拦截，绝不调上游下单扣款");

        ShopOrderEntity order = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, created.orderNo()));
        assertEquals("PAID", order.getOrderStatus());
        assertEquals("OUT_OF_STOCK", order.getFulfillmentStatus());
        assertEquals(1, order.getNeedsAttention());
        assertEquals("UPSTREAM_PRICE_EXCEEDED", order.getAttentionReason());

        assertTrue(logMockMailSender.recentRedactedRecords().stream()
                .anyMatch(m -> "OWNER_UPSTREAM_PRICE_EXCEEDED".equals(m.templateCode())));
    }

    @Test
    void insufficientBalance402AndIpForbidden403FallbackToTodoAndSupportAdminRetryAndManualRescue() throws Exception {
        String channelId = createChannelAndSync(new BigDecimal("100.00"));
        String specId = createUpstreamSpec(channelId, new BigDecimal("42.00"));

        // A. HTTP 402 余额不足 -> 落待办 -> 充值恢复后管理端点击「重新向上游拉卡」成功
        mockOrderBehavior.set("HTTP_402");
        OrderService.CreateResponse orderA = createOrder(specId, "o402@example.com");
        paymentConfirmService.confirm(orderA.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-402", "CALLBACK");
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        mockMvc.perform(get("/api/admin/orders/" + orderA.orderNo()).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.fulfillmentStatus").value("OUT_OF_STOCK"))
                .andExpect(jsonPath("$.data.order.attentionReason").value("UPSTREAM_INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.data.upstreamFulfillment.failureCode").value("INSUFFICIENT_BALANCE"));

        // P0-1 回归：重试前查单遇到上游 500 未知错误时，必须 Fail-Closed 拦截绝不穿透重扣
        mockQueryBehavior.set("HTTP_500");
        int callsBeforeRetry = createOrderCallCount.get();
        mockMvc.perform(post("/api/admin/orders/" + orderA.orderNo() + "/upstream-retry").cookie(adminCookie))
                .andExpect(status().isOk());
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        assertEquals(callsBeforeRetry, createOrderCallCount.get(), "查单异常未知时严禁穿透调用 POST /orders 重扣");

        mockQueryBehavior.set("OK");
        mockOrderBehavior.set("OK");
        mockMvc.perform(post("/api/admin/orders/" + orderA.orderNo() + "/upstream-retry").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSING"));
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        outboxDispatcher.dispatchBatch(10);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        ShopOrderEntity afterRetry = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, orderA.orderNo()));
        assertEquals("COMPLETED", afterRetry.getOrderStatus());
        assertEquals("DELIVERED", afterRetry.getFulfillmentStatus());
        assertEquals(0, afterRetry.getNeedsAttention());

        // B. HTTP 403 IP 受限 -> 落待办 -> 管理端「手动补填卡密救急」
        mockOrderBehavior.set("HTTP_403");
        OrderService.CreateResponse orderB = createOrder(specId, "o403@example.com");
        paymentConfirmService.confirm(orderB.payment().paymentNo(), new BigDecimal("48.00"), "MOCK-403", "CALLBACK");
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        ShopOrderEntity stuckB = shopOrderMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getOrderNo, orderB.orderNo()));
        assertEquals("UPSTREAM_IP_FORBIDDEN", stuckB.getAttentionReason());

        mockMvc.perform(post("/api/admin/orders/" + orderB.orderNo() + "/manual-rescue-code")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"voucherCode\":\"RESCUE-CODE-9988\",\"note\":\"manual emergency fill\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.fulfillmentStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.data.upstreamFulfillment.sourceType").value("MANUAL_RESCUE"));

        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));
        outboxDispatcher.dispatchBatch(10);
        assertTrue(outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS));

        assertTrue(logMockMailSender.recentRedactedRecords().stream()
                .anyMatch(m -> "o4***@example.com".equals(m.maskedRecipient())
                        && "ORDER_DELIVERED".equals(m.templateCode())
                        && m.bodyLength() > 40));
    }

    @Test
    void inSiteRedeemFourStatesAndExtensionProxyAndZeroSessionPersistenceOrLogging() throws Exception {
        createChannelAndSync(new BigDecimal("100.00"));

        // 挂载 Logback Appender 捕获全链路日志，验证一次性 Session 凭证绝对零落库、零日志
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
        logAppender.start();
        rootLogger.addAppender(logAppender);

        String canarySessionToken = "CANARY_ONE_TIME_SESSION_SECRET_99112233";
        String sessionJson = "{\"user\":{\"email\":\"buyer@example.com\"},\"token\":\"" + canarySessionToken + "\"}";

        try {
            // 1. Lookup Google One 卡密 -> 动态显示插件下载按钮
            mockMvc.perform(post("/api/redeem/lookup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"G1-TEST-001\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.valid").value(true))
                    .andExpect(jsonPath("$.data.brandCode").value("google_one"))
                    .andExpect(jsonPath("$.data.activationGuide.showExtensionDownload").value(true))
                    .andExpect(jsonPath("$.data.activationGuide.extensionDownloadUrl", containsString("/api/redeem/google-extension")));

            // 2. 插件代理下载：即使上游恶意返回 text/html + inline 也强制降级 octet-stream + attachment 防同源 XSS，且剥离敏感头
            mockExtContentType.set("text/html; charset=utf-8");
            mockExtDisposition.set("inline; filename=\"helper-ext.zip\"");
            MvcResult dlRes = mockMvc.perform(get("/api/redeem/google-extension").param("code", "G1-TEST-001"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", "application/octet-stream"))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"helper-ext.zip\""))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().doesNotExist("X-Api-Secret"))
                    .andExpect(header().doesNotExist("Set-Cookie"))
                    .andReturn();
            assertTrue(dlRes.getResponse().getContentAsByteArray().length > 10);

            // 3. Submit 瞬时转发 Session 凭证
            mockMvc.perform(post("/api/redeem/submit")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(JSON.writeValueAsString(Map.of("code", "OC-GPT-TEST-1", "sessionJson", sessionJson))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.orderNo").value("RDM-OC-GPT-TEST-1"))
                    .andExpect(jsonPath("$.data.status").value("processing"));

            // 4. Poll 四态验证：processing -> awaiting_captcha -> succeeded
            mockMvc.perform(post("/api/redeem/poll")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"OC-GPT-TEST-1\",\"orderNo\":\"RDM-OC-GPT-TEST-1\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("processing"));

            mockMvc.perform(post("/api/redeem/poll")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"OC-GPT-TEST-1\",\"orderNo\":\"RDM-OC-GPT-TEST-1\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("awaiting_captcha"))
                    .andExpect(jsonPath("$.data.captcha.url").value("https://verify.example.com/challenge/1"))
                    .andExpect(jsonPath("$.data.captcha.expiresAt").isNotEmpty());

            mockMvc.perform(post("/api/redeem/poll")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"OC-GPT-TEST-1\",\"orderNo\":\"RDM-OC-GPT-TEST-1\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("succeeded"))
                    .andExpect(jsonPath("$.data.codeStatus").value("redeemed_succeeded"))
                    .andExpect(jsonPath("$.data.autoRenewDisabled").value(true));

            // 5. 失败退卡态（failed + unused_returned）
            mockRedeemOutcome.set("FAIL_RETURN");
            mockMvc.perform(post("/api/redeem/poll")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"OC-GPT-FAIL-1\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("failed"))
                    .andExpect(jsonPath("$.data.codeStatus").value("unused_returned"))
                    .andExpect(jsonPath("$.data.codeReturned").value(true));

            // 6. 安全红线断言：任何日志均严禁包含 Session 特征串
            boolean foundInLogs = logAppender.list.stream()
                    .anyMatch(ev -> String.valueOf(ev.getFormattedMessage()).contains(canarySessionToken));
            assertFalse(foundInLogs, "安全红线违规：一次性 Session 凭证绝对禁止写入任何日志");

            // 7. 安全红线断言：全库关键表严禁包含 Session 特征串
            assertEquals(0, countDbOccurrences("audit_log", "detail_json", canarySessionToken));
            assertEquals(0, countDbOccurrences("order_status_log", "reason", canarySessionToken));
            assertEquals(0, countDbOccurrences("outbox_task", "payload_json", canarySessionToken));
            assertEquals(0, countDbOccurrences("upstream_fulfillment_record", "failure_message", canarySessionToken));
            assertEquals(0, countDbOccurrences("notification_record", "last_error", canarySessionToken));
        } finally {
            rootLogger.detachAppender(logAppender);
            logAppender.stop();
        }
    }

    private int countDbOccurrences(String table, String column, String token) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE CAST(" + column + " AS CHAR) LIKE ?",
                Integer.class,
                "%" + token + "%");
        return cnt == null ? 0 : cnt;
    }

    private String createChannelAndSync(BigDecimal lowThreshold) throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/admin/upstream-channels")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "name", "主力直连上游",
                                "baseUrl", mockBaseUrl,
                                "apiKey", MOCK_KEY,
                                "apiSecret", MOCK_SECRET,
                                "redeemMode", "IN_SITE_PROXY",
                                "deliveryMode", "code_only",
                                "lowBalanceThreshold", lowThreshold))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.apiSecret").doesNotExist())
                .andExpect(jsonPath("$.data.apiSecretConfigured").value(true))
                .andReturn();
        String channelId = JSON.readTree(createRes.getResponse().getContentAsString()).path("data").path("id").asText();

        mockMvc.perform(post("/api/admin/upstream-channels/" + channelId + "/ping").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ok").value(true));

        mockMvc.perform(post("/api/admin/upstream-channels/" + channelId + "/sync-skus").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.syncedCount").value(1));

        return channelId;
    }

    private String createUpstreamSpec(String channelId, BigDecimal maxCostPrice) throws Exception {
        Map<String, Object> specBody = Map.of(
                "brandId", String.valueOf(brandId),
                "name", "Plus 月卡直充",
                "description", "上游自动发卡测试规格",
                "price", new BigDecimal("48.00"),
                "fulfillmentMethods", List.of(Map.of(
                        "fulfillmentType", "UPSTREAM_API",
                        "upstreamChannelId", channelId,
                        "upstreamSkuId", "sku-gpt-plus",
                        "upstreamProductId", "prod-gpt",
                        "maxCostPrice", maxCostPrice,
                        "active", true)));
        MvcResult createSpec = mockMvc.perform(post("/api/admin/specs")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(specBody)))
                .andExpect(status().isCreated())
                .andReturn();
        String specId = JSON.readTree(createSpec.getResponse().getContentAsString()).path("data").path("id").asText();

        SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
        spm.setSpecId(Long.parseLong(specId));
        spm.setPaymentMethodId(paymentMethodId);
        spm.setIsActive(1);
        spm.setSortOrder(1);
        specPaymentMethodMapper.insert(spm);

        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ON_SALE"));
        return specId;
    }

    private OrderService.CreateResponse createOrder(String specId, String email) {
        String emailHash = orderService.checkoutEmailHash(email);
        String ipHash = orderService.checkoutIpHash("127.0.0.1");
        redisGuardService.clearCheckoutAllForTest(emailHash, ipHash);
        orderService.sendCheckoutEmailCode(email, "127.0.0.1");
        String code = redisGuardService.getCheckoutCode(emailHash);
        return orderService.create(
                new OrderService.CreateRequest(
                        specId,
                        String.valueOf(upstreamMethodId),
                        String.valueOf(paymentMethodId),
                        1,
                        email,
                        false,
                        Map.of(),
                        code),
                "idem-" + UUID.randomUUID(),
                "127.0.0.1");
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

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
