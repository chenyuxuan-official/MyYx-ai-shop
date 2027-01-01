package cn.mayouye.shop.infra.upstream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 通用 Dujiao-Next 协议适配器（含 Tab 1 HMAC-SHA256 采购/余额/同步接口与 Tab 3 站内直充代理）。
 * 安全护栏：
 * 1. 强制禁用 HTTP 重定向（Redirect.NEVER），防止 302 跳转绕过 SSRF 白名单；
 * 2. 生产默认仅允许 https 且解析 DNS 拒绝内网/回环/链路本地/组播地址；
 * 3. redeem 调用异常绝不携带请求体或底层堆栈，防止一次性 Session 凭证泄入日志。
 */
@Component
public class DujiaoNextProtocolClient {

    public static final int MAX_EXTENSION_BYTES = 20 * 1024 * 1024;

    public static class UpstreamTimeoutException extends RuntimeException {
        public UpstreamTimeoutException(String message) {
            super(message);
        }
    }

    public static class UpstreamTransportException extends RuntimeException {
        public UpstreamTransportException(String message) {
            super(message);
        }
    }

    public record BinaryDownloadResult(
            int statusCode,
            String contentType,
            String contentDisposition,
            byte[] body) {}

    private final HttpClient http;
    private final Duration readTimeout;
    private final boolean allowPrivateNetwork;

    @Autowired
    public DujiaoNextProtocolClient(
            @Value("${shop.upstream.allow-private-network:false}") boolean allowPrivateNetwork,
            @Value("${shop.upstream.connect-timeout-ms:5000}") long connectTimeoutMs,
            @Value("${shop.upstream.read-timeout-ms:15000}") long readTimeoutMs) {
        this(
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofMillis(Math.max(1000L, connectTimeoutMs)))
                        .build(),
                Duration.ofMillis(Math.max(1000L, readTimeoutMs)),
                allowPrivateNetwork);
    }

    public DujiaoNextProtocolClient() {
        this(
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(5))
                        .build(),
                Duration.ofSeconds(15),
                false);
    }

    public DujiaoNextProtocolClient(HttpClient http, Duration readTimeout, boolean allowPrivateNetwork) {
        this.http = http;
        this.readTimeout = readTimeout;
        this.allowPrivateNetwork = allowPrivateNetwork;
    }

    public boolean isAllowPrivateNetwork() {
        return allowPrivateNetwork;
    }

    public static String hmacSignature(String secret, String method, String pathname, long timestamp, String rawBody) {
        try {
            String bodyHash = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("MD5")
                            .digest((rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8)));
            String canonical = method.toUpperCase() + "\n" + pathname + "\n" + timestamp + "\n" + bodyHash;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("signature calculation failed");
        }
    }

    public HttpResponse<String> request(
            String baseUrl, String apiKey, String apiSecret, String method, String path, String rawBody) {
        validateBaseUrl(baseUrl, allowPrivateNetwork);
        long ts = Instant.now().getEpochSecond();
        String body = rawBody == null ? "" : rawBody;
        String normalizedPath = (path == null || path.isBlank()) ? "/" : (path.startsWith("/") ? path : "/" + path);
        String pathname = normalizedPath.split("\\?", 2)[0];
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(stripSlash(baseUrl) + normalizedPath))
                .timeout(readTimeout)
                .header("Dujiao-Next-Api-Key", apiKey == null ? "" : apiKey)
                .header("Dujiao-Next-Timestamp", Long.toString(ts))
                .header("Dujiao-Next-Signature", hmacSignature(apiSecret == null ? "" : apiSecret, method, pathname, ts, body))
                .header("Accept", "application/json");
        if ("GET".equalsIgnoreCase(method)) {
            b.GET();
        } else {
            b.header("Content-Type", "application/json")
                    .method(method.toUpperCase(), HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        try {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            throw new UpstreamTimeoutException("upstream request timed out");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamTimeoutException("upstream request interrupted");
        } catch (IOException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
            if (msg.contains("timed out") || msg.contains("timeout")) {
                throw new UpstreamTimeoutException("upstream request timed out");
            }
            throw new UpstreamTransportException("upstream transport error: " + ex.getClass().getSimpleName());
        } catch (Exception ex) {
            throw new UpstreamTransportException("upstream request failed: " + ex.getClass().getSimpleName());
        }
    }

    /**
     * 模式 A 站内直充代理转发（POST /api/reseller/open）。
     * 安全红线：严禁在异常或日志中回显 rawBody / session_json / apiSecret。
     */
    public HttpResponse<String> redeem(String baseUrl, String apiKey, String apiSecret, String rawBody) {
        validateBaseUrl(baseUrl, allowPrivateNetwork);
        HttpRequest req = HttpRequest.newBuilder(URI.create(stripSlash(baseUrl) + "/api/reseller/open"))
                .timeout(readTimeout)
                .header("X-Api-Key", apiKey == null ? "" : apiKey)
                .header("X-Api-Secret", apiSecret == null ? "" : apiSecret)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(rawBody == null ? "" : rawBody, StandardCharsets.UTF_8))
                .build();
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            throw new UpstreamTimeoutException("redeem upstream request timed out");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamTimeoutException("redeem upstream request interrupted");
        } catch (Exception ex) {
            throw new UpstreamTransportException("redeem upstream request failed");
        }
    }

    /**
     * 代理下载 Google One 浏览器扩展（严格白名单固定路径 + 禁用重定向 + 20MB 内存上限 + 仅返回安全下载头）。
     */
    public BinaryDownloadResult downloadGoogleExtension(String baseUrl, String apiKey, String apiSecret) {
        validateBaseUrl(baseUrl, allowPrivateNetwork);
        HttpRequest req = HttpRequest.newBuilder(URI.create(stripSlash(baseUrl) + "/api/redeem/google-extension"))
                .timeout(readTimeout)
                .header("X-Api-Key", apiKey == null ? "" : apiKey)
                .header("X-Api-Secret", apiSecret == null ? "" : apiSecret)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String contentType = response.headers().firstValue("Content-Type").orElse("application/octet-stream");
            String contentDisposition = response.headers()
                    .firstValue("Content-Disposition")
                    .orElse("attachment; filename=\"google-extension.zip\"");
            try (InputStream is = response.body()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_EXTENSION_BYTES) {
                        throw new UpstreamTransportException("extension payload exceeds 20MB limit");
                    }
                    out.write(buf, 0, n);
                }
                return new BinaryDownloadResult(status, contentType, contentDisposition, out.toByteArray());
            }
        } catch (UpstreamTransportException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new UpstreamTimeoutException("extension download timed out");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamTimeoutException("extension download interrupted");
        } catch (Exception ex) {
            throw new UpstreamTransportException("extension download failed");
        }
    }

    public static void validateBaseUrl(String baseUrl, boolean allowPrivateNetwork) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("upstream base URL is required");
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                throw new IllegalArgumentException("upstream URL must use http or https");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()
                    || uri.getUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("invalid upstream base URL");
            }
            if (!allowPrivateNetwork && !"https".equalsIgnoreCase(scheme)) {
                throw new IllegalArgumentException("upstream URL must use HTTPS");
            }
            if (!allowPrivateNetwork) {
                String lowerHost = uri.getHost().toLowerCase();
                if ("localhost".equals(lowerHost) || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")) {
                    throw new IllegalArgumentException("private upstream host is forbidden");
                }
                for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                    if (isForbiddenAddress(address)) {
                        throw new IllegalArgumentException("private upstream address is forbidden");
                    }
                }
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("upstream host cannot be resolved");
        }
    }

    private static boolean isForbiddenAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // Reject unspecified /8, RFC 6598 CGNAT /10, and IPv4 link-local /16 ranges
            if (b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127) || (b0 == 169 && b1 == 254)) {
                return true;
            }
        } else if (raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            // IPv6 Unique Local fc00::/7
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    private static String stripSlash(String value) {
        return value == null ? "" : value.trim().replaceAll("/+$", "");
    }
}
