package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.core.site.SiteConfigService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.ManualWorkOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.mapper.AdminSessionMapper;
import cn.mayouye.shop.infra.persistence.mapper.AuditLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.ManualWorkOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.NotificationRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * M2 管理后台全链路真库集成测试（真实 vm-test MySQL 8 + Redis 7）：
 * 覆盖 §6.1~§6.6 认证/TOTP/防爆破、商品上下架、卡密去重/显密/作废/补货唤醒、
 * 订单/待处理/人工代充/重发邮件、支付开关与加密配置、退款高危复核与二次确认、文件上传与站点配置缓存失效。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class M2AdminApiIntegrationTest {

    private static final String TEST_TOTP_SECRET = "JBSWY3DPEHPK3PXP";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private AdminSessionMapper adminSessionMapper;
    @Autowired private AuditLogMapper auditLogMapper;
    @Autowired private OrderService orderService;
    @Autowired private PaymentConfirmService paymentConfirmService;
    @Autowired private PaymentMethodMapper paymentMethodMapper;
    @Autowired private ShopOrderMapper shopOrderMapper;
    @Autowired private VoucherCodeMapper voucherCodeMapper;
    @Autowired private ManualWorkOrderMapper manualWorkOrderMapper;
    @Autowired private NotificationRecordMapper notificationRecordMapper;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private AesGcmCryptoService aesGcmCryptoService;
    @Autowired private SiteConfigService siteConfigService;
    @Autowired private PaymentGatewayRegistry paymentGatewayRegistry;
    @Autowired private RedisGuardService redisGuardService;

    @BeforeEach
    void resetTables() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Prior outbox async tasks must drain before test reset");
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
            "category",
            "file_asset"
        }) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");
        siteConfigService.evictPublicSiteConfigCache();
        adminAuthService.clearLoginGuardForTest("totp-admin", null);
        adminAuthService.clearLoginGuardForTest("lock-admin", null);
        adminAuthService.clearLoginGuardForTest("ops-admin", null);
        restoreSeedDefaults();
    }

    @AfterEach
    void restoreSeedDefaults() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Outbox async tasks must finish before leaving test");
        jdbcTemplate.update("UPDATE payment_method SET is_active = 0, config_ciphertext = '{}' WHERE channel_type = 'MANUAL_QR'");
        jdbcTemplate.update("UPDATE payment_method SET is_active = 1, config_ciphertext = '{}' WHERE provider_code = 'ZPAY'");
        jdbcTemplate.update("UPDATE site_setting SET setting_value = '深夜自助秒发卡密，支付后自动发送至收货邮箱' WHERE setting_key = 'announcement'");
        paymentGatewayRegistry.refreshZPayFromDb();
        siteConfigService.evictPublicSiteConfigCache();
    }

    @Test
    void adminAuthTotpSessionLockoutAndLogoutAll() throws Exception {
        var totpAdmin = adminAuthService.createAdminUser("totp-admin", "StrongPass2026!", TEST_TOTP_SECRET);
        adminAuthService.clearLoginGuardForTest("totp-admin", totpAdmin.getId());

        // 1. 未登录拦截 401 / 20003
        mockMvc.perform(get("/api/admin/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20003));

        // 2. 启用 TOTP 的管理员登录必须返回 403 / 20002 + 临时态 HttpOnly Cookie
        MvcResult loginRes = mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"totp-admin\",\"password\":\"StrongPass2026!\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20002))
                .andExpect(jsonPath("$.data.totpRequired").value(true))
                .andReturn();

        String setCookie = loginRes.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Lax"));
        String rawToken = extractCookieValue(setCookie, AdminAuthService.SESSION_COOKIE_NAME);
        assertNotNull(rawToken);

        // MySQL admin_session 仅存 SHA-256 哈希，不存明文 token
        Long plainMatches = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_session WHERE session_token_hash = ?", Long.class, rawToken);
        assertEquals(0L, plainMatches);
        Long hashMatches = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_session WHERE session_token_hash = ? AND totp_verified = 0",
                Long.class,
                AdminAuthService.sha256Hex(rawToken));
        assertEquals(1L, hashMatches);

        // 3. 未完成 TOTP 校验访问受保护接口返回 403 / 20002
        mockMvc.perform(get("/api/admin/auth/me")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20002));

        // 4. 错误 TOTP 被拒
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));

        // 5. 正确 RFC 6238 TOTP 升级会话为已认证态
        String validTotp = AdminAuthService.generateTotpCode(TEST_TOTP_SECRET, Instant.now());
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + validTotp + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("totp-admin"));

        mockMvc.perform(get("/api/admin/auth/me")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.totpEnabled").value(true));

        // 6. logout-all 吊销全部会话
        mockMvc.perform(post("/api/admin/auth/logout-all")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revokedSessions", greaterThanOrEqualTo(1)));

        mockMvc.perform(get("/api/admin/auth/me")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, rawToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20003));

        // 7. 连续 5 次错密码触发锁定 429 / 20004
        adminAuthService.createAdminUser("lock-admin", "LockPass2026!", null);
        for (int i = 0; i < 4; i++) {
            mockMvc.perform(post("/api/admin/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"lock-admin\",\"password\":\"wrong\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(20001));
        }
        mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"lock-admin\",\"password\":\"wrong\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(20004));
        adminAuthService.clearLoginGuardForTest("lock-admin", null);
    }

    @Autowired private cn.mayouye.shop.app.config.DefaultFulfillmentInitializer defaults;

    @Test
    void emptyCatalogGetsStableDefaults() {
        String sql = "SELECT id,name,type FROM fulfillment_method ORDER BY sort_order";
        assertTrue(jdbcTemplate.queryForList(sql).isEmpty());
        defaults.run(null);
        var rows = jdbcTemplate.queryForList(sql);
        assertEquals(3, rows.size());
        assertEquals("VOUCHER", rows.get(0).get("type"));
        assertEquals("UPSTREAM_API", rows.get(1).get("type"));
        assertEquals("MANUAL", rows.get(2).get("type"));
        assertEquals("自动发卡", rows.get(0).get("name"));
        assertEquals("上游自动发卡", rows.get(1).get("name"));
        assertEquals("人工代充", rows.get(2).get("name"));
        defaults.run(null);
        assertEquals(rows, jdbcTemplate.queryForList(sql));
    }

    @Test
    void legacyProductAndTemplateIdsRemainExplicitAndFailedEditsRollback() throws Exception {
        Cookie admin = loginOpsAdmin();
        String cat = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"AI\"}"))
                .andExpect(status().isCreated()).andReturn());
        String product = readDataId(mockMvc.perform(post("/api/admin/brands").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content(MAPPER.writeValueAsString(Map.of("categoryId", cat, "name", "Custom"))))
                .andExpect(status().isCreated()).andReturn());
        String template = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Custom\",\"type\":\"MANUAL\",\"description\":\"original\"}"))
                .andExpect(status().isCreated()).andReturn());
        defaults.run(null);
        String body = MAPPER.writeValueAsString(Map.of("productId", product, "name", "Legacy", "price", 10,
                "fulfillmentMethods", java.util.List.of(Map.of("templateId", template))));
        String id = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.brandId").value(product))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].templateId").value(template)).andReturn());
        String path = "/api/admin/specs/" + id;
        mockMvc.perform(put(path).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("categoryId", cat, "fulfillmentMethods",
                        java.util.List.of(Map.of("fulfillmentType","MANUAL_TOPUP","description","override"))))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.brandId").value(not(product)))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].templateId").value(not(template)));
        mockMvc.perform(put(path).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("name","invalid","fulfillmentMethods",
                        java.util.List.of(Map.of("fulfillmentType","AUTO_CARD","templateId",template))))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(path).cookie(admin)).andExpect(jsonPath("$.data.name").value("Legacy"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].description").value("override"));
        assertEquals("original", jdbcTemplate.queryForObject("SELECT description FROM fulfillment_method WHERE id=?",String.class,template));
        assertEquals("", jdbcTemplate.queryForObject("SELECT description FROM fulfillment_method WHERE builtin_code='MANUAL_TOPUP'",String.class));
    }

    @Test
    void directCategoryInlineMethodsCanBePublishedAndOrdered() throws Exception {
        defaults.run(null);
        Cookie admin = loginOpsAdmin();
        String cat = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Gemini\"}"))
                .andExpect(status().isCreated()).andReturn());
        String fields = "[{\"key\":\"account\",\"label\":\"账号\",\"required\":true,\"secret\":true}]";
        String body = MAPPER.writeValueAsString(Map.of("categoryId", cat, "name", "Plus", "price", 10,
                "fulfillmentMethods", java.util.List.of(
                        Map.of("fulfillmentType","AUTO_CARD","sortOrder",1),
                        Map.of("fulfillmentType","MANUAL_TOPUP","description","人工说明","sortOrder",2,
                                "requiredFieldsJson",fields,"priceDeltaOverride",2,"dailyLimit",1,"totalLimit",3))));
        MvcResult created = mockMvc.perform(post("/api/admin/specs").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.categoryId").value(cat))
                .andExpect(jsonPath("$.data.fulfillmentMethods[1].dailyLimit").value(1)).andReturn();
        String id = readDataId(created);
        var methods = MAPPER.readTree(created.getResponse().getContentAsByteArray()).path("data").path("fulfillmentMethods");
        String auto = methods.get(0).path("methodId").asText();
        String manual = methods.get(1).path("methodId").asText();
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM voucher_pool WHERE spec_id=?", Integer.class, Long.valueOf(id)));
        mockMvc.perform(get("/api/admin/specs").cookie(admin))
                .andExpect(jsonPath("$.data[0].fulfillmentMethods[1].totalLimit").value(3))
                .andExpect(jsonPath("$.data[0].categoryId").value(cat));
        String pm = jdbcTemplate.queryForObject("SELECT id FROM payment_method WHERE provider_code='ZPAY' LIMIT 1", String.class);
        mockMvc.perform(put("/api/admin/specs/"+id+"/payment-methods").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"paymentMethodIds\":[\""+pm+"\"]}"))
                .andExpect(status().isOk());
        String pool = jdbcTemplate.queryForObject("SELECT id FROM voucher_pool WHERE spec_id=?", String.class, Long.valueOf(id));
        mockMvc.perform(post("/api/admin/voucher-pools/"+pool+"/codes/import").cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"batchNo\":\"B01\",\"codesText\":\"TEST-CARD-00001\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/specs/"+id+"/publish").cookie(admin)).andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/categories/"+cat).cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Gemini Pro\"}")).andExpect(status().isOk());
        for (String route : java.util.List.of("/api/catalog", "/api/shop/products")) {
            mockMvc.perform(get(route).param("categoryId",cat)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].name").value("Gemini Pro"))
                    .andExpect(jsonPath("$.data[0].specs[0].id").value(id));
        }
        mockMvc.perform(put("/api/admin/specs/"+id).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fulfillmentMethods\":[]}")).andExpect(status().isBadRequest());
        String options = "/api/shop/specs/"+id+"/options";
        mockMvc.perform(get(options)).andExpect(jsonPath("$.data.fulfillmentMethods[0].type").value("VOUCHER"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[1].type").value("MANUAL"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[1].description").value("人工说明"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[1].requiredFields[0].secret").value(true))
                .andExpect(jsonPath("$.data.fulfillmentMethods[1].effectivePrice").value("12.00"));
        for (String method : java.util.List.of(auto, manual)) {
            String email = "direct"+method+"@example.com";
            var result = orderService.create(new OrderService.CreateRequest(id,method,pm,1,email,true,
                    method.equals(auto) ? Map.of() : Map.of("account","test"),seedCheckoutCode(email)), "direct-"+UUID.randomUUID());
            assertEquals(method.equals(auto) ? "VOUCHER" : "MANUAL",
                    jdbcTemplate.queryForObject("SELECT fulfillment_type FROM shop_order WHERE order_no=?",String.class,result.orderNo()));
        }
        mockMvc.perform(get(options)).andExpect(jsonPath("$.data.fulfillmentMethods[1].available").value(false));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM manual_work_order
                WHERE secret_fields_ciphertext IS NOT NULL AND JSON_LENGTH(public_fields_json)=0
                """, Integer.class));
        String email = "quota@example.com";
        var request = new OrderService.CreateRequest(id, manual, pm, 1, email, true,
                Map.of("account","sample"), seedCheckoutCode(email));
        assertEquals(ErrorCode.OUT_OF_STOCK, assertThrows(BusinessException.class,
                () -> orderService.create(request, "quota-"+UUID.randomUUID())).errorCode());
        jdbcTemplate.update("UPDATE shop_order SET created_at=UTC_TIMESTAMP()-INTERVAL 1 DAY WHERE spec_id=?", id);
        mockMvc.perform(get(options)).andExpect(jsonPath("$.data.fulfillmentMethods[1].manualRemaining").value(1));
        mockMvc.perform(put("/api/admin/specs/"+id).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("\"totalLimit\":3", "\"totalLimit\":1"))).andExpect(status().isOk());
        mockMvc.perform(get(options)).andExpect(jsonPath("$.data.fulfillmentMethods[1].available").value(false));
        jdbcTemplate.update("UPDATE shop_order SET order_status='CANCELLED' WHERE spec_id=?", id);
        mockMvc.perform(get(options)).andExpect(jsonPath("$.data.fulfillmentMethods[1].available").value(true));
        mockMvc.perform(put("/api/admin/specs/"+id).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("fulfillmentMethods", java.util.List.of(
                        Map.of("fulfillmentType", "MANUAL_TOPUP", "description", "切换人工"))))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.fulfillmentMethods.length()").value(1))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].fulfillmentType").value("MANUAL_TOPUP"));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spec_fulfillment_method WHERE spec_id=?", Integer.class, Long.valueOf(id)));
        mockMvc.perform(delete("/api/admin/categories/"+cat).cookie(admin)).andExpect(status().isOk());
        mockMvc.perform(get("/api/catalog").param("categoryId",cat)).andExpect(jsonPath("$.data").isEmpty());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM product_brand WHERE category_id=? AND status='OFFLINE'",Integer.class,cat));
    }

    @Test
    void catalogPublishGuardsInventoryDedupInvalidateAndRestockWakeup() throws Exception {
        Cookie adminCookie = loginOpsAdmin();

        // 1. 建分类 -> 建品牌 -> 建规格 -> 建发货方式
        String catId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"AI 会员\",\"sortOrder\":10,\"status\":\"ACTIVE\"}"))
                .andExpect(status().isCreated()).andReturn());

        String brandId = readDataId(mockMvc.perform(post("/api/admin/brands").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + catId + "\",\"name\":\"ChatGPT\",\"subtitle\":\"Plus\",\"status\":\"ON_SALE\",\"featured\":true}"))
                .andExpect(status().isCreated()).andReturn());

        // 非法协议演示视频链接必须被拦截（防 javascript: XSS）
        mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"非法视频规格\",\"price\":89.00,\"demoVideoUrl\":\"javascript:alert(1)\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));

        String specId = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Plus 月卡\",\"price\":89.00,\"costPrice\":60.00,\"mustRead\":\"须知\",\"mustReadAck\":true,\"redeemUrl\":\"https://redeem.example.com\",\"redeemBtnText\":\"去兑换\",\"redeemGuide\":\"步骤1\",\"demoVideoUrl\":\"https://video.example.com/v1\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.demoVideoUrl").value("https://video.example.com/v1"))
                .andReturn());

        // 修改商品规格时可更新演示视频链接，非法协议同样拦截
        mockMvc.perform(put("/api/admin/specs/" + specId).cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"demoVideoUrl\":\"javascript:void(0)\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));

        mockMvc.perform(put("/api/admin/specs/" + specId).cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"demoVideoUrl\":\"https://video.example.com/v2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.demoVideoUrl").value("https://video.example.com/v2"));

        String voucherMethodId = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"自动发卡\",\"type\":\"VOUCHER\",\"priceDelta\":0,\"requiredFieldsJson\":\"[]\"}"))
                .andExpect(status().isCreated()).andReturn());

        // 2. 未绑发货/支付/库存池禁止上架
        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30002));

        // 绑定发货方式与 ZPay 支付方式（此时仍无库存池，必须拦截）
        mockMvc.perform(put("/api/admin/specs/" + specId + "/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"methodId\":\"" + voucherMethodId + "\",\"active\":true,\"sortOrder\":1}]}"))
                .andExpect(status().isOk());

        PaymentMethodEntity zpay = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY").last("LIMIT 1"));
        mockMvc.perform(put("/api/admin/specs/" + specId + "/payment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpay.getId() + "\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30002));

        // 3. 创建库存池后上架成功，并验证 GAP-06 嵌套返回
        String poolId = readDataId(mockMvc.perform(post("/api/admin/voucher-pools").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specId + "\",\"name\":\"Plus 卡池\",\"lowStockThreshold\":2}"))
                .andExpect(status().isCreated()).andReturn());

        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ON_SALE"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].methodId").value(voucherMethodId))
                .andExpect(jsonPath("$.data.paymentMethodIds[0]").value(String.valueOf(zpay.getId())))
                .andExpect(jsonPath("$.data.redeemUrl").value("https://redeem.example.com"));

        // 4. 批量导入卡密（含重复行去重）
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolId + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-01\",\"codesText\":\"CODE-ALPHA-0001\\nCODE-ALPHA-0001\\nCODE-BETA-0002\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.successCount").value(2))
                .andExpect(jsonPath("$.data.duplicateCount").value(1));

        // 5. 分页列表仅返掩码，显密返明文 + no-store + 写审计，作废后释放 active_code_hash 允许重导
        MvcResult listRes = mockMvc.perform(get("/api/admin/voucher-pools/" + poolId + "/codes").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.records[0].codeMask", containsString("****")))
                .andReturn();
        String codeId = MAPPER.readTree(listRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("records").get(0).path("id").asText();

        MvcResult revealRes = mockMvc.perform(post("/api/admin/voucher-codes/" + codeId + "/reveal").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.code", startsWith("CODE-")))
                .andReturn();
        String revealedCode = MAPPER.readTree(revealRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("code").asText();

        mockMvc.perform(post("/api/admin/voucher-codes/" + codeId + "/invalidate").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"damaged\"}"))
                .andExpect(status().isOk());

        // 同码作废后可重新导入
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolId + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-02\",\"codesText\":\"" + revealedCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.successCount").value(1));

        // 6. 模拟超卖缺货订单后，补货自动唤醒发卡
        // 先清空可用卡密使订单进入 OUT_OF_STOCK
        var order1 = orderService.create(
                new OrderService.CreateRequest(specId, voucherMethodId, String.valueOf(zpay.getId()), 1, "oos@example.com", true, Map.of(), seedCheckoutCode("oos@example.com")),
                "idem-oos-" + UUID.randomUUID());
        jdbcTemplate.update("UPDATE voucher_code SET status='INVALID', invalidated_at=UTC_TIMESTAMP(3) WHERE pool_id=? AND status='AVAILABLE'", Long.valueOf(poolId));

        var oosConfirm = paymentConfirmService.confirm(order1.payment().paymentNo(), new BigDecimal("89.00"), "TRD-OOS-1", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.OUT_OF_STOCK, oosConfirm.outcome());

        // 待处理中心可见缺货订单
        mockMvc.perform(get("/api/admin/orders/todos").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAttentionCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.orders.records[0].orderNo").value(order1.orderNo()));

        // 导入新卡自动唤醒补发
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolId + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-RESTOCK\",\"codesText\":\"CODE-RESTOCK-9999\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.autoFulfilledOrders").value(1));

        mockMvc.perform(get("/api/admin/orders/" + order1.orderNo()).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.orderStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.order.fulfillmentStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.data.deliveredVoucherMask", containsString("****")));

        // 审计日志包含 VOUCHER_REVEAL 与 VOUCHER_INVALIDATE
        Long revealAudits = auditLogMapper.selectCount(new LambdaQueryWrapper<cn.mayouye.shop.infra.persistence.entity.AuditLogEntity>()
                .eq(cn.mayouye.shop.infra.persistence.entity.AuditLogEntity::getAction, "VOUCHER_REVEAL"));
        assertEquals(1L, revealAudits);
    }

    @Test
    void refundHighRiskGuardManualWorkOrderPaymentToggleFileAndSiteConfig() throws Exception {
        Cookie adminCookie = loginOpsAdmin();

        // 准备基础商品与两条发货方式（VOUCHER + MANUAL）
        String catId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"AI\",\"status\":\"ACTIVE\"}")).andReturn());
        String brandId = readDataId(mockMvc.perform(post("/api/admin/brands").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + catId + "\",\"name\":\"GPT\",\"status\":\"ON_SALE\"}")).andReturn());
        String specId = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Pro\",\"price\":199.00,\"mustReadAck\":false}")).andReturn());
        String voucherMethodId = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"自动发卡\",\"type\":\"VOUCHER\",\"requiredFieldsJson\":\"[]\"}")).andReturn());
        String manualMethodId = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"人工代充\",\"type\":\"MANUAL\",\"requiredFieldsJson\":\"[]\"}")).andReturn());
        String poolId = readDataId(mockMvc.perform(post("/api/admin/voucher-pools").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specId + "\",\"name\":\"Pro 卡池\"}")).andReturn());
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolId + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-PRO\",\"codesText\":\"PRO-KEY-0001\"}"))
                .andExpect(status().isOk());

        PaymentMethodEntity zpay = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY").last("LIMIT 1"));
        PaymentMethodEntity manualQr = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getChannelType, "MANUAL_QR").last("LIMIT 1"));

        mockMvc.perform(put("/api/admin/specs/" + specId + "/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"methodId\":\"" + voucherMethodId + "\",\"active\":true,\"sortOrder\":1},{\"methodId\":\"" + manualMethodId + "\",\"active\":true,\"sortOrder\":2}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/specs/" + specId + "/payment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpay.getId() + "\",\"" + manualQr.getId() + "\"]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isOk());

        // 1. 人工收款码备用开关切换 + 加密网关配置（绝不回显明文 key）
        mockMvc.perform(put("/api/admin/payment-methods/" + manualQr.getId()).cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(true));

        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://zpayz.cn\",\"pid\":\"10001234\",\"key\":\"SUPER_SECRET_KEY_XYZ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gatewayKeyConfigured").value(true))
                .andExpect(content().string(not(containsString("SUPER_SECRET_KEY_XYZ"))));

        // SSRF 与非 HTTPS 网关地址拦截（P2 安全加固）
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"http://zpayz.cn\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://127.0.0.1:8080\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://169.254.169.254/latest\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://[fc00::1]/pay\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://[fd12:3456:789a::1]/pay\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
        mockMvc.perform(put("/api/admin/payment-methods/" + zpay.getId() + "/gateway-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gatewayBaseUrl\":\"https://[::1]/pay\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));

        // 2. 自动发卡订单 -> 发卡显密 -> 退款高危拦截 (70004) -> 确认高危后二次确认完成退款
        var voucherOrder = orderService.create(
                new OrderService.CreateRequest(specId, voucherMethodId, String.valueOf(zpay.getId()), 1, "refund@example.com", true, Map.of(), seedCheckoutCode("refund@example.com")),
                "idem-rfd-" + UUID.randomUUID());
        var confirmRes = paymentConfirmService.confirm(voucherOrder.payment().paymentNo(), new BigDecimal("199.00"), "TRD-RFD-1", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.DELIVERED, confirmRes.outcome());
        outboxDispatcher.dispatchTaskById(confirmRes.outboxTaskId());
        orderService.reveal(voucherOrder.orderNo());

        // 重发交付邮件应写入新 SENT 通知记录
        mockMvc.perform(post("/api/admin/orders/" + voucherOrder.orderNo() + "/resend-email").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outboxTaskId").isString());

        // 未勾选高危复核 -> 强制拦截 409 / 70004
        mockMvc.perform(post("/api/admin/orders/" + voucherOrder.orderNo() + "/refund").cookie(adminCookie)
                        .header("Idempotency-Key", "rfd-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"customer request\",\"refundMode\":\"OFFLINE_RECORD\",\"highRiskAcknowledged\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(70004));

        // 显式确认高危复核 -> 201 PENDING_CONFIRM -> 禁止重试发卡 -> 二次确认 SUCCEEDED
        String refundId = readDataId(mockMvc.perform(post("/api/admin/orders/" + voucherOrder.orderNo() + "/refund").cookie(adminCookie)
                        .header("Idempotency-Key", "rfd-key-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"after manual review\",\"refundMode\":\"OFFLINE_RECORD\",\"highRiskAcknowledged\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING_CONFIRM"))
                .andExpect(jsonPath("$.data.highRiskVoucherExposed").value(true))
                .andReturn());

        mockMvc.perform(post("/api/admin/orders/" + voucherOrder.orderNo() + "/retry-fulfillment").cookie(adminCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));

        mockMvc.perform(post("/api/admin/refunds/" + refundId + "/confirm").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"offline paid back\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));

        // 3. 人工代充工单：publicFields 默认返回、secret 显密审计、接单、完成、擦除敏感资料
        var manualOrder = orderService.create(
                new OrderService.CreateRequest(specId, manualMethodId, String.valueOf(manualQr.getId()), 1, "manual@example.com", true, Map.of(), seedCheckoutCode("manual@example.com")),
                "idem-man-" + UUID.randomUUID());
        mockMvc.perform(post("/api/admin/orders/" + manualOrder.orderNo() + "/confirm-payment").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"qr verified\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("MANUAL_PENDING"));

        ManualWorkOrderEntity wo = manualWorkOrderMapper.selectOne(new LambdaQueryWrapper<ManualWorkOrderEntity>()
                .last("LIMIT 1"));
        assertNotNull(wo);
        wo.setSecretFieldsCiphertext(Base64.getEncoder().encodeToString(
                aesGcmCryptoService.encrypt("{\"accountPassword\":\"TEMP-PASS-123\"}")));
        manualWorkOrderMapper.updateById(wo);

        mockMvc.perform(get("/api/admin/manual-work-orders").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].hasSecretFields").value(true))
                .andExpect(content().string(not(containsString("TEMP-PASS-123"))));

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/reveal-secret").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.secretFields.accountPassword").value("TEMP-PASS-123"));

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/start").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSING"));

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/complete").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resultMessage\":\"已为您开通 Pro 会员\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/wipe-secret").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasSecretFields").value(false));

        // 4. 文件上传 PUBLIC vs PRIVATE 隔离 + 站点配置更新失效 Redis 缓存 + Dashboard 概览
        MockMultipartFile pubImg = new MockMultipartFile("file", "qr.png", "image/png", new byte[] {(byte) 137, 80, 78, 71});
        MvcResult pubUp = mockMvc.perform(multipart("/api/admin/files/upload").file(pubImg)
                        .param("visibility", "PUBLIC").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publicUrl", startsWith("/api/shop/files/")))
                .andReturn();
        String pubKey = MAPPER.readTree(pubUp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("fileKey").asText();
        mockMvc.perform(get("/api/shop/files/" + pubKey)).andExpect(status().isOk());

        MockMultipartFile privImg = new MockMultipartFile("file", "proof.png", "image/png", new byte[] {(byte) 137, 80, 78, 71});
        MvcResult privUp = mockMvc.perform(multipart("/api/admin/files/upload").file(privImg)
                        .param("visibility", "PRIVATE").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publicUrl", startsWith("/api/admin/files/")))
                .andReturn();
        String privKey = MAPPER.readTree(privUp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("fileKey").asText();
        mockMvc.perform(get("/api/shop/files/" + privKey)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/admin/files/" + privKey).cookie(adminCookie)).andExpect(status().isOk());

        // 站点配置更新立即失效公开缓存
        mockMvc.perform(get("/api/shop/site-config"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/site-config").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"siteName\":\"麻油夜宵AI小铺\",\"announcement\":\"M2 公告实时生效\",\"upcomingBrands\":[\"Gemini\",\"Claude\"]}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/shop/site-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.announcement").value("M2 公告实时生效"));

        mockMvc.perform(get("/api/admin/dashboard/summary").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.todayOrderCount", greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.dailyTrends", hasSize(7)))
                .andExpect(jsonPath("$.data.dailyTrends[6].totalOrderCount", greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown", hasSize(3)))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[0].fulfillmentType").value("VOUCHER"))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[1].fulfillmentType").value("UPSTREAM_API"))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[2].fulfillmentType").value("MANUAL"))
                .andExpect(jsonPath("$.data.specStockLevels", hasSize(1)))
                .andExpect(jsonPath("$.data.specStockLevels[0].specId").value(specId))
                .andExpect(jsonPath("$.data.specStockLevels[0].brandName").value("GPT"))
                .andExpect(jsonPath("$.data.specStockLevels[0].specName").value("Pro"))
                .andExpect(jsonPath("$.data.specStockLevels[0].availableCount").value(0))
                .andExpect(jsonPath("$.data.specStockLevels[0].stockLevel").value("EMPTY"));

        // 5. 订单管理页增强筛选：支持 fulfillmentType（标准值与别名）、paymentStatus、needsAttention、attentionReason 及人工代充摘要
        mockMvc.perform(get("/api/admin/orders")
                        .param("fulfillmentType", "MANUAL_RECHARGE")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].orderNo").value(manualOrder.orderNo()))
                .andExpect(jsonPath("$.data.records[0].fulfillmentType").value("MANUAL"))
                .andExpect(jsonPath("$.data.records[0].manualWorkOrderId").value(String.valueOf(wo.getId())))
                .andExpect(jsonPath("$.data.records[0].manualWorkOrderStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.records[0].manualHasSecretFields").value(false));

        mockMvc.perform(get("/api/admin/orders")
                        .param("fulfillmentType", "AUTO_VOUCHER")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].orderNo").value(voucherOrder.orderNo()))
                .andExpect(jsonPath("$.data.records[0].fulfillmentType").value("VOUCHER"));

        mockMvc.perform(get("/api/admin/orders")
                        .param("paymentStatus", "PAID")
                        .param("fulfillmentType", "MANUAL")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].orderNo").value(manualOrder.orderNo()));
    }

    @Test
    void dashboardSummaryOrdersStockLevelsAndTrendsWithAttentionFilter() throws Exception {
        Cookie adminCookie = loginOpsAdmin();

        String catId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"AI\",\"status\":\"ACTIVE\"}")).andReturn());
        String brandId = readDataId(mockMvc.perform(post("/api/admin/brands").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + catId + "\",\"name\":\"ChatGPT\",\"status\":\"ON_SALE\"}")).andReturn());
        String specHealthy = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Plus 月卡\",\"price\":89.00,\"mustReadAck\":false}")).andReturn());
        String specLow = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Team 月卡\",\"price\":149.00,\"mustReadAck\":false}")).andReturn());
        String specEmpty = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Pro 月卡\",\"price\":199.00,\"mustReadAck\":false}")).andReturn());

        String poolHealthy = readDataId(mockMvc.perform(post("/api/admin/voucher-pools").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specHealthy + "\",\"name\":\"Plus池\",\"lowStockThreshold\":2}")).andReturn());
        String poolLow = readDataId(mockMvc.perform(post("/api/admin/voucher-pools").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specLow + "\",\"name\":\"Team池\",\"lowStockThreshold\":3}")).andReturn());
        readDataId(mockMvc.perform(post("/api/admin/voucher-pools").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specEmpty + "\",\"name\":\"Pro池\",\"lowStockThreshold\":2}")).andReturn());

        mockMvc.perform(post("/api/admin/voucher-pools/" + poolHealthy + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-H\",\"codesText\":\"H-1\\nH-2\\nH-3\\nH-4\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolLow + "/codes/import").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"B-L\",\"codesText\":\"L-1\\nL-2\"}"))
                .andExpect(status().isOk());

        String voucherMethodId = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"自动发卡\",\"type\":\"VOUCHER\",\"requiredFieldsJson\":\"[]\"}")).andReturn());
        PaymentMethodEntity zpay = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY").last("LIMIT 1"));
        mockMvc.perform(put("/api/admin/specs/" + specHealthy + "/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"methodId\":\"" + voucherMethodId + "\",\"active\":true,\"sortOrder\":1}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/specs/" + specHealthy + "/payment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpay.getId() + "\"]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/specs/" + specHealthy + "/publish").cookie(adminCookie))
                .andExpect(status().isOk());

        var paidOrder = orderService.create(
                new OrderService.CreateRequest(specHealthy, voucherMethodId, String.valueOf(zpay.getId()), 1, "trend@example.com", true, Map.of(), seedCheckoutCode("trend@example.com")),
                "idem-trend-" + UUID.randomUUID());
        paymentConfirmService.confirm(paidOrder.payment().paymentNo(), new BigDecimal("89.00"), "TRD-TREND-1", "CALLBACK");

        // 模拟一条异常单用于验证 /api/admin/orders?needsAttention=true&attentionReason=OUT_OF_STOCK
        jdbcTemplate.update(
                "UPDATE shop_order SET needs_attention = 1, attention_reason = 'OUT_OF_STOCK' WHERE order_no = ?",
                paidOrder.orderNo());

        mockMvc.perform(get("/api/admin/dashboard/summary").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lowStockPoolCount").value(2))
                .andExpect(jsonPath("$.data.dailyTrends", hasSize(7)))
                .andExpect(jsonPath("$.data.dailyTrends[6].paidAmountCents").value(8900))
                .andExpect(jsonPath("$.data.dailyTrends[6].paidOrderCount").value(1))
                .andExpect(jsonPath("$.data.dailyTrends[6].totalOrderCount").value(1))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[0].fulfillmentType").value("VOUCHER"))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[0].paidOrderCount").value(1))
                .andExpect(jsonPath("$.data.fulfillmentBreakdown[0].paidAmountCents").value(8900))
                .andExpect(jsonPath("$.data.specStockLevels", hasSize(3)))
                .andExpect(jsonPath("$.data.specStockLevels[0].specId").value(specEmpty))
                .andExpect(jsonPath("$.data.specStockLevels[0].stockLevel").value("EMPTY"))
                .andExpect(jsonPath("$.data.specStockLevels[1].specId").value(specLow))
                .andExpect(jsonPath("$.data.specStockLevels[1].stockLevel").value("LOW"))
                .andExpect(jsonPath("$.data.specStockLevels[2].specId").value(specHealthy))
                .andExpect(jsonPath("$.data.specStockLevels[2].stockLevel").value("HEALTHY"));

        mockMvc.perform(get("/api/admin/orders")
                        .param("needsAttention", "true")
                        .param("attentionReason", "OUT_OF_STOCK")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].orderNo").value(paidOrder.orderNo()));

        mockMvc.perform(get("/api/admin/orders")
                        .param("needsAttention", "true")
                        .param("attentionReason", "PROOF_PENDING")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void manualOrderPreservesCustomerFieldsSetsManualPendingAndMultiReasonTodosPaginate() throws Exception {
        Cookie adminCookie = loginOpsAdmin();

        String catId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"AI\",\"status\":\"ACTIVE\"}")).andReturn());
        String brandId = readDataId(mockMvc.perform(post("/api/admin/brands").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + catId + "\",\"name\":\"ChatGPT\",\"status\":\"ON_SALE\"}")).andReturn());
        String specId = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandId\":\"" + brandId + "\",\"name\":\"Pro 人工代充\",\"price\":199.00,\"mustReadAck\":false}")).andReturn());
        String requiredFields = "[{\\\"key\\\":\\\"account\\\",\\\"label\\\":\\\"登录账号\\\",\\\"required\\\":true,\\\"secret\\\":false},{\\\"key\\\":\\\"password\\\",\\\"label\\\":\\\"登录密码\\\",\\\"required\\\":true,\\\"secret\\\":true}]";
        String manualMethodId = readDataId(mockMvc.perform(post("/api/admin/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"人工代充\",\"type\":\"MANUAL\",\"requiredFieldsJson\":\"" + requiredFields + "\"}"))
                .andExpect(status().isCreated()).andReturn());

        PaymentMethodEntity zpay = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY").last("LIMIT 1"));
        mockMvc.perform(put("/api/admin/specs/" + specId + "/fulfillment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"methodId\":\"" + manualMethodId + "\",\"active\":true,\"sortOrder\":0}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/specs/" + specId + "/payment-methods").cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpay.getId() + "\"]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/specs/" + specId + "/publish").cookie(adminCookie))
                .andExpect(status().isOk());

        // 1. 缺少必填人工字段应拦截 400（且不得误消费已下发验证码）
        String manualBuyerCode = seedCheckoutCode("buyer@example.com");
        mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", "idem-missing-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specId + "\",\"fulfillmentMethodId\":\"" + manualMethodId
                                + "\",\"paymentMethodId\":\"" + zpay.getId()
                                + "\",\"quantity\":1,\"email\":\"buyer@example.com\",\"emailVerifyCode\":\"" + manualBuyerCode
                                + "\",\"mustReadAck\":true,\"customerFields\":{\"account\":\"account@example.com\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));

        // 2. 携带公开字段 + 敏感字段下单（复用同一未被误消费的验证码），未付款前不得出现在活跃人工工单列表中
        MvcResult createRes = mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", "idem-manual-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"specId\":\"" + specId + "\",\"fulfillmentMethodId\":\"" + manualMethodId
                                + "\",\"paymentMethodId\":\"" + zpay.getId()
                                + "\",\"quantity\":1,\"email\":\"buyer@example.com\",\"emailVerifyCode\":\"" + manualBuyerCode
                                + "\",\"mustReadAck\":true,\"customerFields\":{\"account\":\"account@example.com\",\"password\":\"TopSecret#2026\"}}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdData = MAPPER.readTree(createRes.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        String orderNo = createdData.path("orderNo").asText();
        String paymentNo = createdData.path("payment").path("paymentNo").asText();

        mockMvc.perform(get("/api/admin/manual-work-orders").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/admin/manual-work-orders").param("status", "AWAITING_PAYMENT").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 未付款工单（AWAITING_PAYMENT）必须禁止查看详情、显密、擦除及接单/完成/失败
        ManualWorkOrderEntity awaitingWo = manualWorkOrderMapper.selectOne(new LambdaQueryWrapper<ManualWorkOrderEntity>()
                .eq(ManualWorkOrderEntity::getStatus, "AWAITING_PAYMENT")
                .last("LIMIT 1"));
        assertNotNull(awaitingWo);
        mockMvc.perform(get("/api/admin/manual-work-orders/" + awaitingWo.getId()).cookie(adminCookie))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/admin/manual-work-orders/" + awaitingWo.getId() + "/reveal-secret").cookie(adminCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(post("/api/admin/manual-work-orders/" + awaitingWo.getId() + "/wipe-secret").cookie(adminCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(post("/api/admin/manual-work-orders/" + awaitingWo.getId() + "/start").cookie(adminCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        Integer stillEncryptedBeforePay = jdbcTemplate.queryForObject(
                "SELECT CASE WHEN secret_fields_ciphertext IS NOT NULL THEN 1 ELSE 0 END FROM manual_work_order WHERE id = ?",
                Integer.class,
                awaitingWo.getId());
        assertEquals(1, stillEncryptedBeforePay);

        // 3. 支付确认后：进入 MANUAL_PENDING（而非 PROOF_PENDING），公开字段可见，敏感字段加密存管且不回显列表
        var confirmRes = paymentConfirmService.confirm(paymentNo, new BigDecimal("199.00"), "TRD-MAN-001", "CALLBACK");
        assertEquals(PaymentConfirmService.ConfirmOutcome.MANUAL_PENDING, confirmRes.outcome());

        mockMvc.perform(get("/api/admin/orders/todos").param("attentionReason", "MANUAL_PENDING").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.total").value(1))
                .andExpect(jsonPath("$.data.orders.records[0].orderNo").value(orderNo))
                .andExpect(jsonPath("$.data.orders.records[0].attentionReason").value("MANUAL_PENDING"))
                .andExpect(jsonPath("$.data.orders.records[0].manualPublicFields.account").value("account@example.com"))
                .andExpect(jsonPath("$.data.orders.records[0].manualHasSecretFields").value(true))
                .andExpect(content().string(not(containsString("TopSecret#2026"))));

        mockMvc.perform(get("/api/admin/orders/todos").param("attentionReason", "PROOF_PENDING").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.total").value(0));

        ManualWorkOrderEntity wo = manualWorkOrderMapper.selectOne(new LambdaQueryWrapper<ManualWorkOrderEntity>()
                .eq(ManualWorkOrderEntity::getOrderId, confirmRes.orderId())
                .last("LIMIT 1"));
        assertNotNull(wo);
        assertEquals("PENDING", wo.getStatus());

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/reveal-secret").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.secretFields.password").value("TopSecret#2026"));

        mockMvc.perform(post("/api/admin/manual-work-orders/" + wo.getId() + "/wipe-secret").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasSecretFields").value(false));
        Integer wipedInDb = jdbcTemplate.queryForObject(
                "SELECT CASE WHEN secret_fields_ciphertext IS NULL THEN 1 ELSE 0 END FROM manual_work_order WHERE id = ?",
                Integer.class,
                wo.getId());
        assertEquals(1, wipedInDb);

        // 4. 逗号分隔多原因待办查询：2 条 FULFILLMENT_FAILED 被 55 条更新的 PROOF_PENDING 挤压后仍必须完整查出并支持分页
        jdbcTemplate.update(
                "UPDATE shop_order SET needs_attention = 1, attention_reason = 'FULFILLMENT_FAILED', updated_at = '2026-12-28 00:00:00.000' WHERE order_no = ?",
                orderNo);
        for (int i = 0; i < 55; i++) {
            String suffix = String.format("SYNTH%03d", i);
            String reason = i == 0 ? "FULFILLMENT_FAILED" : "PROOF_PENDING";
            String ts = i == 0 ? "2026-12-28 00:01:00.000" : "2026-12-29 01:00:00.000";
            jdbcTemplate.update(
                    "INSERT INTO shop_order (order_no, idempotency_key, email, client_ip, spec_id, fulfillment_method_id, fulfillment_type, payment_method_id, "
                            + "product_name_snapshot, spec_name_snapshot, fulfillment_name_snapshot, redeem_url_snapshot, redeem_btn_text_snapshot, redeem_guide_snapshot, "
                            + "unit_price, quantity, total_amount, currency, order_status, payment_status, fulfillment_status, needs_attention, attention_reason, expired_at, created_at, updated_at) "
                            + "VALUES (?, ?, 'synth@example.com', '127.0.0.1', ?, ?, 'VOUCHER', ?, 'ChatGPT', 'Pro', '自动发卡', '', '', '', 199.00, 1, 199.00, 'CNY', "
                            + "'PAID', 'PAID', 'FAILED', 1, ?, '2026-12-30 00:00:00.000', ?, ?)",
                    "ORD20261229" + suffix, "idem-synth-" + suffix, Long.valueOf(specId), Long.valueOf(manualMethodId),
                    zpay.getId(), reason, ts, ts);
        }

        mockMvc.perform(get("/api/admin/orders/todos")
                        .param("attentionReason", "PAID_AFTER_CANCEL,DUPLICATE_PAYMENT,AMOUNT_MISMATCH,PAYMENT_UNKNOWN,REFUND_FAILED,FULFILLMENT_FAILED")
                        .param("page", "1")
                        .param("pageSize", "10")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.total").value(2))
                .andExpect(jsonPath("$.data.orders.records", hasSize(2)));
    }

    @Test
    void specTieredDeleteGuardsUnissuedCardsPhysicalDeletesOrderlessAndArchivesOrdered() throws Exception {
        defaults.run(null);
        Cookie admin = loginOpsAdmin();
        String zpayId = jdbcTemplate.queryForObject(
                "SELECT id FROM payment_method WHERE provider_code = 'ZPAY' LIMIT 1", String.class);

        // ===== 场景 A：无历史订单商品 -> 未发/锁定卡密拦截 -> 作废后物理删除 -> 空分类彻底物理删除 =====
        String emptyCatId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"临时测试分类\"}"))
                .andExpect(status().isCreated())
                .andReturn());

        String orderlessSpecId = readDataId(mockMvc.perform(post("/api/admin/specs").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of(
                                "categoryId", emptyCatId,
                                "name", "无单测试商品",
                                "price", 9.90,
                                "fulfillmentMethods", java.util.List.of(Map.of("fulfillmentType", "AUTO_CARD"))))))
                .andExpect(status().isCreated())
                .andReturn());

        mockMvc.perform(put("/api/admin/specs/" + orderlessSpecId + "/payment-methods").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpayId + "\"]}"))
                .andExpect(status().isOk());

        String poolAId = jdbcTemplate.queryForObject(
                "SELECT id FROM voucher_pool WHERE spec_id = ?", String.class, Long.valueOf(orderlessSpecId));
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolAId + "/codes/import").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"DEL-A\",\"codesText\":\"UNISSUED-CARD-001\"}"))
                .andExpect(status().isOk());

        // A1. 存在 AVAILABLE 卡密 -> 409 拦截删除
        mockMvc.perform(delete("/api/admin/specs/" + orderlessSpecId).cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003))
                .andExpect(jsonPath("$.message", containsString("未发放/锁定卡密")));

        // A2. 存在 LOCKED 卡密同样拦截（防绕过）
        Long codeAId = jdbcTemplate.queryForObject(
                "SELECT id FROM voucher_code WHERE pool_id = ? LIMIT 1", Long.class, Long.valueOf(poolAId));
        jdbcTemplate.update("UPDATE voucher_code SET status = 'LOCKED' WHERE id = ?", codeAId);
        mockMvc.perform(delete("/api/admin/specs/" + orderlessSpecId).cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));

        // A3. 恢复 AVAILABLE 并作废为 INVALID -> 物理删除成功，零孤儿记录
        jdbcTemplate.update("UPDATE voucher_code SET status = 'AVAILABLE' WHERE id = ?", codeAId);
        mockMvc.perform(post("/api/admin/voucher-codes/" + codeAId + "/invalidate").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"clear before delete\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/admin/specs/" + orderlessSpecId).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderlessSpecId))
                .andExpect(jsonPath("$.data.action").value("DELETED"));

        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM product_spec WHERE id = ?", Integer.class, Long.valueOf(orderlessSpecId)));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM voucher_pool WHERE spec_id = ?", Integer.class, Long.valueOf(orderlessSpecId)));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM voucher_code WHERE pool_id = ?", Integer.class, Long.valueOf(poolAId)));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spec_fulfillment_method WHERE spec_id = ?", Integer.class, Long.valueOf(orderlessSpecId)));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spec_payment_method WHERE spec_id = ?", Integer.class, Long.valueOf(orderlessSpecId)));

        // A4. 删完商品后空分类可彻底物理删除（含自动生成的默认 brand，不报 FK 500）
        mockMvc.perform(delete("/api/admin/categories/" + emptyCatId).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(emptyCatId))
                .andExpect(jsonPath("$.data.action").value("DELETED"));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM category WHERE id = ?", Integer.class, Long.valueOf(emptyCatId)));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM product_brand WHERE category_id = ?", Integer.class, Long.valueOf(emptyCatId)));

        // ===== 场景 B：有历史订单商品（0.01 元测试单）-> 清空余卡后归档隐藏 -> 顾客端不可见不可下单，历史订单与对账完整可读 =====
        String orderedCatId = readDataId(mockMvc.perform(post("/api/admin/categories").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"真单测试分类\"}"))
                .andExpect(status().isCreated())
                .andReturn());

        MvcResult createdB = mockMvc.perform(post("/api/admin/specs").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of(
                                "categoryId", orderedCatId,
                                "name", "0.01 测试商品",
                                "price", 0.01,
                                "fulfillmentMethods", java.util.List.of(Map.of("fulfillmentType", "AUTO_CARD"))))))
                .andExpect(status().isCreated())
                .andReturn();
        String orderedSpecId = readDataId(createdB);
        String autoMethodId = MAPPER.readTree(createdB.getResponse().getContentAsByteArray())
                .path("data").path("fulfillmentMethods").get(0).path("methodId").asText();

        mockMvc.perform(put("/api/admin/specs/" + orderedSpecId + "/payment-methods").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodIds\":[\"" + zpayId + "\"]}"))
                .andExpect(status().isOk());

        String poolBId = jdbcTemplate.queryForObject(
                "SELECT id FROM voucher_pool WHERE spec_id = ?", String.class, Long.valueOf(orderedSpecId));
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolBId + "/codes/import").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"DEL-B\",\"codesText\":\"ORDERED-CARD-001\\nLEFTOVER-CARD-002\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/specs/" + orderedSpecId + "/publish").cookie(admin))
                .andExpect(status().isOk());

        // 下单并支付成功（消费 1 张卡密，剩余 1 张未发卡密）
        String buyerEmail = "archive-buyer@example.com";
        var orderRes = orderService.create(
                new OrderService.CreateRequest(
                        orderedSpecId, autoMethodId, zpayId, 1, buyerEmail, true, Map.of(), seedCheckoutCode(buyerEmail)),
                "archive-order-" + UUID.randomUUID());
        paymentConfirmService.confirm(orderRes.payment().paymentNo(), new BigDecimal("0.01"), "TRD-ARC-001", "CALLBACK");

        // B1. 仍有 1 张未发卡密 -> 拦截 409
        mockMvc.perform(delete("/api/admin/specs/" + orderedSpecId).cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));

        // 作废剩余 1 张未发卡密
        Long leftoverCodeId = jdbcTemplate.queryForObject(
                "SELECT id FROM voucher_code WHERE pool_id = ? AND status = 'AVAILABLE' LIMIT 1",
                Long.class,
                Long.valueOf(poolBId));
        mockMvc.perform(post("/api/admin/voucher-codes/" + leftoverCodeId + "/invalidate").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"clear leftover before archive\"}"))
                .andExpect(status().isOk());

        // B2. 删除有单商品 -> 自动归档 ARCHIVED，卡密池暂停 PAUSED，再次删除幂等返回 ARCHIVED
        mockMvc.perform(delete("/api/admin/specs/" + orderedSpecId).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderedSpecId))
                .andExpect(jsonPath("$.data.action").value("ARCHIVED"));
        mockMvc.perform(delete("/api/admin/specs/" + orderedSpecId).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("ARCHIVED"));

        assertEquals("ARCHIVED", jdbcTemplate.queryForObject(
                "SELECT status FROM product_spec WHERE id = ?", String.class, Long.valueOf(orderedSpecId)));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT archived_at FROM product_spec WHERE id = ?", Object.class, Long.valueOf(orderedSpecId)));
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM voucher_pool WHERE id = ?", String.class, Long.valueOf(poolBId)));

        // B3. 顾客端彻底不可见且禁止下单
        mockMvc.perform(get("/api/catalog").param("categoryId", orderedCatId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/shop/products").param("categoryId", orderedCatId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/shop/specs/" + orderedSpecId + "/options"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30001));

        String buyer2 = "archive-blocked@example.com";
        var blockedReq = new OrderService.CreateRequest(
                orderedSpecId, autoMethodId, zpayId, 1, buyer2, true, Map.of(), seedCheckoutCode(buyer2));
        assertEquals(ErrorCode.PRODUCT_OFF_SALE, assertThrows(BusinessException.class,
                () -> orderService.create(blockedReq, "archive-blocked-" + UUID.randomUUID())).errorCode());

        // B4. 管理端默认列表隐藏归档商品与卡密池，includeArchived=true 可见；禁止编辑/上架/下架/导入卡密；仪表盘不误报低库存
        mockMvc.perform(get("/api/admin/specs").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/admin/specs").param("includeArchived", "true").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(orderedSpecId))
                .andExpect(jsonPath("$.data[0].status").value("ARCHIVED"))
                .andExpect(jsonPath("$.data[0].archivedAt", notNullValue()));
        mockMvc.perform(get("/api/admin/voucher-pools").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/admin/voucher-pools").param("includeArchived", "true").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/admin/dashboard/summary").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lowStockPoolCount").value(0))
                .andExpect(jsonPath("$.data.specStockLevels").isEmpty());

        mockMvc.perform(put("/api/admin/specs/" + orderedSpecId).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"尝试篡改归档商品\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(post("/api/admin/specs/" + orderedSpecId + "/publish").cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(post("/api/admin/specs/" + orderedSpecId + "/offline").cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(put("/api/admin/voucher-pools/" + poolBId).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"尝试改名归档池\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(post("/api/admin/voucher-pools/" + poolBId + "/codes/import").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"batchNo\":\"DEL-B2\",\"codesText\":\"SHOULD-FAIL-001\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40003));

        // B5. 历史订单查询、详情与买家显密完全不受影响
        mockMvc.perform(get("/api/admin/orders/" + orderRes.orderNo()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.specNameSnapshot").value("0.01 测试商品"))
                .andExpect(jsonPath("$.data.order.totalAmount").value("0.01"))
                .andExpect(jsonPath("$.data.deliveredVoucherMask", not(emptyOrNullString())));
        assertEquals("0.01 测试商品", orderService.detail(orderRes.orderNo()).specNameSnapshot());
        assertEquals("ORDERED-CARD-001", orderService.reveal(orderRes.orderNo()).voucherCode());

        // B6. 删除含归档商品的分类：安全降级停用下线（OFFLINED），绝不报 FK 500
        mockMvc.perform(delete("/api/admin/categories/" + orderedCatId).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderedCatId))
                .andExpect(jsonPath("$.data.action").value("OFFLINED"));
        assertEquals("OFFLINE", jdbcTemplate.queryForObject(
                "SELECT status FROM category WHERE id = ?", String.class, Long.valueOf(orderedCatId)));
        assertEquals("OFFLINE", jdbcTemplate.queryForObject(
                "SELECT status FROM product_brand WHERE category_id = ? LIMIT 1", String.class, Long.valueOf(orderedCatId)));
    }

    private Cookie loginOpsAdmin() throws Exception {
        adminAuthService.createAdminUser("ops-admin", "OpsPass2026!", null);
        MvcResult res = mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ops-admin\",\"password\":\"OpsPass2026!\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String token = extractCookieValue(res.getResponse().getHeader("Set-Cookie"), AdminAuthService.SESSION_COOKIE_NAME);
        assertNotNull(token);
        return new Cookie(AdminAuthService.SESSION_COOKIE_NAME, token);
    }

    private static String extractCookieValue(String setCookieHeader, String name) {
        if (setCookieHeader == null) {
            return null;
        }
        String prefix = name + "=";
        for (String part : setCookieHeader.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length());
            }
        }
        return null;
    }

    private static String readDataId(MvcResult result) throws Exception {
        JsonNode root = MAPPER.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return root.path("data").path("id").asText();
    }

    private String seedCheckoutCode(String email) {
        String hash = orderService.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, java.time.Duration.ofMinutes(10));
        return code;
    }
}
