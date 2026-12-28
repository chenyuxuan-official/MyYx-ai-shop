package cn.mayouye.shop.paymentgateway;

import java.math.BigDecimal;

/**
 * 第三方聚合支付渠道统一抽象接口，核心业务严禁耦合具体渠道实现。
 */
public interface PaymentGatewayAdapter {

    String providerCode();

    PaymentCreateResult createPayment(PaymentRequest request);

    PaymentQuery query(String paymentNo);

    RefundResult refund(String paymentNo, BigDecimal expectedPaidAmount, BigDecimal refundAmount);
}
