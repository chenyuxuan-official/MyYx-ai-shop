package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.file.PublicFileService;
import cn.mayouye.shop.core.order.OrderExpirationService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.app.config.DemoSeed;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import org.springframework.transaction.annotation.Transactional;
import static org.awaitility.Awaitility.await;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FileAssetEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FileAssetMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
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
 * M1-B API v0.3 顾客端核心契约与端到端模拟支付闭环集成测试：
 * 1. GET /api/shop/products/{brandId} 与 GET /api/shop/specs/{specId}/options（GAP-04）；
 * 2. GET /api/shop/files/{fileKey}（GAP-02：放行 PUBLIC，严禁泄露 PRIVATE）；
 * 3. 游客极简直付完整闭环（下单签发 HttpOnly Cookie -> 裸访拦截 401 -> GAP-01 详情 -> 模拟支付回调 + 303 回跳 -> 查单 -> no-store 解锁明文卡密 -> 本机最近订单）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class M1BApiContractIntegrationTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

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
    @Autowired private FileAssetMapper fileAssetMapper;
    @Autowired private VoucherInventoryService voucherInventoryService;
    @Autowired private PublicFileService publicFileService;

    @Autowired private PaymentConfirmService confirm;
    @Autowired private OrderExpirationService expiration;
    @Autowired private OrderService orders;
    @Autowired private PaymentGatewayRegistry gateways;
    @Autowired private LogMockMailSender mail;
    @Autowired private OutboxDispatcher outboxDispatcher;
    @Autowired private RedisGuardService redisGuardService;

    private Long brandId;
    private Long offSaleBrandId;
    private Long specId;
    private Long voucherMethodId;
    private Long mockPaymentMethodId;
    private Long poolId;

    @BeforeEach
    void resetAndSeed() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Prior outbox async tasks must drain before test reset");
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
            "category",
            "file_asset"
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
        brand.setSubtitle("M1-B 契约品牌");
        brand.setDescription("自动化发卡 + 外部合作兑换页");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setSortOrder(10);
        brand.setStatus("ON_SALE");
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);
        this.brandId = brand.getId();

        ProductBrandEntity offBrand = new ProductBrandEntity();
        offBrand.setCategoryId(category.getId());
        offBrand.setName("已下架测试品牌");
        offBrand.setSubtitle("");
        offBrand.setDescription("");
        offBrand.setLogoUrl("");
        offBrand.setCoverUrl("");
        offBrand.setIsFeatured(0);
        offBrand.setSortOrder(20);
        offBrand.setStatus("OFF_SALE");
        offBrand.setCreatedAt(now);
        offBrand.setUpdatedAt(now);
        productBrandMapper.insert(offBrand);
        this.offSaleBrandId = offBrand.getId();

        ProductSpecEntity spec = new ProductSpecEntity();
        spec.setBrandId(brand.getId());
        spec.setName("ChatGPT Plus 独享月卡");
        spec.setDescription("自动发卡 + 图文兑换指引");
        spec.setIntro("详情");
        spec.setPrice(new BigDecimal("89.00"));
        spec.setCostPrice(new BigDecimal("55.55"));
        spec.setUpstreamCode("UPSTREAM-SECRET-001");
        spec.setMustRead("购买前请确认账号当前无活跃订阅");
        spec.setMustReadAck(1);
        spec.setRedeemUrl("https://redeem.partner.example/gpt");
        spec.setRedeemBtnText("前往合作兑换页立即使用");
        spec.setRedeemGuide("1. 复制卡密\n2. 打开合作兑换页粘贴");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(10);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        this.specId = spec.getId();

        FulfillmentMethodEntity fmVoucher = new FulfillmentMethodEntity();
        fmVoucher.setName("卡密自动发货");
        fmVoucher.setType("VOUCHER");
        fmVoucher.setDescription("付款后即时发卡密并同步发至邮箱");
        fmVoucher.setPriceDelta(BigDecimal.ZERO);
        fmVoucher.setRequiredFieldsJson("[]");
        fmVoucher.setIsActive(1);
        fmVoucher.setSortOrder(10);
        fmVoucher.setCreatedAt(now);
        fmVoucher.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(fmVoucher);
        this.voucherMethodId = fmVoucher.getId();

        SpecFulfillmentMethodEntity sfmVoucher = new SpecFulfillmentMethodEntity();
        sfmVoucher.setSpecId(spec.getId());
        sfmVoucher.setMethodId(fmVoucher.getId());
        sfmVoucher.setPriceDeltaOverride(new BigDecimal("5.00")); // 89.00 + 5.00 = 94.00
        sfmVoucher.setManualStockMode("UNLIMITED");
        sfmVoucher.setManualStockQty(0);
        sfmVoucher.setIsActive(1);
        sfmVoucher.setSortOrder(10);
        specFulfillmentMethodMapper.insert(sfmVoucher);

        PaymentMethodEntity zpayPm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY")
                .last("LIMIT 1"));
        PaymentMethodEntity manualQrPm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getChannelType, "MANUAL_QR")
                .last("LIMIT 1"));
        assertNotNull(zpayPm);
        assertNotNull(manualQrPm);
        assertEquals(0, manualQrPm.getIsActive(), "V1 seed must keep MANUAL_QR inactive by default");

        PaymentMethodEntity mockPm = new PaymentMethodEntity();
        mockPm.setName("模拟聚合支付宝");
        mockPm.setChannelType("AGGREGATE_PAY");
        mockPm.setProviderCode("MOCK");
        mockPm.setSubChannel("ALIPAY");
        mockPm.setDescription("开发测试模拟聚合通道");
        mockPm.setConfigCiphertext("{}");
        mockPm.setKeyVersion(1);
        mockPm.setIsActive(1);
        mockPm.setSortOrder(5);
        mockPm.setCreatedAt(now);
        mockPm.setUpdatedAt(now);
        paymentMethodMapper.insert(mockPm);
        this.mockPaymentMethodId = mockPm.getId();

        for (PaymentMethodEntity pm : new PaymentMethodEntity[] {mockPm, zpayPm, manualQrPm}) {
            SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
            spm.setSpecId(spec.getId());
            spm.setPaymentMethodId(pm.getId());
            spm.setIsActive(1);
            spm.setSortOrder(pm.getSortOrder());
            specPaymentMethodMapper.insert(spm);
        }

        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(spec.getId());
        pool.setName("M1-B 卡密库存池");
        pool.setLowStockThreshold(1);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        this.poolId = pool.getId();

        voucherInventoryService.importVoucherCode(poolId, "BATCH-M1B", "M1B-E2E-VOUCHER-001", null);
        voucherInventoryService.importVoucherCode(poolId, "BATCH-M1B", "M1B-E2E-VOUCHER-002", null);
    }

    @AfterEach
    void awaitOutboxAsyncDrain() {
        assertTrue(
                outboxDispatcher.awaitAsyncIdle(10, TimeUnit.SECONDS),
                "Outbox async tasks must finish before leaving test");
    }

    @Test
    void brandDetailAndSpecOptionsConformToGap04AndHideInactiveChannelsAndSecrets() throws Exception {
        // 1. 上架品牌详情正常返回
        mockMvc.perform(get("/api/shop/products/{brandId}", brandId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(String.valueOf(brandId)))
                .andExpect(jsonPath("$.data.name").value("ChatGPT · OpenAI"))
                .andExpect(jsonPath("$.data.minPrice").value("89.00"))
                .andExpect(jsonPath("$.data.specs[0].stockStatus").value("IN_STOCK"));

        // 2. 下架品牌返回 400 + 30001
        mockMvc.perform(get("/api/shop/products/{brandId}", offSaleBrandId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30001));

        // 3. 规格选项 GAP-04：服务端计价、不泄露底数/成本价/上游编码、隐藏 is_active=0 的人工收款码
        MvcResult optionsRes = mockMvc.perform(get("/api/shop/specs/{specId}/options", specId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.specId").value(String.valueOf(specId)))
                .andExpect(jsonPath("$.data.basePrice").value("89.00"))
                .andExpect(jsonPath("$.data.mustReadAck").value(true))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].priceDelta").value("5.00"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].effectivePrice").value("94.00"))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].available").value(true))
                .andExpect(jsonPath("$.data.fulfillmentMethods[0].stockStatus").value("IN_STOCK"))
                .andExpect(jsonPath("$.data.paymentMethods[*].channelType", everyItem(is("AGGREGATE_PAY"))))
                .andExpect(jsonPath("$.data.paymentMethods[*].channelType", not(hasItem("MANUAL_QR"))))
                .andReturn();

        String rawBody = optionsRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(rawBody.contains("55.55"), "Must never leak costPrice");
        assertFalse(rawBody.contains("UPSTREAM-SECRET-001"), "Must never leak upstreamCode");
    }

    @Test
    void publicFileEndpointServesPublicAssetsAndBlocksPrivateAssets() throws Exception {
        Path root = publicFileService.localStorageRoot();
        Files.createDirectories(root);
        String pubRel = "test-pub-" + UUID.randomUUID() + ".png";
        String privRel = "test-priv-" + UUID.randomUUID() + ".png";
        Path pubFile = root.resolve(pubRel);
        Path privFile = root.resolve(privRel);
        byte[] pubBytes = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        byte[] privBytes = "PRIVATE-PROOF".getBytes(StandardCharsets.UTF_8);
        Files.write(pubFile, pubBytes);
        Files.write(privFile, privBytes);

        try {
            Instant now = Instant.now();
            FileAssetEntity pubAsset = new FileAssetEntity();
            pubAsset.setFileKey("pub_logo_demo");
            pubAsset.setBizType("PRODUCT_IMAGE");
            pubAsset.setVisibility("PUBLIC");
            pubAsset.setStorageProvider("LOCAL");
            pubAsset.setStoragePath(pubRel);
            pubAsset.setContentType("image/png");
            pubAsset.setSizeBytes((long) pubBytes.length);
            pubAsset.setSha256("a".repeat(64));
            pubAsset.setUploaderType("ADMIN");
            pubAsset.setCreatedAt(now);
            fileAssetMapper.insert(pubAsset);

            FileAssetEntity privAsset = new FileAssetEntity();
            privAsset.setFileKey("priv_proof_demo");
            privAsset.setBizType("PAYMENT_PROOF");
            privAsset.setVisibility("PRIVATE");
            privAsset.setStorageProvider("LOCAL");
            privAsset.setStoragePath(privRel);
            privAsset.setContentType("image/png");
            privAsset.setSizeBytes((long) privBytes.length);
            privAsset.setSha256("b".repeat(64));
            privAsset.setUploaderType("CUSTOMER");
            privAsset.setCreatedAt(now);
            fileAssetMapper.insert(privAsset);

            mockMvc.perform(get("/api/shop/files/pub_logo_demo"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(pubBytes));

            // PRIVATE 私密付款凭证严禁通过公开接口泄露
            mockMvc.perform(get("/api/shop/files/priv_proof_demo"))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/shop/files/nonexistent_key"))
                    .andExpect(status().isNotFound());
        } finally {
            Files.deleteIfExists(pubFile);
            Files.deleteIfExists(privFile);
        }
    }

    @Test
    void guestDirectPayEndToEndClosedLoopWithHttpOnlyCookieAndMockPayment() throws Exception {
        String e2eEmail = "e2e-buyer@example.com";
        redisGuardService.clearCheckoutAllForTest(orders.checkoutEmailHash(e2eEmail), orders.checkoutIpHash("127.0.0.1"));
        mockMvc.perform(post("/api/shop/orders/email-code/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + e2eEmail + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.cooldownSeconds").value(60))
                .andExpect(jsonPath("$.data.expiresInSeconds").value(600));
        String e2eVerifyCode = redisGuardService.getCheckoutCode(orders.checkoutEmailHash(e2eEmail));
        assertNotNull(e2eVerifyCode);

        String createJson = """
                {
                  "specId": "%d",
                  "fulfillmentMethodId": "%d",
                  "paymentMethodId": "%d",
                  "quantity": 1,
                  "email": "e2e-buyer@example.com",
                  "emailVerifyCode": "%s",
                  "mustReadAck": true,
                  "customerFields": {}
                }
                """.formatted(specId, voucherMethodId, mockPaymentMethodId, e2eVerifyCode);

        // 1. 极简下单 -> 201 + HttpOnly SameSite=Lax Cookie + orderAccessToken
        MvcResult createRes = mockMvc.perform(post("/api/shop/orders")
                        .header("Idempotency-Key", "idem-m1b-e2e-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createJson))
                .andExpect(status().isCreated())
                .andExpect(header().string("Set-Cookie", allOf(
                        containsString("shop_order_ctx="),
                        containsString("HttpOnly"),
                        containsString("SameSite=Lax"),
                        containsString("Path=/api/shop"))))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.totalAmount").value("94.00"))
                .andExpect(jsonPath("$.data.orderStatus").value("PENDING_PAYMENT"))
                .andReturn();

        JsonNode createdData = OBJECT_MAPPER.readTree(createRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data");
        String orderNo = createdData.path("orderNo").asText();
        String paymentNo = createdData.path("payment").path("paymentNo").asText();
        assertEquals("/orders/" + orderNo + "?mockPay=1", createdData.path("payment").path("payUrl").asText());
        String accessToken = createdData.path("orderAccessToken").asText();
        String setCookieHeader = createRes.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookieHeader);
        String cookieVal = setCookieHeader.split(";", 2)[0].substring("shop_order_ctx=".length());
        Cookie orderCookie = new Cookie("shop_order_ctx", cookieVal);

        // 2. 严禁裸凭 orderNo 查单 -> 401 + 40005
        mockMvc.perform(get("/api/shop/orders/{orderNo}", orderNo))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40005));

        // 3. 携带 HttpOnly Cookie 查 GAP-01 订单完整详情
        mockMvc.perform(get("/api/shop/orders/{orderNo}", orderNo).cookie(orderCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderNo").value(orderNo))
                .andExpect(jsonPath("$.data.emailMasked").value("e2***@example.com"))
                .andExpect(jsonPath("$.data.payment.paymentNo").value(paymentNo))
                .andExpect(jsonPath("$.data.payment.channelType").value("AGGREGATE_PAY"))
                .andExpect(jsonPath("$.data.deliveryGuide.redeemUrl").value("https://redeem.partner.example/gpt"))
                .andExpect(jsonPath("$.data.canRevealDelivery").value(false));

        // 4. 触发非生产模拟聚合支付成功回调（走统一 PaymentConfirmService）
        mockMvc.perform(post("/api/callbacks/mock/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentNo\":\"" + paymentNo + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").value(orderNo))
                .andExpect(jsonPath("$.data.outcome").value("DELIVERED"));

        mockMvc.perform(post("/api/callbacks/mock/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(OBJECT_MAPPER.writeValueAsBytes(java.util.Map.of("paymentNo", paymentNo))))
                .andExpect(jsonPath("$.data.outcome").value("DUPLICATE"));
        await().untilAsserted(() -> assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_task WHERE status='SUCCEEDED'", Integer.class)));
        assertFalse(jdbcTemplate.queryForObject("SELECT payload_json FROM outbox_task", String.class)
                .contains("M1B-E2E-VOUCHER"));
        Long id = jdbcTemplate.queryForObject("SELECT id FROM shop_order WHERE order_no=?", Long.class, orderNo);
        assertEquals(1, mail.recentRedactedRecords().stream()
                .filter(record -> id.equals(record.orderId()) && "e2***@example.com".equals(record.maskedRecipient()))
                .count());

        // 5. 模拟同步回跳中转 -> 303 See Other 到 /pay/return?orderNo=...
        mockMvc.perform(get("/api/callbacks/mock/return").param("out_trade_no", paymentNo))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return?orderNo=" + orderNo));

        // 6. 查单接口确认已交付（兼容 X-Order-Token 双通道鉴权）
        mockMvc.perform(get("/api/shop/orders/{orderNo}/payment-status", orderNo)
                        .header("X-Order-Token", accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.data.fulfillmentStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.data.canRevealDelivery").value(true));

        // 7. 解锁明文卡密：强制 Cache-Control: no-store，并返回自定义外部兑换指引
        mockMvc.perform(post("/api/shop/orders/{orderNo}/delivery/reveal", orderNo).cookie(orderCookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.orderNo").value(orderNo))
                .andExpect(jsonPath("$.data.voucherCode").value("M1B-E2E-VOUCHER-001"))
                .andExpect(jsonPath("$.data.deliveryGuide.redeemUrl").value("https://redeem.partner.example/gpt"));

        // 8. 验证 voucherViewedAt 已原子落库且本机最近订单返回该订单摘要（GAP-05）
        mockMvc.perform(get("/api/shop/orders/recent").cookie(orderCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].orderNo").value(orderNo))
                .andExpect(jsonPath("$.data[0].voucherViewedAt", notNullValue()))
                .andExpect(jsonPath("$.data[0].canRevealDelivery").value(true));
    }

    @Test
    void cookieKeepsOnlyFiveNewestOrdersAndRejectsTampering() throws Exception {
        Cookie cookie = null;
        var numbers = new ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            var request = post("/api/shop/orders").header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(OBJECT_MAPPER.writeValueAsBytes(requestBody()));
            if (cookie != null) request.cookie(cookie);
            var response = mockMvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse();
            numbers.add(OBJECT_MAPPER.readTree(response.getContentAsByteArray()).at("/data/orderNo").asText());
            cookie = new Cookie("shop_order_ctx", response.getHeader("Set-Cookie").split(";", 2)[0].split("=", 2)[1]);
        }
        mockMvc.perform(get("/api/shop/orders/recent").cookie(cookie))
                .andExpect(jsonPath("$.data[*].orderNo", contains(numbers.subList(1, 6).reversed().toArray(String[]::new))));
        mockMvc.perform(get("/api/shop/orders/" + numbers.getFirst()).cookie(cookie))
                .andExpect(status().isUnauthorized());
        cookie.setValue("x" + cookie.getValue());
        mockMvc.perform(get("/api/shop/orders/" + numbers.getLast()).cookie(cookie))
                .andExpect(status().isUnauthorized());
    }

    private OrderService.CreateRequest requestBody() {
        String email = "cookie@example.com";
        String hash = orders.checkoutEmailHash(email);
        redisGuardService.clearCheckoutAllForTest(hash, null);
        String code = String.format("%06d", Math.abs(UUID.randomUUID().hashCode()) % 1_000_000);
        redisGuardService.storeCheckoutCode(hash, code, java.time.Duration.ofMinutes(10));
        return new OrderService.CreateRequest(specId.toString(), voucherMethodId.toString(),
                mockPaymentMethodId.toString(), 1, email, true, java.util.Map.of(), code);
    }

    private OrderService.CreateResponse create() {
        return orders.create(requestBody(), UUID.randomUUID().toString());
    }

    @Test
    void expiresOnlyDueUnpaidWithoutProofAndDoesNotReissueOrDeliverLate() throws Exception {
        var due = create();
        var proof = create();
        var future = create();
        jdbcTemplate.update("UPDATE shop_order SET expired_at=NOW(3) WHERE order_no IN (?,?)", due.orderNo(), proof.orderNo());
        jdbcTemplate.update("UPDATE shop_order SET proof_submitted_at=NOW(3) WHERE order_no=?", proof.orderNo());
        expiration.expireDueOrders();
        expiration.expireDueOrders();
        assertEquals("CANCELLED", orders.detail(due.orderNo()).orderStatus());
        assertEquals("PENDING_PAYMENT", orders.detail(proof.orderNo()).orderStatus());
        assertEquals("PENDING_PAYMENT", orders.detail(future.orderNo()).orderStatus());
        assertEquals("FAILED", jdbcTemplate.queryForObject("SELECT status FROM payment_record WHERE payment_no=?",
                String.class, due.payment().paymentNo()));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_status_log WHERE source='SCHEDULER' "
                + "AND to_order_status='CANCELLED'", Integer.class));
        mockMvc.perform(post("/api/callbacks/mock/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(OBJECT_MAPPER.writeValueAsBytes(java.util.Map.of("paymentNo", due.payment().paymentNo()))))
                .andExpect(jsonPath("$.data.outcome").value("PAID_AFTER_CANCEL"));
        assertEquals("EXCEPTION", orders.detail(due.orderNo()).orderStatus());
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM voucher_code WHERE status='AVAILABLE'", Integer.class));
    }

    @Test
    void expirationRacingConfirmationNeverCancelsDeliveredOrderOrSendsTwice() throws Exception {
        var order = create();
        jdbcTemplate.update("UPDATE shop_order SET expired_at=NOW(3) WHERE order_no=?", order.orderNo());
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var close = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                expiration.expireDueOrders();
                return null;
            });
            var pay = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return confirm.confirm(order.payment().paymentNo(), new BigDecimal("94.00"), "TRADE-RACE", "CALLBACK");
            });
            close.get(20, TimeUnit.SECONDS);
            var outcome = pay.get(20, TimeUnit.SECONDS).outcome();
            var detail = orders.detail(order.orderNo());
            assertEquals("PAID", detail.paymentStatus());
            boolean delivered = outcome == PaymentConfirmService.ConfirmOutcome.DELIVERED;
            if (!delivered) assertEquals(PaymentConfirmService.ConfirmOutcome.PAID_AFTER_CANCEL, outcome);
            assertEquals(delivered ? "COMPLETED" : "EXCEPTION", detail.orderStatus());
            assertEquals(delivered ? 1 : 0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM voucher_code WHERE order_id IS NOT NULL", Integer.class));
            assertEquals(delivered ? 0 : 1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM order_status_log WHERE source='SCHEDULER'", Integer.class));
            await().untilAsserted(() -> assertEquals(delivered ? 1 : 0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM outbox_task WHERE status='SUCCEEDED'", Integer.class)));
        }
    }

    @Test
    void expirationReconcilesPaidGatewayBeforeClosing() {
        var paid = create();
        jdbcTemplate.update("UPDATE shop_order SET expired_at=NOW(3) WHERE order_no=?", paid.orderNo());
        gateways.mock().markPaid(paid.payment().paymentNo(), "TRADE-" + paid.orderNo(), new BigDecimal("94.00"));
        expiration.expireDueOrders();
        assertEquals("COMPLETED", orders.detail(paid.orderNo()).orderStatus());
        await().untilAsserted(() -> assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_task WHERE status='SUCCEEDED'", Integer.class)));
    }

    @Test
    @Transactional
    void demoSeedIsRepeatableWithTwoSpecsAndTwentyEncryptedCodes() {
        var seed = new DemoSeed(jdbcTemplate, voucherInventoryService);
        seed.run(null);
        seed.run(null);
        assertEquals(20, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM voucher_code WHERE batch_no='M1-DEMO' "
                + "AND HEX(code_ciphertext) NOT LIKE CONCAT(HEX('DEMO-'),'%')", Integer.class));
        assertEquals(java.util.List.of(2, 2), jdbcTemplate.queryForList("""
                SELECT COUNT(*) FROM spec_fulfillment_method f JOIN product_spec s ON s.id=f.spec_id
                JOIN product_brand b ON b.id=s.brand_id WHERE b.name='ChatGPT' GROUP BY s.id ORDER BY s.id
                """, Integer.class));
    }
}
