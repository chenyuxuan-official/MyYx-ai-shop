package cn.mayouye.shop.infra.mail;

public interface MailSender {

    record MailMessage(
            Long orderId,
            String to,
            String templateCode,
            String subject,
            String body,
            String idempotencyKey) {
        public MailMessage(Long orderId, String to, String templateCode, String subject, String body) {
            this(orderId, to, templateCode, subject, body, null);
        }
    }

    record MailSendResult(boolean success, String providerMessageId, String errorMessage, boolean retryable,
                          boolean invalidRecipient) {
        public MailSendResult(boolean success, String providerMessageId, String errorMessage, boolean retryable) {
            this(success, providerMessageId, errorMessage, retryable, false);
        }
        public MailSendResult(boolean success, String providerMessageId, String errorMessage) {
            this(success, providerMessageId, errorMessage, !success);
        }
    }

    MailSendResult send(MailMessage message);
}
