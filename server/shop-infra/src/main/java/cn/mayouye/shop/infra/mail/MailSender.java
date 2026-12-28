package cn.mayouye.shop.infra.mail;

public interface MailSender {

    record MailMessage(
            Long orderId,
            String to,
            String templateCode,
            String subject,
            String body) {}

    record MailSendResult(boolean success, String providerMessageId, String errorMessage) {}

    MailSendResult send(MailMessage message);
}
