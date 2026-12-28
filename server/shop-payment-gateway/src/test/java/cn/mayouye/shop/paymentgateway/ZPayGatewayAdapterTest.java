package cn.mayouye.shop.paymentgateway;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ZPayGatewayAdapterTest {

    private static final ZPayConfig TEST_CONFIG =
            new ZPayConfig("https://zpayz.cn/", "20220715225121", "test-secret-key", "", "SUBMIT_POST", false);

    @Test
    void generatePaymentNoIs24DigitsNumeric() {
        String p1 = ZPayGatewayAdapter.generatePaymentNo();
        String p2 = ZPayGatewayAdapter.generatePaymentNo();
        assertTrue(p1.matches("^\\d{24}$"), "Expected 24 numeric digits, got: " + p1);
        assertNotEquals(p1, p2);
    }

    @Test
    void configRejectsNonHttpsGatewayUrl() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ZPayConfig("http://zpayz.cn", "1001", "secret", "", "SUBMIT_POST", false));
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
                  "trade_no": "202612280001",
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
        assertEquals(0, new BigDecimal("89.00").compareTo(ok.paidAmount()));
        assertEquals(Instant.parse("2026-12-28T08:00:00Z"), ok.paidAtUtc());

        String errJson = """
                {"code":"error","msg":"订单不存在"}
                """;
        PaymentQuery err = adapter.parseQueryResponse("202612280800001234567890", errJson);
        assertFalse(err.querySucceeded());
        assertFalse(err.paid());
        assertEquals("订单不存在", err.rawMessage());
    }

    @Test
    void redactSensitiveTextMasksKeyInUrlAndErrorMessage() {
        String raw = "GET https://zpayz.cn/api.php?act=order&pid=1001&key=SECRET_ABC_123&out_trade_no=1 failed";
        String redacted = ZPayGatewayAdapter.redactSensitiveText(raw);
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
}
