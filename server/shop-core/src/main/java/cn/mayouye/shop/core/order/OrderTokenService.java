package cn.mayouye.shop.core.order;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 无状态 HMAC-SHA256 游客订单凭证服务（ADR-07 v2）：
 * 1. X-Order-Token：绑定单笔 orderNo，TTL 30 分钟；
 * 2. shop_order_ctx Cookie：最多滚动保留最近 5 笔 orderNo，TTL 72 小时。
 */
@Service
public class OrderTokenService {

    public static final long ACCESS_TOKEN_TTL_SECONDS = 30L * 60L;
    public static final long COOKIE_TTL_SECONDS = 72L * 3600L;
    public static final int MAX_COOKIE_ORDERS = 5;

    private final SecretKeySpec secretKeySpec;

    public OrderTokenService(
            @Value("${shop.security.order-cookie-secret}") String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("shop.security.order-cookie-secret must not be blank");
        }
        this.secretKeySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public String issueAccessToken(String orderNo) {
        long exp = Instant.now().plusSeconds(ACCESS_TOKEN_TTL_SECONDS).getEpochSecond();
        return signPayload("tok|" + orderNo + "|" + exp);
    }

    public Optional<String> verifyAccessToken(String token) {
        Optional<String> raw = verifySignedPayload(token);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        String[] parts = raw.get().split("\\|");
        if (parts.length != 3 || !"tok".equals(parts[0])) {
            return Optional.empty();
        }
        try {
            long exp = Long.parseLong(parts[2]);
            if (Instant.now().getEpochSecond() > exp) {
                return Optional.empty();
            }
            return Optional.of(parts[1]);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    public String issueCookieValue(List<String> existingOrderNos, List<String> newOrderNos) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (newOrderNos != null) {
            for (String no : newOrderNos) {
                if (no != null && !no.isBlank()) {
                    merged.add(no.trim());
                }
            }
        }
        if (existingOrderNos != null) {
            for (String no : existingOrderNos) {
                if (no != null && !no.isBlank()) {
                    merged.add(no.trim());
                }
            }
        }
        List<String> capped = new ArrayList<>();
        for (String no : merged) {
            if (capped.size() >= MAX_COOKIE_ORDERS) {
                break;
            }
            capped.add(no);
        }
        long exp = Instant.now().plusSeconds(COOKIE_TTL_SECONDS).getEpochSecond();
        return signPayload("ctx|" + String.join(",", capped) + "|" + exp);
    }

    public List<String> parseCookieOrderNos(String cookieValue) {
        Optional<String> raw = verifySignedPayload(cookieValue);
        if (raw.isEmpty()) {
            return List.of();
        }
        String[] parts = raw.get().split("\\|");
        if (parts.length != 3 || !"ctx".equals(parts[0])) {
            return List.of();
        }
        try {
            long exp = Long.parseLong(parts[2]);
            if (Instant.now().getEpochSecond() > exp) {
                return List.of();
            }
            if (parts[1].isBlank()) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (String item : parts[1].split(",")) {
                if (!item.isBlank()) {
                    result.add(item.trim());
                }
            }
            return result;
        } catch (NumberFormatException ex) {
            return List.of();
        }
    }

    private String signPayload(String plain) {
        String encoded = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        byte[] sig = hmac(encoded.getBytes(StandardCharsets.UTF_8));
        String encodedSig = Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        return encoded + "." + encodedSig;
    }

    private Optional<String> verifySignedPayload(String signed) {
        if (signed == null || signed.isBlank()) {
            return Optional.empty();
        }
        String[] parts = signed.split("\\.", 2);
        if (parts.length != 2) {
            return Optional.empty();
        }
        try {
            byte[] expected = hmac(parts[0].getBytes(StandardCharsets.UTF_8));
            byte[] actual = Base64.getUrlDecoder().decode(parts[1]);
            if (!MessageDigest.isEqual(expected, actual)) {
                return Optional.empty();
            }
            byte[] decoded = Base64.getUrlDecoder().decode(parts[0]);
            return Optional.of(new String(decoded, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secretKeySpec);
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 signing failed", ex);
        }
    }
}
