package cn.mayouye.shop.infra.mail;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * M1 本地脱敏 Mock 邮件发送器（默认启用；当 shop.mail.provider=resend 时切换 ResendMailSender）。
 * 严禁在日志或内存审计记录中输出邮件正文、明文卡密或邮箱验证码。
 */
@Component
@ConditionalOnProperty(name = "shop.mail.provider", havingValue = "mock", matchIfMissing = true)
public class LogMockMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(LogMockMailSender.class);

    public record RedactedMailRecord(
            String providerMessageId,
            Long orderId,
            String maskedRecipient,
            String templateCode,
            String subject,
            int bodyLength,
            Instant sentAt) {}

    private final CopyOnWriteArrayList<RedactedMailRecord> records = new CopyOnWriteArrayList<>();

    @Override
    public MailSendResult send(MailMessage message) {
        String providerMessageId = "mock-mail-" + UUID.randomUUID();
        String masked = maskEmail(message.to());
        int bodyLen = message.body() == null ? 0 : message.body().length();
        // 安全红线：严禁打印 message.body()（内含解密卡密或验证码）
        log.info(
                "[MOCK-MAIL] sent messageId={} orderId={} template={} to={} subject={} bodyLen={}",
                providerMessageId,
                message.orderId(),
                message.templateCode(),
                masked,
                message.subject(),
                bodyLen);
        records.add(new RedactedMailRecord(
                providerMessageId,
                message.orderId(),
                masked,
                message.templateCode(),
                message.subject(),
                bodyLen,
                Instant.now()));
        return new MailSendResult(true, providerMessageId, "");
    }

    public List<RedactedMailRecord> recentRedactedRecords() {
        return List.copyOf(records);
    }

    public void clearRecords() {
        records.clear();
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = email.substring(0, at);
        String prefix = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
        return prefix + "***" + email.substring(at);
    }
}
