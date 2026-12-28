package cn.mayouye.shop.infra.crypto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CryptoConfig {

    @Bean
    public AesGcmCryptoService aesGcmCryptoService(CryptoProperties properties) {
        byte[] raw = properties.masterKey() == null
                ? new byte[0]
                : properties.masterKey().getBytes(StandardCharsets.UTF_8);
        byte[] key32 = raw.length == 32 ? raw : sha256(raw);
        return new AesGcmCryptoService(key32, properties.keyVersion());
    }

    @Bean
    public HmacBlindIndexService hmacBlindIndexService(CryptoProperties properties) {
        byte[] pepper = properties.hashPepper() == null
                ? new byte[0]
                : properties.hashPepper().getBytes(StandardCharsets.UTF_8);
        return new HmacBlindIndexService(pepper);
    }

    private static byte[] sha256(byte[] input) {
        if (input.length == 0) {
            throw new IllegalArgumentException("APP_CRYPTO_MASTER_KEY must not be blank");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @ConfigurationProperties(prefix = "shop.crypto")
    public record CryptoProperties(String masterKey, int keyVersion, String hashPepper) {}
}
