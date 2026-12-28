package cn.mayouye.shop.paymentgateway;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 开发与集成测试期模拟聚合支付网关（生产环境禁用）。
 */
public final class MockAggregatePaymentGateway implements PaymentGatewayAdapter {

    private final ConcurrentHashMap<String, PaymentQuery> payments = new ConcurrentHashMap<>();

    @Override
    public String providerCode() {
        return "MOCK";
    }

    @Override
    public PaymentCreateResult createPayment(PaymentRequest request) {
        if (request.paymentNo() == null || !request.paymentNo().matches("\\d{24}")) {
            throw new IllegalArgumentException("payment_no must be 24 numeric digits");
        }
        payments.put(
                request.paymentNo(),
                new PaymentQuery(request.paymentNo(), null, true, false, null, null, "UNPAID"));
        return new PaymentCreateResult(
                request.paymentNo(),
                providerCode(),
                "MOCK_REDIRECT",
                "/orders/" + request.extraParam() + "?mockPay=1",
                Map.of());
    }

    @Override
    public PaymentQuery query(String paymentNo) {
        return payments.getOrDefault(
                paymentNo,
                new PaymentQuery(paymentNo, null, false, false, null, null, "ORDER_NOT_FOUND"));
    }

    @Override
    public RefundResult refund(String paymentNo, BigDecimal expectedPaidAmount, BigDecimal refundAmount) {
        if (expectedPaidAmount == null || refundAmount == null
                || expectedPaidAmount.compareTo(refundAmount) != 0) {
            throw new IllegalArgumentException("Only full refund is supported in v1");
        }
        return new RefundResult("OFFLINE_RECORD", "PENDING_MANUAL", false, "Mock gateway downgrade");
    }

    public void markPaid(String paymentNo, String channelTradeNo, BigDecimal paidAmount) {
        payments.put(
                paymentNo,
                new PaymentQuery(
                        paymentNo, channelTradeNo, true, true, paidAmount, Instant.now(), "PAID"));
    }
}
