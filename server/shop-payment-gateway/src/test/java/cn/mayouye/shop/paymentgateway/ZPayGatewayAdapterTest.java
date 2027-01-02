package cn.mayouye.shop.paymentgateway;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ZPayGatewayAdapterTest {

    private static final ZPayConfig TEST_CONFIG =
            new ZPayConfig("https://zpayz.cn/", "20220715225121", "test-secret-key", "", "SUBMIT_POST", false);

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void generatePaymentNoIs24DigitsNumeric() {
        String p1 = ZPayGatewayAdapter.generatePaymentNo();
        String p2 = ZPayGatewayAdapter.generatePaymentNo();
        assertTrue(p1.matches("^\\d{24}$"), "Expected 24 numeric digits, got: " + p1);
        assertNotEquals(p1, p2);
    }

    @Test
    void configRejectsNonHttpsGatewayUrlAndDefaultsCheckoutModeToMapi() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ZPayConfig("http://zpayz.cn", "1001", "secret", "", "SUBMIT_POST", false));
        ZPayConfig defaulted = new ZPayConfig("https://zpayz.cn", "1001", "secret", "", "", false);
        assertEquals("MAPI", defaulted.checkoutMode());
    }

    @Test
    void createPaymentValidatesUrlsAndSignsSubmitForm() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        PaymentCreateResult result = adapter.createPayment(new PaymentRequest(
                paymentNo,
                new BigDecimal("89.0"),
                "ChatGPT Plus 独享月卡 <官方>&测试",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "127.0.0.1",
                "ORD20261228ABC1234567"));

        assertEquals("https://zpayz.cn/submit.php", result.actionUrl());
        assertEquals("alipay", result.formFields().get("type"));
        assertEquals("89.00", result.formFields().get("money"));
        assertEquals("MD5", result.formFields().get("sign_type"));
        assertFalse(result.formFields().get("name").contains("<"));
        assertFalse(result.formFields().get("name").contains("&"));
        assertEquals(32, result.formFields().get("sign").length());
        assertEquals(
                ZPayGatewayAdapter.sign(result.formFields(), TEST_CONFIG.key()),
                result.formFields().get("sign"));
    }

    @Test
    void submitEndpointMockReceivesValidSignedFormAndHandlesTextHtmlErrorResponse() throws Exception {
        AtomicReference<String> capturedMethod = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server = startServer("/submit.php", 200, 0,
                "{\"code\":\"error\",\"msg\":\"通道维护中\"}",
                capturedMethod, new AtomicReference<>(), capturedBody, new AtomicInteger());

        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        PaymentCreateResult form = adapter.createPayment(new PaymentRequest(
                paymentNo,
                new BigDecimal("0.01"),
                "ChatGPT 0.01 Submit 测试",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "127.0.0.1",
                "ORD_SUBMIT_01"));

        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, String> entry : form.formFields().entrySet()) {
            if (!encoded.isEmpty()) {
                encoded.append('&');
            }
            encoded.append(java.net.URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(java.net.URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        var httpClient = HttpClient.newHttpClient();
        var req = java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/submit.php"))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(encoded.toString(), StandardCharsets.UTF_8))
                .build();
        var resp = httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals("POST", capturedMethod.get());
        assertEquals("text/html; charset=utf-8", resp.headers().firstValue("Content-Type").orElse(""));
        Map<String, String> posted = parseForm(capturedBody.get());
        assertEquals(TEST_CONFIG.pid(), posted.get("pid"));
        assertEquals(paymentNo, posted.get("out_trade_no"));
        assertEquals("MD5", posted.get("sign_type"));
        assertEquals(ZPayGatewayAdapter.sign(posted, TEST_CONFIG.key()), posted.get("sign"));
        assertTrue(resp.body().contains("\"code\":\"error\""));
    }

    @Test
    void createPaymentMapiPostsSignedFormAndParsesPayUrl() throws Exception {
        AtomicReference<String> capturedMethod = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server = startServer("/mapi.php", 200, 0,
                "{\"code\":1,\"trade_no\":\"ZP202612290001\",\"payurl\":\"https://zpayz.cn/pay/alipay/abc123\",\"qrcode\":\"https://qr.alipay.com/bax00001\",\"img\":\"https://zpayz.cn/qrcode.png\"}",
                capturedMethod, new AtomicReference<>(), capturedBody, new AtomicInteger());

        ZPayConfig mapiConfig = new ZPayConfig(
                "https://zpayz.cn", "20220715225121", "mapi_secret_987654", "CID_ALI_01", "MAPI", false);
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                mapiConfig,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(3));

        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        PaymentCreateResult result = adapter.createPayment(new PaymentRequest(
                paymentNo,
                new BigDecimal("0.01"),
                "ChatGPT 0.01 测试单",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "203.0.113.10",
                "ORD_MAPI_01"));

        assertEquals("POST", capturedMethod.get());
        assertEquals("MAPI", result.checkoutMode());
        assertEquals("https://zpayz.cn/pay/alipay/abc123", result.actionUrl());
        assertEquals("ZP202612290001", result.formFields().get("trade_no"));
        assertEquals("https://qr.alipay.com/bax00001", result.formFields().get("qrcode"));
        assertEquals("https://zpayz.cn/qrcode.png", result.formFields().get("img"));

        Map<String, String> posted = parseForm(capturedBody.get());
        assertEquals("20220715225121", posted.get("pid"));
        assertEquals("alipay", posted.get("type"));
        assertEquals("0.01", posted.get("money"));
        assertEquals("203.0.113.10", posted.get("clientip"));
        assertEquals("pc", posted.get("device"));
        assertEquals("CID_ALI_01", posted.get("cid"));
        assertEquals("MD5", posted.get("sign_type"));
        assertEquals(ZPayGatewayAdapter.sign(posted, mapiConfig.key()), posted.get("sign"));
    }

    @Test
    void createPaymentMapiRejectsErrorWithoutLeakingKey() throws Exception {
        String secretKey = "MAPI_ERR_SECRET_KEY_777";
        server = startServer("/mapi.php", 200, 0,
                "{\"code\":\"error\",\"msg\":\"签名校验失败 key=" + secretKey + "\"}",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), new AtomicInteger());

        ZPayConfig mapiConfig = new ZPayConfig(
                "https://zpayz.cn", "20220715225121", secretKey, "", "MAPI", false);
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                mapiConfig,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(3));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> adapter.createPayment(
                new PaymentRequest(
                        ZPayGatewayAdapter.generatePaymentNo(),
                        new BigDecimal("0.01"),
                        "测试单",
                        "ALIPAY",
                        "https://shop.example.com/api/callbacks/zpay",
                        "https://shop.example.com/api/callbacks/zpay/return",
                        "127.0.0.1",
                        null)));
        assertFalse(ex.getMessage().contains(secretKey));
    }

    @Test
    void createPaymentRejectsQueryInNotifyOrReturnUrl() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.createPayment(new PaymentRequest(
                        paymentNo,
                        new BigDecimal("10.00"),
                        "ChatGPT Plus 月卡",
                        "ALIPAY",
                        "https://shop.example.com/api/callbacks/zpay?foo=1",
                        "https://shop.example.com/api/callbacks/zpay/return",
                        "127.0.0.1",
                        null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.createPayment(new PaymentRequest(
                        paymentNo,
                        new BigDecimal("10.00"),
                        "ChatGPT Plus 月卡",
                        "ALIPAY",
                        "https://shop.example.com/api/callbacks/zpay",
                        "https://shop.example.com/api/callbacks/zpay/return?orderNo=1",
                        "127.0.0.1",
                        null)));
    }

    @Test
    void verifyCallbackAcceptsValidSignatureAndBigDecimalAmountEquivalence() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        Map<String, String> callback = new HashMap<>();
        callback.put("pid", "20220715225121");
        callback.put("name", "ChatGPT Plus 独享月卡");
        callback.put("money", "1"); // 1 vs 1.00 必须按 BigDecimal 相等放行
        callback.put("out_trade_no", "202612280800001234567890");
        callback.put("trade_no", "ZP202612289999");
        callback.put("trade_status", "TRADE_SUCCESS");
        callback.put("type", "alipay");
        callback.put("param", ""); // 空值不参与签名
        callback.put("sign_type", "MD5");
        callback.put("sign", ZPayGatewayAdapter.sign(callback, TEST_CONFIG.key()));

        assertTrue(adapter.verifyCallback(callback, new BigDecimal("1.00")));
        assertFalse(adapter.verifyCallback(callback, new BigDecimal("1.01")));

        callback.put("sign_type", "RSA");
        assertFalse(adapter.verifyCallback(callback, new BigDecimal("1.00")));
    }

    @Test
    void verifyCallbackRejectsNonSuccessTradeStatusAndTamperedSign() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        Map<String, String> callback = new HashMap<>();
        callback.put("pid", "20220715225121");
        callback.put("money", "89.00");
        callback.put("out_trade_no", "202612280800001234567890");
        callback.put("trade_status", "WAIT_BUYER_PAY");
        callback.put("sign_type", "MD5");
        callback.put("sign", ZPayGatewayAdapter.sign(callback, TEST_CONFIG.key()));

        assertFalse(adapter.verifyCallback(callback, new BigDecimal("89.00")));

        callback.put("trade_status", "TRADE_SUCCESS");
        assertFalse(adapter.verifyCallback(callback, new BigDecimal("89.00")));
    }

    @Test
    void parseQueryResponseHandlesIntegerAndStringErrorCodesAndShanghaiTimezone() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        String okJson = """
                {
                  "code": 1,
                  "msg": "查询订单号成功！",
                  "trade_no": "2026122922001412345678901234",
                  "out_trade_no": "202612280800001234567890",
                  "pid": "20220715225121",
                  "money": "89.00",
                  "status": 1,
                  "endtime": "2026-12-28 16:00:00"
                }
                """;
        PaymentQuery ok = adapter.parseQueryResponse("202612280800001234567890", okJson);
        assertTrue(ok.querySucceeded());
        assertTrue(ok.paid());
        assertFalse(ok.refunded());
        assertFalse(ok.orderNotFound());
        assertEquals("2026122922001412345678901234", ok.channelTradeNo());
        assertEquals(0, new BigDecimal("89.00").compareTo(ok.paidAmount()));
        assertEquals(Instant.parse("2026-12-28T08:00:00Z"), ok.paidAtUtc());

        // T-27 实测未支付态：status=0, trade_no=null，且 endtime 等于 addtime（严禁以 endtime 判付）
        String unpaidJson = """
                {
                  "code": 1,
                  "msg": "查询订单号成功！",
                  "trade_no": null,
                  "out_trade_no": "202612280800001234567890",
                  "pid": "20220715225121",
                  "money": "0.01",
                  "status": 0,
                  "addtime": "2026-12-28 16:00:00",
                  "endtime": "2026-12-28 16:00:00"
                }
                """;
        PaymentQuery unpaid = adapter.parseQueryResponse("202612280800001234567890", unpaidJson);
        assertTrue(unpaid.querySucceeded());
        assertFalse(unpaid.paid());
        assertFalse(unpaid.refunded());
        assertFalse(unpaid.orderNotFound());
        assertNull(unpaid.channelTradeNo());
        assertNull(unpaid.paidAtUtc(), "Must never infer payment from endtime when status=0");

        // T-27 实测三态之已退款：status=2 -> refunded=true, paid=false
        String refundedJson = """
                {
                  "code": 1,
                  "msg": "查询订单号成功！",
                  "trade_no": "2026122922001412345678901234",
                  "out_trade_no": "202612280800001234567890",
                  "pid": "20220715225121",
                  "money": "0.01",
                  "status": 2,
                  "endtime": "2026-12-28 16:00:00"
                }
                """;
        PaymentQuery refunded = adapter.parseQueryResponse("202612280800001234567890", refundedJson);
        assertTrue(refunded.querySucceeded());
        assertFalse(refunded.paid());
        assertTrue(refunded.refunded());
        assertFalse(refunded.orderNotFound());

        // 未知 status（如 status=3 或缺失）必须判为不可判定（querySucceeded=false, orderNotFound=false），禁止超时误关单
        PaymentQuery unknownStatus = adapter.parseQueryResponse("202612280800001234567890", """
                {"code":1,"msg":"ok","out_trade_no":"202612280800001234567890","pid":"20220715225121","status":3}
                """);
        assertFalse(unknownStatus.querySucceeded());
        assertFalse(unknownStatus.paid());
        assertFalse(unknownStatus.refunded());
        assertFalse(unknownStatus.orderNotFound());
        assertEquals("UNKNOWN_STATUS_3", unknownStatus.rawMessage());

        PaymentQuery missingStatus = adapter.parseQueryResponse("202612280800001234567890", """
                {"code":1,"msg":"ok","out_trade_no":"202612280800001234567890","pid":"20220715225121"}
                """);
        assertFalse(missingStatus.querySucceeded());
        assertFalse(missingStatus.orderNotFound());
        assertEquals("UNKNOWN_STATUS_EMPTY", missingStatus.rawMessage());

        // T-27 实测不存在订单返回 code=0 整数 + "订单编号不存在"，同时兼容字符串 "error"
        PaymentQuery errInt = adapter.parseQueryResponse(
                "202612280800001234567890", "{\"code\":0,\"msg\":\"订单编号不存在\"}");
        assertFalse(errInt.querySucceeded());
        assertFalse(errInt.paid());
        assertFalse(errInt.refunded());
        assertTrue(errInt.orderNotFound());
        assertEquals("订单编号不存在", errInt.rawMessage());

        String errJson = """
                {"code":"error","msg":"订单不存在"}
                """;
        PaymentQuery err = adapter.parseQueryResponse("202612280800001234567890", errJson);
        assertFalse(err.querySucceeded());
        assertFalse(err.paid());
        assertTrue(err.orderNotFound());
        assertEquals("订单不存在", err.rawMessage());
    }

    @Test
    void activeHttpQueryHandlesPaidUnpaidNotFoundServerErrorTimeoutAndRedactsKey() throws Exception {
        String secretKey = "ZPAY+SECRET&KEY#2026";
        ZPayConfig liveCfg = new ZPayConfig("https://zpayz.cn", "20220715225121", secretKey, "", "SUBMIT_POST", false);
        String paymentNo = "202612290800001234567890";

        // 1. 已支付 + 校验 URL 编码后的 pid/key/out_trade_no
        AtomicReference<String> capturedQuery = new AtomicReference<>();
        server = startServer("/api.php", 200, 0, """
                {"code":1,"msg":"ok","trade_no":"ZP_HTTP_1","out_trade_no":"202612290800001234567890","pid":"20220715225121","money":"0.01","status":1,"endtime":"2026-12-29 18:00:00"}
                """, new AtomicReference<>(), capturedQuery, new AtomicReference<>(), new AtomicInteger());
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                liveCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));

        PaymentQuery paid = adapter.query(paymentNo);
        assertTrue(paid.querySucceeded());
        assertTrue(paid.paid());
        assertFalse(paid.orderNotFound());
        assertEquals("ZP_HTTP_1", paid.channelTradeNo());
        assertEquals(Instant.parse("2026-12-29T10:00:00Z"), paid.paidAtUtc());
        Map<String, String> parsedQuery = parseForm(capturedQuery.get());
        assertEquals("order", parsedQuery.get("act"));
        assertEquals(secretKey, parsedQuery.get("key"));
        assertEquals(paymentNo, parsedQuery.get("out_trade_no"));
        server.stop(0);

        // 2. 订单不存在（T-27 实测 code=0 + 订单编号不存在）-> orderNotFound=true（允许超时关单）
        server = startServer("/api.php", 200, 0,
                "{\"code\":0,\"msg\":\"订单编号不存在 key=" + secretKey + "\"}",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), new AtomicInteger());
        adapter = new ZPayGatewayAdapter(
                liveCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentQuery missing = adapter.query(paymentNo);
        assertFalse(missing.querySucceeded());
        assertFalse(missing.paid());
        assertFalse(missing.refunded());
        assertTrue(missing.orderNotFound());
        assertFalse(missing.rawMessage().contains(secretKey));
        server.stop(0);

        // 2.1 T-27 实测已退款三态（status=2）-> querySucceeded=true, refunded=true, paid=false
        server = startServer("/api.php", 200, 0, """
                {"code":1,"msg":"ok","trade_no":"2026122922001412345678901234","out_trade_no":"202612290800001234567890","pid":"20220715225121","money":"0.01","status":2,"endtime":"2026-12-29 18:00:00"}
                """, new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), new AtomicInteger());
        adapter = new ZPayGatewayAdapter(
                liveCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentQuery refunded = adapter.query(paymentNo);
        assertTrue(refunded.querySucceeded());
        assertFalse(refunded.paid());
        assertTrue(refunded.refunded());
        assertFalse(refunded.orderNotFound());
        server.stop(0);

        // 3. HTTP 500 -> querySucceeded=false, orderNotFound=false（不可关单）
        server = startServer("/api.php", 500, 0, "Internal Server Error",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), new AtomicInteger());
        adapter = new ZPayGatewayAdapter(
                liveCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentQuery err500 = adapter.query(paymentNo);
        assertFalse(err500.querySucceeded());
        assertFalse(err500.orderNotFound());
        assertEquals("HTTP_500", err500.rawMessage());
        server.stop(0);

        // 4. 读超时 -> querySucceeded=false, orderNotFound=false 且绝不泄露 key
        server = startServer("/api.php", 200, 300, "{\"code\":1,\"status\":0}",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), new AtomicInteger());
        adapter = new ZPayGatewayAdapter(
                liveCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofMillis(80));
        PaymentQuery timedOut = adapter.query(paymentNo);
        assertFalse(timedOut.querySucceeded());
        assertFalse(timedOut.orderNotFound());
        assertFalse(timedOut.rawMessage().contains(secretKey));
    }

    @Test
    void redactSensitiveTextMasksKeyInUrlAndErrorMessage() {
        String raw = "GET https://zpayz.cn/api.php?act=order&pid=1001&key=SECRET_ABC_123&out_trade_no=1 failed";
        String redacted = ZPayGatewayAdapter.redactSensitiveText(raw, "SECRET_ABC_123");
        assertFalse(redacted.contains("SECRET_ABC_123"));
        assertTrue(redacted.contains("key=***&out_trade_no=1"));
    }

    @Test
    void refundDefaultsToOfflineRecordAndEnforcesFullAmount() {
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(TEST_CONFIG);
        RefundResult res = adapter.refund(
                "202612280800001234567890", new BigDecimal("89.00"), new BigDecimal("89.00"));
        assertEquals("OFFLINE_RECORD", res.refundMode());
        assertFalse(res.gatewayCalled());

        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.refund(
                        "202612280800001234567890", new BigDecimal("89.00"), new BigDecimal("50.00")));
    }

    @Test
    void refundOriginalRouteMakesSingleRequestAndKeepsProcessingOnTimeoutWithoutRetry() throws Exception {
        String refundFixture = "dummy-refund-fixture";
        ZPayConfig refundCfg = new ZPayConfig("https://zpayz.cn", "20220715225121", refundFixture, "", "SUBMIT_POST", true);
        String paymentNo = "202612290800001234567890";

        // 1. 成功返回 T-27 实测原文 {"code":1,"msg":"已退款"} -> SUCCEEDED
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>();
        server = startServer("/api.php", 200, 0, "{\"code\":1,\"msg\":\"已退款\"}",
                new AtomicReference<>(), new AtomicReference<>(), body, calls);
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                refundCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        RefundResult ok = adapter.refund(paymentNo, new BigDecimal("0.01"), new BigDecimal("0.01"));
        assertEquals("GATEWAY_ORIGINAL", ok.refundMode());
        assertEquals("SUCCEEDED", ok.status());
        assertTrue(ok.gatewayCalled());
        assertEquals(1, calls.get());
        Map<String, String> posted = parseForm(body.get());
        assertEquals(paymentNo, posted.get("out_trade_no"));
        assertEquals("0.01", posted.get("money"));
        server.stop(0);

        // 2. 读超时 -> 严格保持 PROCESSING，严禁自动重试（calls == 1），且不泄露 key
        AtomicInteger timeoutCalls = new AtomicInteger();
        server = startServer("/api.php", 200, 300, "{\"code\":1}",
                new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>(), timeoutCalls);
        adapter = new ZPayGatewayAdapter(
                refundCfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofMillis(80));
        RefundResult unknown = adapter.refund(paymentNo, new BigDecimal("0.01"), new BigDecimal("0.01"));
        assertEquals("GATEWAY_ORIGINAL", unknown.refundMode());
        assertEquals("PROCESSING", unknown.status());
        assertTrue(unknown.gatewayCalled());
        assertEquals(1, timeoutCalls.get(), "Refund must NEVER auto-retry");
        assertFalse(unknown.message().contains(refundFixture));
    }

    @Test
    void mockGatewayTracksPaymentState() {
        MockAggregatePaymentGateway mock = new MockAggregatePaymentGateway();
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        mock.createPayment(new PaymentRequest(
                paymentNo,
                new BigDecimal("19.90"),
                "Test",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/mock",
                "https://shop.example.com/api/callbacks/mock/return",
                "127.0.0.1",
                null));
        assertFalse(mock.query(paymentNo).paid());
        mock.markPaid(paymentNo, "MOCK_TRADE_1", new BigDecimal("19.90"));
        assertTrue(mock.query(paymentNo).paid());
    }

    @Test
    void parseZPayJsonObjectUnwrapsDoubleEncodedObjectAndRejectsEmpty() {
        JsonNode node = ZPayGatewayAdapter.parseZPayJsonObject("\"{\\\"code\\\":1,\\\"payurl\\\":\\\"https://pay.example/1\\\"}\"");
        assertEquals("1", node.path("code").asText());
        assertEquals("https://pay.example/1", node.path("payurl").asText());
        assertThrows(PaymentGatewayException.class, () -> ZPayGatewayAdapter.parseZPayJsonObject("  "));
    }

    @Test
    void httpCallsAvoidApplicationJsonAcceptAndUnwrapDoubleEncodedResponses() throws Exception {
        String secretKey = "DOUBLE_JSON_SECRET_123";
        ZPayConfig cfg = new ZPayConfig("https://zpayz.cn", "20220715225121", secretKey, "", "MAPI", true);
        String paymentNo = "202612310800001234567890";

        // 1. mapi.php returns double-encoded JSON string
        AtomicReference<String> mapiAccept = new AtomicReference<>();
        String doubleMapi = "\"{\\\"code\\\":1,\\\"msg\\\":\\\"success\\\",\\\"trade_no\\\":\\\"ZP_DBL_1\\\",\\\"payurl\\\":\\\"https://qr.alipay.com/dbl01\\\",\\\"qrcode\\\":\\\"https://qr.alipay.com/dbl01\\\"}\"";
        server = startServerWithAccept("/mapi.php", 200, doubleMapi, mapiAccept);
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                cfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentCreateResult created = adapter.createPayment(new PaymentRequest(
                paymentNo,
                new BigDecimal("0.01"),
                "测试商品001",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "203.0.113.10",
                "ORD_DBL_01"));
        assertNotEquals("application/json", mapiAccept.get());
        assertEquals("https://qr.alipay.com/dbl01", created.actionUrl());
        assertEquals("ZP_DBL_1", created.formFields().get("trade_no"));
        server.stop(0);

        // 2. api.php?act=order returns double-encoded JSON string
        AtomicReference<String> queryAccept = new AtomicReference<>();
        String doubleQuery = "\"{\\\"code\\\":1,\\\"msg\\\":\\\"ok\\\",\\\"trade_no\\\":\\\"ZP_DBL_1\\\",\\\"out_trade_no\\\":\\\"202612310800001234567890\\\",\\\"pid\\\":\\\"20220715225121\\\",\\\"money\\\":\\\"0.01\\\",\\\"status\\\":1,\\\"endtime\\\":\\\"2026-12-31 18:00:00\\\"}\"";
        server = startServerWithAccept("/api.php", 200, doubleQuery, queryAccept);
        adapter = new ZPayGatewayAdapter(
                cfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentQuery queried = adapter.query(paymentNo);
        assertNotEquals("application/json", queryAccept.get());
        assertTrue(queried.querySucceeded());
        assertTrue(queried.paid());
        assertEquals("ZP_DBL_1", queried.channelTradeNo());
        server.stop(0);

        // 3. api.php?act=refund returns double-encoded JSON string
        AtomicReference<String> refundAccept = new AtomicReference<>();
        String doubleRefund = "\"{\\\"code\\\":1,\\\"msg\\\":\\\"已退款\\\"}\"";
        server = startServerWithAccept("/api.php", 200, doubleRefund, refundAccept);
        adapter = new ZPayGatewayAdapter(
                cfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        RefundResult refunded = adapter.refund(paymentNo, new BigDecimal("0.01"), new BigDecimal("0.01"));
        assertNotEquals("application/json", refundAccept.get());
        assertEquals("SUCCEEDED", refunded.status());
    }

    @Test
    void mapiNullMsgAndEmptyBodyThrowPaymentGatewayExceptionWithoutLeakingKey() throws Exception {
        String secretKey = "RAW_SECRET_NO_PREFIX_999";
        ZPayConfig cfg = new ZPayConfig("https://zpayz.cn", "20220715225121", secretKey, "", "MAPI", false);
        PaymentRequest req = new PaymentRequest(
                ZPayGatewayAdapter.generatePaymentNo(),
                new BigDecimal("0.01"),
                "测试单",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "127.0.0.1",
                null);

        for (String body : new String[] {
            "{\"code\":0,\"msg\":null}",
            "{\"code\":0}",
            "",
            "{\"code\":\"error\",\"msg\":\"raw secret " + secretKey + " sign=abc123def\"}"
        }) {
            if (server != null) {
                server.stop(0);
            }
            server = startServerWithAccept("/mapi.php", 200, body, new AtomicReference<>());
            ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                    cfg,
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    Duration.ofSeconds(2));
            PaymentGatewayException ex = assertThrows(PaymentGatewayException.class, () -> adapter.createPayment(req));
            assertFalse(ex.getMessage().contains(secretKey), "Must redact raw secret key in exception message");
            assertFalse(ex.getMessage().contains("abc123def"), "Must redact sign= value in exception message");
        }
    }

    @Test
    void queryReturnsFailedStateInsteadOfThrowingOnEmptyOrMalformedBody() throws Exception {
        ZPayConfig cfg = new ZPayConfig("https://zpayz.cn", "20220715225121", "query-secret-999", "", "MAPI", false);
        String paymentNo = "202612310800001234567891";

        for (String body : new String[] {"", "<html>502 Bad Gateway</html>"}) {
            if (server != null) {
                server.stop(0);
            }
            server = startServerWithAccept("/api.php", 200, body, new AtomicReference<>());
            ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                    cfg,
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    Duration.ofSeconds(2));
            PaymentQuery result = assertDoesNotThrow(() -> adapter.query(paymentNo));
            assertFalse(result.querySucceeded());
            assertFalse(result.paid());
            assertFalse(result.orderNotFound());
        }
    }

    @Test
    void mapiClassifiesFeeBalanceInsufficientAndHttp5xxWithoutLeakingKey() throws Exception {
        String secretKey = "ZPAY_SECRET_MUST_NOT_LEAK_777";
        ZPayConfig cfg = new ZPayConfig("https://zpayz.cn", "20220715225121", secretKey, "", "MAPI", false);
        PaymentRequest req = new PaymentRequest(
                ZPayGatewayAdapter.generatePaymentNo(),
                new BigDecimal("135.00"),
                "ChatGPT Plus",
                "ALIPAY",
                "https://shop.example.com/api/callbacks/zpay",
                "https://shop.example.com/api/callbacks/zpay/return",
                "127.0.0.1",
                "ORD_FEE_01");

        server = startServerWithAccept(
                "/mapi.php",
                200,
                "{\"code\":-1,\"msg\":\"商户手续费余额不足 key=" + secretKey + "\"}",
                new AtomicReference<>());
        ZPayGatewayAdapter adapter = new ZPayGatewayAdapter(
                cfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentGatewayException feeEx = assertThrows(PaymentGatewayException.class, () -> adapter.createPayment(req));
        assertEquals("ZPAY", feeEx.getProviderCode());
        assertEquals(PaymentGatewayException.ErrorCategory.INSUFFICIENT_FEE_BALANCE, feeEx.getCategory());
        assertFalse(feeEx.getMessage().contains(secretKey));
        assertFalse(feeEx.getSanitizedReason().contains(secretKey));

        server.stop(0);
        server = startServerWithAccept("/mapi.php", 502, "<html>502 Bad Gateway</html>", new AtomicReference<>());
        ZPayGatewayAdapter adapter5xx = new ZPayGatewayAdapter(
                cfg,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(2));
        PaymentGatewayException ex5xx = assertThrows(PaymentGatewayException.class, () -> adapter5xx.createPayment(req));
        assertEquals(PaymentGatewayException.ErrorCategory.TIMEOUT_OR_NETWORK, ex5xx.getCategory());
    }

    private static HttpServer startServerWithAccept(
            String path, int statusCode, String responseBody, AtomicReference<String> capturedAccept)
            throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext(path, exchange -> {
            capturedAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        httpServer.start();
        return httpServer;
    }

    private static HttpServer startServer(
            String path,
            int statusCode,
            long delayMillis,
            String responseBody,
            AtomicReference<String> capturedMethod,
            AtomicReference<String> capturedQuery,
            AtomicReference<String> capturedBody,
            AtomicInteger callCount)
            throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext(path, exchange -> {
            callCount.incrementAndGet();
            capturedMethod.set(exchange.getRequestMethod());
            capturedQuery.set(exchange.getRequestURI().getRawQuery());
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            // T-27 实测锁死：ZPay 4 个端点全部返回 text/html; charset=utf-8（而非 application/json）
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        httpServer.start();
        return httpServer;
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }
}
