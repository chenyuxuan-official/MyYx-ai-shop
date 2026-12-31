package cn.mayouye.shop.paymentgateway;

/** 受控的支付渠道异常，供订单服务映射为用户可理解的业务错误。 */
public class PaymentGatewayException extends IllegalStateException {
    public PaymentGatewayException(String message) {
        super(message);
    }

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}
