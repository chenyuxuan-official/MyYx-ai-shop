package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.infra.mail.MailSender;
import cn.mayouye.shop.paymentgateway.PaymentCreateResult;
import cn.mayouye.shop.paymentgateway.PaymentGatewayAdapter;
import cn.mayouye.shop.paymentgateway.PaymentGatewayException;
import cn.mayouye.shop.paymentgateway.PaymentQuery;
import cn.mayouye.shop.paymentgateway.PaymentRequest;
import cn.mayouye.shop.paymentgateway.RefundResult;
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
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CheckoutEmailCodeIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private RedisGuardService redis;
    @Autowired private MailSender originalMailSender;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private CategoryMapper categoryMapper;
    @Autowired private ProductBrandMapper productBrandMapper;
    @Autowired private ProductSpecMapper productSpecMapper;
    @Autowired private FulfillmentMethodMapper fulfillmentMethodMapper;
    @Autowired private SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    @Autowired private PaymentMethodMapper paymentMethodMapper;
    @Autowired private SpecPaymentMethodMapper specPaymentMethodMapper;
    @Autowired private VoucherPoolMapper voucherPoolMapper;
    @Autowired private VoucherInventoryService voucherInventoryService;
    @Autowired private PaymentGatewayRegistry paymentGatewayRegistry;

    private final String email = "checkout-code-test@example.com";
    private final String otherEmail = "other-checkout@example.com";
    private final String ip = "198.51.100.24";
    private final String otherIp = "198.51.100.25";
    private final List<String> emailsToClean = new ArrayList<>();
    private final List<String> ipsToClean = new ArrayList<>();

    private Long specId;
    private Long voucherMethodId;
    private Long mockPaymentMethodId;

    @Test
    void publicHealthIsUnauthenticatedAndReportsDatabaseUp() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}"));
    }

    @BeforeEach
    void setUp() {
        cleanAll();
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : new String[] {
            "order_status_log",
            "manual_work_order",
            "payment_callback_log",
            "payment_proof",
            "refund_record",
            "payment_record",
            "notification_record",
            "outbox_task",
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
            jdbcTemplate.execute("TRUNCATE TABLE " + table);
        }
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");

        Instant now = Instant.now();
        CategoryEntity cat = new CategoryEntity();
        cat.setName("AI");
        cat.setIconUrl("");
        cat.setStatus("ACTIVE");
        cat.setSortOrder(1);
        cat.setCreatedAt(now);
        cat.setUpdatedAt(now);
        categoryMapper.insert(cat);

        ProductBrandEntity brand = new ProductBrandEntity();
        brand.setCategoryId(cat.getId());
        brand.setName("ChatGPT");
        brand.setSubtitle("");
        brand.setDescription("");
        brand.setLogoUrl("");
        brand.setCoverUrl("");
        brand.setIsFeatured(1);
        brand.setStatus("ON_SALE");
        brand.setSortOrder(1);
        brand.setCreatedAt(now);
        brand.setUpdatedAt(now);
        productBrandMapper.insert(brand);

        ProductSpecEntity spec = new ProductSpecEntity();
        spec.setBrandId(brand.getId());
        spec.setName("Plus 月卡");
        spec.setDescription("");
        spec.setIntro("");
        spec.setPrice(new BigDecimal("89.00"));
        spec.setMustReadAck(1);
        spec.setMustRead("请确认账号无订阅");
        spec.setRedeemUrl("");
        spec.setRedeemBtnText("");
        spec.setRedeemGuide("");
        spec.setStatus("ON_SALE");
        spec.setSortOrder(1);
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.insert(spec);
        this.specId = spec.getId();

        FulfillmentMethodEntity fm = new FulfillmentMethodEntity();
        fm.setName("卡密自动发货");
        fm.setType("VOUCHER");
        fm.setDescription("");
        fm.setPriceDelta(BigDecimal.ZERO);
        fm.setRequiredFieldsJson("[]");
        fm.setIsActive(1);
        fm.setSortOrder(1);
        fm.setCreatedAt(now);
        fm.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(fm);
        this.voucherMethodId = fm.getId();

        SpecFulfillmentMethodEntity sfm = new SpecFulfillmentMethodEntity();
        sfm.setSpecId(specId);
        sfm.setMethodId(voucherMethodId);
        sfm.setIsActive(1);
        sfm.setSortOrder(1);
        specFulfillmentMethodMapper.insert(sfm);

        PaymentMethodEntity pm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY").last("LIMIT 1"));
        assertNotNull(pm);
        this.mockPaymentMethodId = pm.getId();

        SpecPaymentMethodEntity spm = new SpecPaymentMethodEntity();
        spm.setSpecId(specId);
        spm.setPaymentMethodId(mockPaymentMethodId);
        spm.setIsActive(1);
        spm.setSortOrder(1);
        specPaymentMethodMapper.insert(spm);

        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(specId);
        pool.setName("测试卡池");
        pool.setLowStockThreshold(1);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        for (int i = 1; i <= 5; i++) {
            voucherInventoryService.importVoucherCode(pool.getId(), "CHK-OTP", "CHK-OTP-CODE-00" + i, null);
        }
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(orderService, "mailSender", originalMailSender);
        paymentGatewayRegistry.register(paymentGatewayRegistry.mock());
        cleanAll();
    }

    private void cleanAll() {
        emailsToClean.add(email);
        emailsToClean.add(otherEmail);
        ipsToClean.add(ip);
        ipsToClean.add(otherIp);
        ipsToClean.add("127.0.0.1");
        for (String e : emailsToClean) {
            String h = orderService.checkoutEmailHash(e);
            redis.clearCheckoutAllForTest(h, null);
            redis.clearRecoveryAllForTest(
                    orderService.recoveryEmailHash(e),
                    orderService.recoveryCodeKey(orderService.recoveryEmailHash(e), null));
        }
        for (String addr : ipsToClean) {
            redis.clearCheckoutIpLimitForTest(orderService.checkoutIpHash(addr));
        }
        emailsToClean.clear();
        ipsToClean.clear();
    }

    @Test
    void httpSendCooldownIsPerEmailReportsRemainingAndDoesNotConsumeHourlyQuota() throws Exception {
        mockMvc.perform(post("/api/shop/orders/email-code/send")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.cooldownSeconds").value(60))
                .andExpect(jsonPath("$.data.expiresInSeconds").value(600));

        // 60s 内同邮箱再次请求（重复 6 次）必须全部被 60s 冷却拦截，且不得消耗每小时 5 次配额
        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/shop/orders/email-code/send")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\"}"))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value(ErrorCode.TOO_MANY_REQUESTS.code()))
                    .andExpect(jsonPath("$.message", containsString("秒后重试")));
        }

        // 不同邮箱不受该邮箱 60s 冷却影响
        mockMvc.perform(post("/api/shop/orders/email-code/send")
                        .with(req -> { req.setRemoteAddr(otherIp); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + otherEmail + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cooldownSeconds").value(60));

        // 清除原邮箱 60s 冷却后，应仍能再发 4 次（说明前面 6 次冷却拦截未扣小时计数），第 6 次触发每小时上限并回滚冷却键
        String hash = orderService.checkoutEmailHash(email);
        for (int i = 2; i <= 5; i++) {
            redis.clearCheckoutSendCooldown(hash);
            assertDoesNotThrow(() -> orderService.sendCheckoutEmailCode(email, ip));
        }
        redis.clearCheckoutSendCooldown(hash);
        BusinessException hourlyEx = assertThrows(
                BusinessException.class, () -> orderService.sendCheckoutEmailCode(email, ip));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, hourlyEx.errorCode());
        assertTrue(hourlyEx.getMessage().contains("每小时"));
        assertEquals(0, redis.getCheckoutSendCooldownRemainingSec(hash), "Hourly rejection must clear cooldown key");
    }

    @Test
    void forgedForwardedForHeaderCannotBypassIpHourlyLimit() throws Exception {
        String actualIp = "198.51.100.77";
        ipsToClean.add(actualIp);
        for (int i = 0; i < 20; i++) {
            String address = "xff-bypass-" + i + "@example.com";
            emailsToClean.add(address);
            mockMvc.perform(post("/api/shop/orders/email-code/send")
                            .with(req -> { req.setRemoteAddr(actualIp); return req; })
                            .header("X-Forwarded-For", "203.0.113." + (i + 1))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + address + "\"}"))
                    .andExpect(status().isOk());
        }
        String extra = "xff-bypass-extra@example.com";
        emailsToClean.add(extra);
        mockMvc.perform(post("/api/shop/orders/email-code/send")
                        .with(req -> { req.setRemoteAddr(actualIp); return req; })
                        .header("X-Forwarded-For", "192.0.2.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + extra + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(ErrorCode.TOO_MANY_REQUESTS.code()));
    }

    @Test
    void ipHourlyLimitBlocksAndRollsBackCooldown() {
        String burstIp = "203.0.113.88";
        ipsToClean.add(burstIp);
        for (int i = 0; i < 20; i++) {
            String addr = "ip-burst-" + i + "@example.com";
            emailsToClean.add(addr);
            orderService.sendCheckoutEmailCode(addr, burstIp);
        }
        String extraEmail = "ip-burst-21@example.com";
        emailsToClean.add(extraEmail);
        BusinessException ex = assertThrows(
                BusinessException.class, () -> orderService.sendCheckoutEmailCode(extraEmail, burstIp));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, ex.errorCode());
        assertTrue(ex.getMessage().contains("IP"));
        assertEquals(
                0,
                redis.getCheckoutSendCooldownRemainingSec(orderService.checkoutEmailHash(extraEmail)),
                "IP hourly rejection must clear newly acquired cooldown key");
    }

    @Test
    void orderCreateEnforcesVerifyCodeLockoutIdempotencyReplayAndSingleUse() throws Exception {
        orderService.sendCheckoutEmailCode(email, ip);
        String hash = orderService.checkoutEmailHash(email);
        String realCode = redis.getCheckoutCode(hash);
        assertNotNull(realCode);
        String wrongCode = "000000".equals(realCode) ? "999999" : "000000";

        // 连续 4 次错码 -> 400 / 10004
        for (int i = 0; i < 4; i++) {
            final int attempt = i;
            BusinessException ex = assertThrows(
                    BusinessException.class,
                    () -> orderService.create(
                            new OrderService.CreateRequest(
                                    String.valueOf(specId),
                                    String.valueOf(voucherMethodId),
                                    String.valueOf(mockPaymentMethodId),
                                    1,
                                    email,
                                    true,
                                    Map.of(),
                                    wrongCode),
                            "idem-wrong-" + attempt + "-" + UUID.randomUUID(),
                            ip));
            assertEquals(ErrorCode.INVALID_VERIFY_CODE, ex.errorCode());
        }
        assertFalse(redis.isCheckoutLocked(hash));

        // 第 5 次错码 -> 429 / 10002 触发 15 分钟锁定
        BusinessException lockEx = assertThrows(
                BusinessException.class,
                () -> orderService.create(
                        new OrderService.CreateRequest(
                                String.valueOf(specId),
                                String.valueOf(voucherMethodId),
                                String.valueOf(mockPaymentMethodId),
                                1,
                                email,
                                true,
                                Map.of(),
                                wrongCode),
                        "idem-wrong-5-" + UUID.randomUUID(),
                        ip));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, lockEx.errorCode());
        assertTrue(redis.isCheckoutLocked(hash));

        // 锁定态下即使提交正确验证码或重新发信也必须拒绝
        BusinessException lockedCreateEx = assertThrows(
                BusinessException.class,
                () -> orderService.create(
                        new OrderService.CreateRequest(
                                String.valueOf(specId),
                                String.valueOf(voucherMethodId),
                                String.valueOf(mockPaymentMethodId),
                                1,
                                email,
                                true,
                                Map.of(),
                                realCode),
                        "idem-locked-ok-" + UUID.randomUUID(),
                        ip));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, lockedCreateEx.errorCode());

        // 解锁后使用有效验证码下单成功，同 Idempotency-Key 重放成功，换 Idempotency-Key 复用同一验证码被拒
        redis.clearCheckoutAllForTest(hash, orderService.checkoutIpHash(ip));
        orderService.sendCheckoutEmailCode(email, ip);
        String freshCode = redis.getCheckoutCode(hash);
        String idemKey = "idem-checkout-ok-" + UUID.randomUUID();
        OrderService.CreateRequest req = new OrderService.CreateRequest(
                String.valueOf(specId),
                String.valueOf(voucherMethodId),
                String.valueOf(mockPaymentMethodId),
                1,
                email,
                true,
                Map.of(),
                " " + freshCode + " ");
        OrderService.CreateResponse created = orderService.create(req, idemKey, ip);
        assertNotNull(created.orderNo());

        // 同幂等键重放（验证码已消费）必须直接返回既有订单
        OrderService.CreateResponse replayed = orderService.create(req, idemKey, ip);
        assertEquals(created.orderNo(), replayed.orderNo());

        // 换新幂等键企图复用同一验证码必须被拒（400 / 10004）
        BusinessException reuseEx = assertThrows(
                BusinessException.class,
                () -> orderService.create(req, "idem-reuse-" + UUID.randomUUID(), ip));
        assertEquals(ErrorCode.INVALID_VERIFY_CODE, reuseEx.errorCode());
    }

    @Test
    void concurrentDifferentIdempotencyKeysWithSameCodeOnlyOneSucceeds() throws Exception {
        orderService.sendCheckoutEmailCode(email, ip);
        String hash = orderService.checkoutEmailHash(email);
        String code = redis.getCheckoutCode(hash);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results = pool.invokeAll(List.of(
                    (Callable<Boolean>) () -> redis.consumeCheckoutCodeIfMatches(hash, code, "idem-a"),
                    (Callable<Boolean>) () -> redis.consumeCheckoutCodeIfMatches(hash, code, "idem-b")));
            long success = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) {
                    success++;
                }
            }
            assertEquals(1, success, "Only one distinct idempotency key may consume a checkout OTP");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void checkoutAndRecoveryNamespacesAreIsolated() {
        String hash = orderService.checkoutEmailHash(email);
        String recoveryKey = orderService.recoveryCodeKey(orderService.recoveryEmailHash(email), null);
        redis.storeCheckoutCode(hash, "123456", Duration.ofMinutes(10));
        redis.storeRecoveryCode(recoveryKey, "654321", Duration.ofMinutes(10));

        assertFalse(redis.consumeCheckoutCodeIfMatches(hash, "654321", "idem-iso-1"));
        assertFalse(redis.consumeRecoveryCodeIfMatches(recoveryKey, "123456"));
        assertTrue(redis.consumeCheckoutCodeIfMatches(hash, "123456", "idem-iso-2"));
        assertTrue(redis.consumeRecoveryCodeIfMatches(recoveryKey, "654321"));
    }

    @Test
    void mailSendFailureRollsBackCodeAndCooldown() {
        MailSender failingSender = message -> new MailSender.MailSendResult(false, "", "Resend HTTP 503", true);
        ReflectionTestUtils.setField(orderService, "mailSender", failingSender);

        BusinessException ex = assertThrows(
                BusinessException.class, () -> orderService.sendCheckoutEmailCode(email, ip));
        assertEquals(ErrorCode.INTERNAL_ERROR, ex.errorCode());
        String hash = orderService.checkoutEmailHash(email);
        assertNull(redis.getCheckoutCode(hash), "Failed send must delete stored checkout code");
        assertEquals(0, redis.getCheckoutSendCooldownRemainingSec(hash), "Failed send must rollback 60s cooldown");

        // 恢复正常发信器后用户可立即重试发信
        ReflectionTestUtils.setField(orderService, "mailSender", originalMailSender);
        OrderService.CheckoutEmailCodeResponse retryRes = orderService.sendCheckoutEmailCode(email, ip);
        assertEquals(60, retryRes.cooldownSeconds());
        assertNotNull(redis.getCheckoutCode(hash));
    }

    @Test
    void gatewayFailureMapsTo400PaymentChannelUnavailableAndPreservesCheckoutCodeForImmediateRetry() throws Exception {
        orderService.sendCheckoutEmailCode(email, ip);
        String hash = orderService.checkoutEmailHash(email);
        String code = redis.getCheckoutCode(hash);
        assertNotNull(code);

        PaymentGatewayAdapter failingGateway = new PaymentGatewayAdapter() {
            @Override
            public String providerCode() {
                return "MOCK";
            }

            @Override
            public PaymentCreateResult createPayment(PaymentRequest request) {
                throw new PaymentGatewayException("Simulated ZPay mapi failure");
            }

            @Override
            public PaymentQuery query(String paymentNo) {
                return new PaymentQuery(paymentNo, null, false, false, null, null, "ERR", false);
            }

            @Override
            public RefundResult refund(String paymentNo, BigDecimal expectedPaidAmount, BigDecimal refundAmount) {
                return new RefundResult("OFFLINE_RECORD", "PENDING_MANUAL", false, "ERR");
            }
        };

        String firstIdemKey = "idem-gw-fail-" + UUID.randomUUID();
        String payload = """
                {
                  "specId": "%d",
                  "fulfillmentMethodId": "%d",
                  "paymentMethodId": "%d",
                  "quantity": 1,
                  "email": "%s",
                  "emailVerifyCode": "%s",
                  "mustReadAck": true
                }
                """.formatted(specId, voucherMethodId, mockPaymentMethodId, email, code);

        paymentGatewayRegistry.register(failingGateway);
        try {
            mockMvc.perform(post("/api/shop/orders")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .header("Idempotency-Key", firstIdemKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE.code()))
                    .andExpect(jsonPath("$.message", containsString("支付渠道暂不可用")));
        } finally {
            paymentGatewayRegistry.register(paymentGatewayRegistry.mock());
        }

        // 网关失败后原验证码必须保留，顾客无需重等 60 秒
        assertEquals(code, redis.getCheckoutCode(hash), "Gateway failure must not consume checkout OTP");

        // 使用换新的 Idempotency-Key 与同一验证码立即重试必须建单成功
        String retryIdemKey = "idem-gw-retry-new-" + UUID.randomUUID();
        mockMvc.perform(post("/api/shop/orders")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .header("Idempotency-Key", retryIdemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").isNotEmpty());

        // 建单成功后同一验证码不可再被新幂等键复用
        mockMvc.perform(post("/api/shop/orders")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .header("Idempotency-Key", "idem-gw-replay-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_VERIFY_CODE.code()));

        // 验证同 Idempotency-Key 在网关失败后也可直接重试成功
        redis.clearCheckoutAllForTest(hash, orderService.checkoutIpHash(ip));
        orderService.sendCheckoutEmailCode(email, ip);
        String code2 = redis.getCheckoutCode(hash);
        String sameIdemKey = "idem-gw-same-" + UUID.randomUUID();
        String payload2 = """
                {
                  "specId": "%d",
                  "fulfillmentMethodId": "%d",
                  "paymentMethodId": "%d",
                  "quantity": 1,
                  "email": "%s",
                  "emailVerifyCode": "%s",
                  "mustReadAck": true
                }
                """.formatted(specId, voucherMethodId, mockPaymentMethodId, email, code2);
        paymentGatewayRegistry.register(failingGateway);
        try {
            mockMvc.perform(post("/api/shop/orders")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .header("Idempotency-Key", sameIdemKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload2))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE.code()));
        } finally {
            paymentGatewayRegistry.register(paymentGatewayRegistry.mock());
        }
        assertEquals(code2, redis.getCheckoutCode(hash));
        mockMvc.perform(post("/api/shop/orders")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .header("Idempotency-Key", sameIdemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload2))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void resendValidationError422MapsTo400InvalidParamAndRollsBackCooldown() throws Exception {
        MailSender invalidRecipientSender = message -> new MailSender.MailSendResult(
                false, "", "Resend HTTP 422 (validation_error: Invalid to field)", false, true);
        ReflectionTestUtils.setField(orderService, "mailSender", invalidRecipientSender);

        mockMvc.perform(post("/api/shop/orders/email-code/send")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_PARAM.code()))
                .andExpect(jsonPath("$.message", containsString("邮箱地址无效或不受支持")));
        String checkoutHash = orderService.checkoutEmailHash(email);
        assertNull(redis.getCheckoutCode(checkoutHash));
        assertEquals(0, redis.getCheckoutSendCooldownRemainingSec(checkoutHash));

        mockMvc.perform(post("/api/shop/orders/recovery/send-code")
                        .with(req -> { req.setRemoteAddr(ip); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_PARAM.code()))
                .andExpect(jsonPath("$.message", containsString("邮箱地址无效或不受支持")));
        String recoveryHash = orderService.recoveryEmailHash(email);
        String recoveryCodeKey = orderService.recoveryCodeKey(recoveryHash, null);
        assertNull(redis.getRecoveryCode(recoveryCodeKey));
        assertNull(redis.getValue("recovery:cd:" + recoveryHash));
    }

    @Test
    void unknownApiPathsReturnStandard404InsteadOf500() throws Exception {
        mockMvc.perform(get("/api/shop/not-exist-path"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message", containsString("不存在")));

        mockMvc.perform(get("/api/unknown-endpoint"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }
}
