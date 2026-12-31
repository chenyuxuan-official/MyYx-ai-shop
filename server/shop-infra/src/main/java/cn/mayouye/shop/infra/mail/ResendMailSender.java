package cn.mayouye.shop.infra.mail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Resend REST API 真实发信适配器（通过 shop.mail.provider=resend 显式启用）。
 * 安全红线：严禁在任何日志或错误信息中输出 API Key、邮件正文（含卡密/验证码）或未脱敏邮箱。
 */
@Component
@ConditionalOnProperty(name = "shop.mail.provider", havingValue = "resend")
public class ResendMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(ResendMailSender.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Pattern EMAIL = Pattern.compile("(?i)([A-Z0-9._%+-]{1,64})@([A-Z0-9.-]+\\.[A-Z]{2,})");
    private static final Pattern API_KEY = Pattern.compile("re_[A-Za-z0-9_]+");

    private final HttpClient httpClient;
    private final String baseUrl;
    private final String apiKey;
    private final String fromAddress;
    private final Duration requestTimeout;

    @Autowired
    public ResendMailSender(
            @Value("${shop.mail.resend.base-url:https://api.resend.com}") String baseUrl,
            @Value("${shop.mail.resend.api-key:}") String apiKey,
            @Value("${shop.mail.resend.from:}") String fromAddress) {
        this(
                baseUrl == null || baseUrl.isBlank() ? "https://api.resend.com" : baseUrl,
                apiKey,
                fromAddress,
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(),
                REQUEST_TIMEOUT);
    }

    ResendMailSender(String baseUrl, String apiKey, String fromAddress, HttpClient httpClient, Duration requestTimeout) {
        this.httpClient = httpClient;
        this.baseUrl = trimTrailingSlash(baseUrl == null || baseUrl.isBlank() ? "https://api.resend.com" : baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.fromAddress = fromAddress == null ? "" : fromAddress.trim();
        this.requestTimeout = requestTimeout == null ? REQUEST_TIMEOUT : requestTimeout;
    }

    @Override
    public MailSendResult send(MailMessage message) {
        if (message == null || message.to() == null || message.to().isBlank()) {
            return new MailSendResult(false, "", "Recipient email is blank", false);
        }
        if (apiKey.isBlank() || fromAddress.isBlank()) {
            log.warn(
                    "[RESEND-MAIL] skipped due to incomplete config orderId={} template={} to={}",
                    message.orderId(),
                    message.templateCode(),
                    LogMockMailSender.maskEmail(message.to()));
            return new MailSendResult(false, "", "Resend mail configuration incomplete", false);
        }

        String maskedTo = LogMockMailSender.maskEmail(message.to());
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("from", fromAddress);
            payload.put("to", List.of(message.to().trim()));
            payload.put("subject", message.subject() == null ? "" : message.subject());
            String text = message.body() == null ? "" : message.body();
            payload.put("text", text);
            payload.put("html", "<p>" + escapeHtml(text).replace("\n", "<br>") + "</p>");
            String jsonBody = OBJECT_MAPPER.writeValueAsString(payload);

            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/emails"))
                    .timeout(requestTimeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json");
            if (message.idempotencyKey() != null && !message.idempotencyKey().isBlank()) {
                requestBuilder.header("Idempotency-Key", message.idempotencyKey().trim());
            }
            HttpRequest request = requestBuilder.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8)).build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                String messageId = extractMessageId(response.body());
                log.info(
                        "[RESEND-MAIL] sent messageId={} orderId={} template={} to={} status={}",
                        messageId,
                        message.orderId(),
                        message.templateCode(),
                        maskedTo,
                        status);
                return new MailSendResult(true, messageId, "");
            }

            String safeErr = extractSafeError(status, response.body(), apiKey);
            log.warn(
                    "[RESEND-MAIL] failed orderId={} template={} to={} status={} error={}",
                    message.orderId(),
                    message.templateCode(),
                    maskedTo,
                    status,
                    safeErr);
            boolean invalidRecipient = status == 422
                    || (status == 400 && response.body() != null && response.body().contains("validation_error"));
            return new MailSendResult(false, "", safeErr, !invalidRecipient && (status == 429 || status >= 500), invalidRecipient);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn(
                    "[RESEND-MAIL] interrupted orderId={} template={} to={}",
                    message.orderId(),
                    message.templateCode(),
                    maskedTo);
            return new MailSendResult(false, "", "Resend request interrupted", true);
        } catch (IOException ex) {
            log.warn(
                    "[RESEND-MAIL] network error orderId={} template={} to={} type={}",
                    message.orderId(),
                    message.templateCode(),
                    maskedTo,
                    ex.getClass().getSimpleName());
            return new MailSendResult(false, "", "Resend request error: " + ex.getClass().getSimpleName(), true);
        } catch (RuntimeException ex) {
            log.warn(
                    "[RESEND-MAIL] non-retryable runtime/config error orderId={} template={} to={} type={}",
                    message.orderId(),
                    message.templateCode(),
                    maskedTo,
                    ex.getClass().getSimpleName());
            return new MailSendResult(false, "", "Resend config/runtime error: " + ex.getClass().getSimpleName(), false);
        }
    }

    private static String extractMessageId(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "";
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(responseBody);
            return root.path("id").asText("");
        } catch (IOException ex) {
            return "";
        }
    }

    private static String extractSafeError(int status, String responseBody, String secretKey) {
        String detail = "";
        if (responseBody != null && !responseBody.isBlank()) {
            try {
                JsonNode root = OBJECT_MAPPER.readTree(responseBody);
                String name = root.path("name").asText("");
                String msg = root.path("message").asText("");
                detail = !name.isBlank() && !msg.isBlank()
                        ? name + ": " + msg
                        : (!msg.isBlank() ? msg : name);
            } catch (IOException ignored) {
                detail = "";
            }
        }
        String sanitizedDetail = redact(detail, secretKey);
        if (sanitizedDetail.length() > 160) {
            sanitizedDetail = sanitizedDetail.substring(0, 160);
        }
        return sanitizedDetail.isBlank() ? "Resend HTTP " + status : "Resend HTTP " + status + " (" + sanitizedDetail + ")";
    }

    private static String trimTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String redact(String value) {
        return redact(value, "");
    }

    static String redact(String value, String secretKey) {
        if (value == null) {
            return "";
        }
        String redacted = value;
        if (secretKey != null && secretKey.length() >= 4) {
            redacted = redacted.replace(secretKey, "***");
        }
        redacted = API_KEY.matcher(redacted).replaceAll("re_***");
        return EMAIL.matcher(redacted).replaceAll(m -> m.group(1).substring(0, 1) + "***@" + m.group(2));
    }
}
