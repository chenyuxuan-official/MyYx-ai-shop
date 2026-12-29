package cn.mayouye.shop.infra.outbox;

public class NonRetryableOutboxException extends RuntimeException {
    public NonRetryableOutboxException(String message) { super(message); }
}
