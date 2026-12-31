package cn.mayouye.shop.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ResendMailSenderTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private HttpServer server;
    private Logger resendLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void attachLogAppender() {
        resendLogger = (Logger) LoggerFactory.getLogger(ResendMailSender.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        resendLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        if (resendLogger != null && logAppender != null) {
            resendLogger.detachAppender(logAppender);
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendSuccessParsesProviderIdSendsBearerAndIdempotencyHeaderAndEscapesHtml() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> idemHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = startStub(200, "{\"id\":\"re_msg_123456\"}", 0, authHeader, idemHeader, requestBody);

        String apiKey = "TEST_MAIL_API_KEY_001";
        String secretCode = "DEMO-SECRET-VOUCHER-8899";
        String recipient = "buyer.alpha@example.com";
        ResendMailSender sender = new ResendMailSender(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                apiKey,
                "noreply@mayouye.cn");

        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                101L,
                recipient,
                "ORDER_DELIVERED",
                "【测试】卡密已发货",
                "卡密内容：<script>" + secretCode + "</script>\n请勿泄露",
                "email-order-101-delivered"));

        assertTrue(result.success());
        assertFalse(result.retryable());
        assertEquals("re_msg_123456", result.providerMessageId());
        assertEquals("", result.errorMessage());
        assertEquals("Bearer " + apiKey, authHeader.get());
        assertEquals("email-order-101-delivered", idemHeader.get());

        JsonNode json = OBJECT_MAPPER.readTree(requestBody.get());
        assertEquals("noreply@mayouye.cn", json.path("from").asText());
        assertEquals(recipient, json.path("to").get(0).asText());
        assertEquals("【测试】卡密已发货", json.path("subject").asText());
        assertTrue(json.path("text").asText().contains(secretCode));
        String html = json.path("html").asText();
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("<br>"));
        assertFalse(html.contains("<script>"));

        assertLogsContainNone(apiKey, secretCode, recipient);
    }

    @Test
    void omitsIdempotencyKeyHeaderWhenAbsent() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> idemHeader = new AtomicReference<>("SENTINEL");
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = startStub(200, "{\"id\":\"re_msg_otp\"}", 0, authHeader, idemHeader, requestBody);

        String apiKey = "TEST_MAIL_OTP_KEY_001";
        String otp = "918273";
        String recipient = "otp-user@example.com";
        ResendMailSender sender = new ResendMailSender(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                apiKey,
                "noreply@mayouye.cn");

        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                null,
                recipient,
                "ORDER_RECOVERY_CODE",
                "找回验证码",
                "您的验证码：" + otp));

        assertTrue(result.success());
        assertNull(idemHeader.get(), "Idempotency-Key header must not be sent when blank/null");
        assertLogsContainNone(apiKey, otp, recipient);
    }

    @Test
    void rateLimit429AndServerError500AreMarkedRetryable() throws Exception {
        for (int status : new int[] {429, 500}) {
            if (server != null) {
                server.stop(0);
            }
            AtomicReference<String> authHeader = new AtomicReference<>();
            AtomicReference<String> idemHeader = new AtomicReference<>();
            AtomicReference<String> requestBody = new AtomicReference<>();
            server = startStub(
                    status,
                    "{\"statusCode\":" + status + ",\"name\":\"rate_limit_or_server\",\"message\":\"Try again later\"}",
                    0,
                    authHeader,
                    idemHeader,
                    requestBody);

            ResendMailSender sender = new ResendMailSender(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "re_retry_key_12345",
                    "noreply@mayouye.cn");

            MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                    104L, "retry.user@example.com", "ORDER_DELIVERED", "主题", "VOUCHER-RETRY-999"));

            assertFalse(result.success());
            assertTrue(result.retryable(), "HTTP " + status + " must be retryable");
            assertTrue(result.errorMessage().contains(String.valueOf(status)));
            assertLogsContainNone("re_retry_key_12345", "VOUCHER-RETRY-999", "retry.user@example.com");
        }
    }

    @Test
    void clientErrors400And422AreNonRetryableAndRedactEchoedSecretsAndEmails() throws Exception {
        for (int status : new int[] {400, 422}) {
            if (server != null) {
                server.stop(0);
            }
            AtomicReference<String> authHeader = new AtomicReference<>();
            AtomicReference<String> idemHeader = new AtomicReference<>();
            AtomicReference<String> requestBody = new AtomicReference<>();
            String apiKey = "CUSTOM_NON_PREFIX_SECRET_KEY_999";
            String recipient = "invalid-buyer@example.com";
            String otp = "654321";
            server = startStub(
                    status,
                    "{\"statusCode\":" + status
                            + ",\"name\":\"validation_error\",\"message\":\"Invalid recipient "
                            + recipient + " for key " + apiKey + " and re_echoed_999\"}",
                    0,
                    authHeader,
                    idemHeader,
                    requestBody);

            ResendMailSender sender = new ResendMailSender(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    apiKey,
                    "noreply@mayouye.cn");

            MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                    102L,
                    recipient,
                    "EMAIL_VERIFY_CODE",
                    "验证码",
                    "一次性验证码：" + otp));

            assertFalse(result.success());
            assertFalse(result.retryable(), "HTTP " + status + " must be non-retryable");
            assertTrue(result.invalidRecipient(), "HTTP " + status + " validation_error must mark invalid recipient");
            assertEquals("", result.providerMessageId());
            assertTrue(result.errorMessage().contains(String.valueOf(status)));
            assertTrue(result.errorMessage().contains("validation_error"));
            assertFalse(result.errorMessage().contains(apiKey));
            assertFalse(result.errorMessage().contains("re_echoed_999"));
            assertFalse(result.errorMessage().contains(recipient));
            assertFalse(result.errorMessage().contains(otp));
            assertLogsContainNone(apiKey, "re_echoed_999", recipient, otp);
        }
    }

    @Test
    void requestTimeoutReturnsRetryableFailureWithoutLeakingSecrets() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> idemHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = startStub(200, "{\"id\":\"re_late\"}", 350, authHeader, idemHeader, requestBody);

        String apiKey = "TEST_MAIL_TIMEOUT_KEY_777";
        String secretCode = "TIMEOUT-VOUCHER-SECRET";
        String recipient = "timeout-user@example.com";
        ResendMailSender sender = new ResendMailSender(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                apiKey,
                "noreply@mayouye.cn",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(80));

        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                105L, recipient, "ORDER_DELIVERED", "主题", secretCode, "idem-timeout-105"));

        assertFalse(result.success());
        assertTrue(result.retryable(), "Request timeout must be retryable");
        assertTrue(result.errorMessage().contains("Timeout"));
        assertLogsContainNone(apiKey, secretCode, recipient);
    }

    @Test
    void incompleteConfigAndBlankRecipientFailNonRetryableWithoutNetworkCall() {
        ResendMailSender sender = new ResendMailSender("http://127.0.0.1:1", "", "");
        MailSender.MailSendResult configErr = sender.send(new MailSender.MailMessage(
                103L, "buyer@example.com", "ORDER_DELIVERED", "主题", "SECRET-VOUCHER"));

        assertFalse(configErr.success());
        assertFalse(configErr.retryable());
        assertEquals("Resend mail configuration incomplete", configErr.errorMessage());

        MailSender.MailSendResult blankTo = sender.send(new MailSender.MailMessage(
                103L, "  ", "ORDER_DELIVERED", "主题", "SECRET-VOUCHER"));
        assertFalse(blankTo.success());
        assertFalse(blankTo.retryable());
        assertEquals("Recipient email is blank", blankTo.errorMessage());

        // 非法 baseUrl 等配置类 RuntimeException 必须归类为不可重试（避免 Outbox 无限退避重试）
        ResendMailSender invalidUrlSender = new ResendMailSender(
                "ht tp://invalid base url", "TEST_INVALID_URL_KEY", "noreply@mayouye.cn");
        MailSender.MailSendResult badUrl = invalidUrlSender.send(new MailSender.MailMessage(
                106L, "buyer@example.com", "ORDER_DELIVERED", "主题", "SECRET-VOUCHER"));
        assertFalse(badUrl.success());
        assertFalse(badUrl.retryable());
        assertTrue(badUrl.errorMessage().contains("IllegalArgumentException"));

        assertLogsContainNone("SECRET-VOUCHER", "TEST_INVALID_URL_KEY", "buyer@example.com");
    }

    private void assertLogsContainNone(String... forbiddenSecrets) {
        String allLogs = logAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        for (String secret : forbiddenSecrets) {
            assertFalse(allLogs.contains(secret), "Log output must never contain sensitive text: " + secret);
        }
    }

    private static HttpServer startStub(
            int statusCode,
            String responseJson,
            long delayMillis,
            AtomicReference<String> capturedAuth,
            AtomicReference<String> capturedIdemKey,
            AtomicReference<String> capturedBody)
            throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/emails", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedIdemKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        httpServer.start();
        return httpServer;
    }
}
