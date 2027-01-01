package cn.mayouye.shop.infra.upstream;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class DujiaoNextProtocolClientTest {

    @Test
    void hmacSignatureShouldMatchDujiaoNextCanonicalFormula() throws Exception {
        String secret = "test_secret_placeholder_01";
        String method = "post";
        String pathname = "/api/v1/upstream/orders";
        long timestamp = 1798765432L;
        String rawBody = "{\"sku_id\":\"sku-1\",\"quantity\":1}";

        String actual = DujiaoNextProtocolClient.hmacSignature(secret, method, pathname, timestamp, rawBody);

        String md5 = HexFormat.of()
                .formatHex(MessageDigest.getInstance("MD5").digest(rawBody.getBytes(StandardCharsets.UTF_8)));
        String canonical = "POST\n/api/v1/upstream/orders\n1798765432\n" + md5;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));

        assertEquals(expected, actual);
        assertEquals(64, actual.length());
    }

    @Test
    void validateBaseUrlShouldBlockSsrfAndPlainHttpInProductionMode() {
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("http://upstream.example.com", false));
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("https://127.0.0.1:8443", false));
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("https://localhost:8443", false));
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("https://169.254.169.254", false));
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("https://" + "user" + ":" + "pass" + "@upstream.example.com", false));
        assertThrows(IllegalArgumentException.class,
                () -> DujiaoNextProtocolClient.validateBaseUrl("https://upstream.example.com?a=1", false));
    }

    @Test
    void requestShouldStripQueryStringWhenSigningAndNeverFollowRedirects() throws Exception {
        AtomicReference<String> capturedSig = new AtomicReference<>();
        AtomicReference<String> capturedTs = new AtomicReference<>();
        AtomicReference<String> capturedKey = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/upstream/products", ex -> {
            capturedKey.set(ex.getRequestHeaders().getFirst("Dujiao-Next-Api-Key"));
            capturedTs.set(ex.getRequestHeaders().getFirst("Dujiao-Next-Timestamp"));
            capturedSig.set(ex.getRequestHeaders().getFirst("Dujiao-Next-Signature"));
            byte[] out = "{\"ok\":true,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.createContext("/api/redeem/google-extension", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.1:1/forbidden");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            DujiaoNextProtocolClient client = new DujiaoNextProtocolClient(true, 2000, 3000);
            String apiKey = "mock_api_key_01";
            String apiSecret = "mock_api_secret_01";

            HttpResponse<String> resp = client.request(
                    baseUrl, apiKey, apiSecret, "GET", "/api/v1/upstream/products?page=1&page_size=50", "");
            assertEquals(200, resp.statusCode());
            assertEquals(apiKey, capturedKey.get());
            long ts = Long.parseLong(capturedTs.get());
            String expectedSig = DujiaoNextProtocolClient.hmacSignature(
                    apiSecret, "GET", "/api/v1/upstream/products", ts, "");
            assertEquals(expectedSig, capturedSig.get());

            // 禁用重定向：302 直接返回 302，绝不跟随跳转到目标 Location
            DujiaoNextProtocolClient.BinaryDownloadResult dl = client.downloadGoogleExtension(baseUrl, apiKey, apiSecret);
            assertEquals(302, dl.statusCode());
        } finally {
            server.stop(0);
        }
    }
}
