package cn.mayouye.shop.paymentgateway;

/** 受控的支付渠道异常，供订单服务映射为用户可理解的业务错误。 */
public class PaymentGatewayException extends IllegalStateException {
    public enum ErrorCategory { INSUFFICIENT_FEE_BALANCE, CHANNEL_REJECTED, TIMEOUT_OR_NETWORK, INVALID_RESPONSE, UNKNOWN }
    private final String providerCode;
    private final ErrorCategory category;
    private final String sanitizedReason;

    public PaymentGatewayException(String message) {
        this(message, null, "ZPAY", ErrorCategory.UNKNOWN, message);
    }

    public PaymentGatewayException(String message, Throwable cause) {
        this(message, cause, "ZPAY", ErrorCategory.UNKNOWN, message);
    }

    public PaymentGatewayException(String message, Throwable cause, String providerCode,
            ErrorCategory category, String sanitizedReason) {
        super(message, cause);
        this.providerCode = providerCode == null ? "" : providerCode;
        this.category = category == null ? ErrorCategory.UNKNOWN : category;
        this.sanitizedReason = sanitizedReason == null ? "" : sanitizedReason;
    }
    public String getProviderCode() { return providerCode; }
    public ErrorCategory getCategory() { return category; }
    public String getSanitizedReason() { return sanitizedReason; }
}
