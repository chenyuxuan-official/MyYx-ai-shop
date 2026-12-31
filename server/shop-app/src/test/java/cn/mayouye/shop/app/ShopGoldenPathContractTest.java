package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import jakarta.servlet.http.Cookie;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ShopGoldenPathContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderService orderService;

    @Autowired
    private AdminAuthService adminAuthService;

    @Autowired
    private VoucherInventoryService voucherInventoryService;

    @Autowired
    private ZPayConfig zPayConfig;

    @Autowired
    private PaymentGatewayRegistry paymentGatewayRegistry;

    @Autowired
    private RedisGuardService redisGuardService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private ProductBrandMapper productBrandMapper;

    @Autowired
    private ProductSpecMapper productSpecMapper;

    @Autowired
    private FulfillmentMethodMapper fulfillmentMethodMapper;

    @Autowired
    private SpecFulfillmentMethodMapper specFulfillmentMethodMapper;

    @Autowired
    private PaymentMethodMapper paymentMethodMapper;

    @Autowired
    private SpecPaymentMethodMapper specPaymentMethodMapper;

    @Autowired
    private VoucherPoolMapper voucherPoolMapper;

    private Long specId;
    private Long voucherMethodId;
    private Long zpayPaymentMethodId;

    @BeforeEach
    void resetAndSeedCatalogFixture() {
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
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");
        jdbcTemplate.update("UPDATE payment_method SET is_active = 1, config_ciphertext = '{}' WHERE provider_code = 'ZPAY'");
        paymentGatewayRegistry.refreshZPayFromDb();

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
        brand.setSubtitle("独享 Plus / Team 卡密秒发，支持邮箱自动备份");
        brand.setDescription("首期主打 ChatGPT 会员规格，后续平滑扩展 Gemini 与 Claude。");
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
        spec.setDescription("自动发卡密 + 合作兑换页图文指引");
        spec.setIntro("下单支付后自动发卡并邮件兜底");
        spec.setPrice(new BigDecimal("89.00"));
        spec.setCostPrice(new BigDecimal("60.00"));
        spec.setUpstreamCode("GPT-PLUS-1M");
        spec.setMustRead("请确认账号当前无活跃订阅");
        spec.setMustReadAck(1);
        spec.setRedeemUrl("https://redeem.example.com/");
        spec.setRedeemBtnText("前往合作兑换页立即使用");
        spec.setRedeemGuide("1. 复制卡密 2. 打开兑换页粘贴");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(10);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        this.specId = spec.getId();

        FulfillmentMethodEntity fm = new FulfillmentMethodEntity();
        fm.setName("卡密自动发货");
        fm.setType("VOUCHER");
        fm.setDescription("付款后即时发卡密并同步发至邮箱");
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
        sfm.setPriceDeltaOverride(null);
        sfm.setManualStockMode("UNLIMITED");
        sfm.setManualStockQty(0);
        sfm.setIsActive(1);
        sfm.setSortOrder(10);
        specFulfillmentMethodMapper.insert(sfm);

        PaymentMethodEntity zpayPm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY")
                .last("LIMIT 1"));
        assertNotNull(zpayPm, "Flyway V1 seed must include ZPAY payment_method");
        this.zpayPaymentMethodId = zpayPm.getId();

        SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
        spm.setSpecId(spec.getId());
        spm.setPaymentMethodId(zpayPm.getId());
        spm.setIsActive(1);
        spm.setSortOrder(10);
        specPaymentMethodMapper.insert(spm);

        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(spec.getId());
        pool.setName("GPT Plus 合同测试库存池");
        pool.setLowStockThreshold(1);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);

        voucherInventoryService.importVoucherCode(pool.getId(), "BATCH-CONTRACT", "CONTRACT-CODE-001", null);
        voucherInventoryService.importVoucherCode(pool.getId(), "BATCH-CONTRACT", "CONTRACT-CODE-002", null);
        voucherInventoryService.importVoucherCode(pool.getId(), "BATCH-CONTRACT", "CONTRACT-CODE-003", null);
    }

    @Test
    void siteConfigAndCatalogConformToApiV03Contract() throws Exception {
        mockMvc.perform(get("/api/shop/site-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("操作成功"))
                .andExpect(jsonPath("$.traceId", not(emptyOrNullString())))
                .andExpect(jsonPath("$.timestamp", matchesRegex("^\\d{4}-\\d{2}-\\d{2}T.*Z$")))
                .andExpect(jsonPath("$.data.siteName").value("麻油夜宵AI小铺"))
                .andExpect(jsonPath("$.data.upcomingBrands", contains("Gemini", "Claude")));

        mockMvc.perform(get("/api/shop/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].id").isString())
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"));

        mockMvc.perform(get("/api/shop/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].id").isString())
                .andExpect(jsonPath("$.data[0].minPrice").value("89.00"))
                .andExpect(jsonPath("$.data[0].specs[0].stockStatus").value("IN_STOCK"));

        mockMvc.perform(get("/api/admin/health"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20003));

        adminAuthService.createAdminUser("contract-admin", "ContractPass2026!", null);
        AdminAuthService.LoginOutcome adminLogin = adminAuthService.login(
                "contract-admin", "ContractPass2026!", "127.0.0.1", "ContractTest");

        mockMvc.perform(get("/api/admin/health")
                        .cookie(new Cookie(AdminAuthService.SESSION_COOKIE_NAME, adminLogin.rawSessionToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.database").value("UP"))
                .andExpect(jsonPath("$.data.outboxBacklog").value(0));
    }

    @Test
    void zpayCallbackVerifiesSignatureAndReturnRedirectsByOrderNo() throws Exception {
        OrderService.CreateResponse created = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "buyer@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("buyer@example.com")),
                "idem-contract-" + UUID.randomUUID());

        String paymentNo = created.payment().paymentNo();
        String orderNo = created.orderNo();

        // 1. 篡改/非法签名必须被拒
        mockMvc.perform(get("/api/callbacks/zpay")
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", paymentNo)
                        .param("trade_no", "ZP0001")
                        .param("money", "89.00")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("sign_type", "MD5")
                        .param("sign", "00000000000000000000000000000000"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("fail"));

        // 2. 合法签名返回纯文本 success
        Map<String, String> validParams = new LinkedHashMap<>();
        validParams.put("pid", zPayConfig.pid());
        validParams.put("out_trade_no", paymentNo);
        validParams.put("trade_no", "ZP0001");
        validParams.put("money", "89.00");
        validParams.put("trade_status", "TRADE_SUCCESS");
        validParams.put("type", "alipay");
        String sign = ZPayGatewayAdapter.sign(validParams, zPayConfig.key());

        mockMvc.perform(get("/api/callbacks/zpay")
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", paymentNo)
                        .param("trade_no", "ZP0001")
                        .param("money", "89.00")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("type", "alipay")
                        .param("sign_type", "MD5")
                        .param("sign", sign))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("success"));

        // 3. GET /return 按 out_trade_no 反查 orderNo 并 303 重定向
        mockMvc.perform(get("/api/callbacks/zpay/return").param("out_trade_no", paymentNo))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return?orderNo=" + orderNo));

        // 3.1 POST /return 同样返回 303，且重复合法异步回调幂等返回纯文本 success
        mockMvc.perform(post("/api/callbacks/zpay/return").param("out_trade_no", paymentNo))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return?orderNo=" + orderNo));

        mockMvc.perform(post("/api/callbacks/zpay")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", paymentNo)
                        .param("trade_no", "ZP0001")
                        .param("money", "89.00")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("type", "alipay")
                        .param("sign_type", "MD5")
                        .param("sign", sign))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("success"));

        // 4. 未知单号与开放重定向/恶意参数统一安全回退 /pay/return，严禁外跳
        mockMvc.perform(get("/api/callbacks/zpay/return").param("out_trade_no", "999999999999999999999999"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return"));

        for (String evil : new String[] {
            "https://evil.example/phish",
            "//evil.example/phish",
            "../admin",
            "123\r\nLocation: https://evil.example"
        }) {
            mockMvc.perform(get("/api/callbacks/zpay/return")
                            .param("out_trade_no", evil)
                            .param("redirect", "https://evil.example")
                            .param("next", "//evil.example"))
                    .andExpect(status().isSeeOther())
                    .andExpect(header().string("Location", "/pay/return"));
        }

        // 5. 回跳绝不信任 trade_status=TRADE_SUCCESS 判付（新建未支付订单验证）
        OrderService.CreateResponse unpaid = orderService.create(
                new OrderService.CreateRequest(
                        String.valueOf(specId),
                        String.valueOf(voucherMethodId),
                        String.valueOf(zpayPaymentMethodId),
                        1,
                        "return-untrusted@example.com",
                        true,
                        Map.of(),
                        seedCheckoutCode("return-untrusted@example.com")),
                "idem-return-untrusted-" + UUID.randomUUID());
        mockMvc.perform(get("/api/callbacks/zpay/return")
                        .param("out_trade_no", unpaid.payment().paymentNo())
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("money", "89.00")
                        .param("redirect", "https://evil.example"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return?orderNo=" + unpaid.orderNo()));
        assertEquals("PENDING_PAYMENT", orderService.detail(unpaid.orderNo()).orderStatus());
        assertEquals("UNPAID", orderService.detail(unpaid.orderNo()).paymentStatus());

        // 6. 默认 MAPI 模式下不暴露 SUBMIT_POST 中转页；切换 DB 配置为 SUBMIT_POST 热刷新后放行 PENDING 的 ZPAY 订单并强制 no-store 与 HTML 转义
        jdbcTemplate.update(
                "UPDATE payment_record SET provider_code = 'ZPAY' WHERE payment_no = ?",
                unpaid.payment().paymentNo());
        assertEquals("MAPI", paymentGatewayRegistry.zpay().config().checkoutMode());
        mockMvc.perform(get("/api/shop/payments/{paymentNo}/checkout", unpaid.payment().paymentNo()))
                .andExpect(status().isNotFound());

        String submitCfgJson = """
                {"gatewayBaseUrl":"https://zpayz.cn","pid":"%s","key":"%s","checkoutMode":"SUBMIT_POST","originalRefundEnabled":false}
                """.formatted(zPayConfig.pid(), zPayConfig.key());
        jdbcTemplate.update(
                "UPDATE payment_method SET config_ciphertext = ? WHERE provider_code = 'ZPAY'",
                submitCfgJson);
        paymentGatewayRegistry.refreshZPayFromDb();
        try {
            mockMvc.perform(get("/api/shop/payments/{paymentNo}/checkout", unpaid.payment().paymentNo()))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", containsString("no-store")))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andExpect(content().string(containsString("action=\"https://zpayz.cn/submit.php\"")))
                    .andExpect(content().string(containsString("name=\"out_trade_no\" value=\"" + unpaid.payment().paymentNo() + "\"")))
                    .andExpect(content().string(containsString("name=\"sign_type\" value=\"MD5\"")));

            mockMvc.perform(get("/api/shop/payments/{paymentNo}/checkout", "999999999999999999999999"))
                    .andExpect(status().isNotFound());
        } finally {
            jdbcTemplate.update("UPDATE payment_method SET config_ciphertext = '{}' WHERE provider_code = 'ZPAY'");
            paymentGatewayRegistry.refreshZPayFromDb();
        }

        // 7. 合法签名但金额不符回调：拒绝放行返回 fail 并打标待处理中心 AMOUNT_MISMATCH
        Map<String, String> wrongAmountParams = new LinkedHashMap<>();
        wrongAmountParams.put("pid", zPayConfig.pid());
        wrongAmountParams.put("out_trade_no", unpaid.payment().paymentNo());
        wrongAmountParams.put("trade_no", "ZP_MISMATCH_001");
        wrongAmountParams.put("money", "0.01");
        wrongAmountParams.put("trade_status", "TRADE_SUCCESS");
        wrongAmountParams.put("type", "alipay");
        String wrongAmountSign = ZPayGatewayAdapter.sign(wrongAmountParams, zPayConfig.key());
        mockMvc.perform(get("/api/callbacks/zpay")
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", unpaid.payment().paymentNo())
                        .param("trade_no", "ZP_MISMATCH_001")
                        .param("money", "0.01")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("type", "alipay")
                        .param("sign_type", "MD5")
                        .param("sign", wrongAmountSign))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("fail"));
        assertEquals(
                "AMOUNT_MISMATCH",
                jdbcTemplate.queryForObject(
                        "SELECT attention_reason FROM shop_order WHERE order_no = ?",
                        String.class,
                        unpaid.orderNo()));
    }

    @Test
    void exportsRealSpringDocOpenApiContract() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi", startsWith("3.")))
                .andExpect(jsonPath("$.paths['/api/shop/site-config'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/categories'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/products'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/products/{brandId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/specs/{specId}/options'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/files/{fileKey}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders'].post").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/email-code/send'].post").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/{orderNo}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/{orderNo}/payment-status'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/{orderNo}/delivery/reveal'].post").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/recent'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/recovery/send-code'].post").exists())
                .andExpect(jsonPath("$.paths['/api/shop/orders/recovery/verify'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/health'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/auth/login'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/auth/totp/verify'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/specs/{id}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/specs/{id}'].delete").exists())
                .andExpect(jsonPath("$.paths['/api/admin/categories/{id}'].delete").exists())
                .andExpect(jsonPath("$.paths['/api/admin/voucher-pools/{id}/codes/import'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/orders/todos'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/orders/{orderNo}/refund'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/refunds/{id}/confirm'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/payment-methods'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/dashboard/summary'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/site-config'].put").exists())
                .andExpect(jsonPath("$.paths['/api/callbacks/zpay'].get").exists())
                .andExpect(jsonPath("$.paths['/api/callbacks/zpay/return'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/payments/{paymentNo}/checkout'].get").exists())
                .andExpect(jsonPath("$.components.schemas.CreateBody.required", hasItem("emailVerifyCode")))
                .andExpect(jsonPath("$.components.schemas.CheckoutEmailCodeBody.required", hasItem("email")))
                .andReturn();

        String rawJson = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        ObjectMapper prettyMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        JsonNode tree = prettyMapper.readTree(rawJson);
        String formatted = prettyMapper.writeValueAsString(tree) + "\n";

        Path target = Path.of("..", "..", "packages", "api-types", "openapi.json").normalize();
        if (Boolean.parseBoolean(System.getProperty("shop.openapi.export", "false"))) {
            Files.createDirectories(target.getParent());
            Files.writeString(target, formatted, StandardCharsets.UTF_8);
        }
        assertTrue(tree.path("components").path("schemas").size() > 0, "OpenAPI schemas must be generated");
    }

    private String seedCheckoutCode(String email) {
        String hash = orderService.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, java.time.Duration.ofMinutes(10));
        return code;
    }
}
