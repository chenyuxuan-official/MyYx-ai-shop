package cn.mayouye.shop.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ResendMailSenderTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendSuccessParsesProviderIdAndSendsBearerPayload() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = startStub(200, "{\"id\":\"re_msg_123456\"}", authHeader, requestBody);

        ResendMailSender sender = new ResendMailSender(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "TEST_MAIL_API_KEY_001",
                "noreply@example.com");

        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                101L,
                "buyer@example.com",
                "ORDER_DELIVERED",
                "【测试】卡密已发货",
                "卡密内容：DEMO-SECRET-CODE"));

        assertTrue(result.success());
        assertEquals("re_msg_123456", result.providerMessageId());
        assertEquals("", result.errorMessage());
        assertEquals("Bearer TEST_MAIL_API_KEY_001", authHeader.get());

        JsonNode json = OBJECT_MAPPER.readTree(requestBody.get());
        assertEquals("noreply@example.com", json.path("from").asText());
        assertEquals("buyer@example.com", json.path("to").get(0).asText());
        assertEquals("【测试】卡密已发货", json.path("subject").asText());
        assertEquals("卡密内容：DEMO-SECRET-CODE", json.path("text").asText());
    }

    @Test
    void sendFailureReturnsRedactedErrorWithoutLeakingKeyOrBody() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = startStub(
                403,
                "{\"statusCode\":403,\"message\":\"The domain is not verified\",\"name\":\"validation_error\"}",
                authHeader,
                requestBody);

        ResendMailSender sender = new ResendMailSender(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "TEST_MAIL_SECRET_KEY_999",
                "noreply@example.com");

        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                102L,
                "buyer@example.com",
                "EMAIL_VERIFY_CODE",
                "验证码",
                "一次性验证码：654321"));

        assertFalse(result.success());
        assertEquals("", result.providerMessageId());
        assertTrue(result.errorMessage().contains("403"));
        assertTrue(result.errorMessage().contains("validation_error"));
        assertFalse(result.errorMessage().contains("TEST_MAIL_SECRET_KEY_999"));
        assertFalse(result.errorMessage().contains("654321"));
    }

    @Test
    void incompleteConfigFailsGracefullyWithoutNetworkCall() {
        ResendMailSender sender = new ResendMailSender("http://127.0.0.1:1", "", "");
        MailSender.MailSendResult result = sender.send(new MailSender.MailMessage(
                103L, "buyer@example.com", "ORDER_DELIVERED", "主题", "正文"));

        assertFalse(result.success());
        assertEquals("Resend mail configuration incomplete", result.errorMessage());
    }

    private static HttpServer startStub(
            int statusCode,
            String responseJson,
            AtomicReference<String> capturedAuth,
            AtomicReference<String> capturedBody)
            throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/emails", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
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
