package cn.mayouye.shop.infra.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 盲索引计算服务，用于卡密去重（active_code_hash）与管理员会话 Token 哈希。
 */
public final class HmacBlindIndexService {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private final SecretKeySpec pepperKey;

    public HmacBlindIndexService(byte[] pepper) {
        if (pepper == null || pepper.length < 16) {
            throw new IllegalArgumentException("HMAC pepper must be at least 16 bytes");
        }
        this.pepperKey = new SecretKeySpec(Arrays.copyOf(pepper, pepper.length), HMAC_SHA256);
    }

    public String hashNormalizedCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new IllegalArgumentException("Code must not be blank");
        }
        String normalized = rawCode.trim();
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(pepperKey);
            byte[] digest = mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 calculation failed", e);
        }
    }
}
