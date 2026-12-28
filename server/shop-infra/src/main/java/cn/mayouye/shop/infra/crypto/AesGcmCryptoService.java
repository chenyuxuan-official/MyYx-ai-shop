package cn.mayouye.shop.infra.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM 加解密工具（随机 12 字节 IV + 128 位认证标签）。
 * 用于卡密密文、支付渠道加密配置与人工代充敏感字段。
 */
public final class AesGcmCryptoService {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec keySpec;
    private final byte keyVersion;
    private final SecureRandom secureRandom = new SecureRandom();

    public AesGcmCryptoService(byte[] masterKey, int keyVersion) {
        if (masterKey == null || masterKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("AES-256 master key must be exactly 32 bytes");
        }
        if (keyVersion < 1 || keyVersion > 127) {
            throw new IllegalArgumentException("keyVersion must be in range [1, 127]");
        }
        this.keySpec = new SecretKeySpec(Arrays.copyOf(masterKey, KEY_BYTES), "AES");
        this.keyVersion = (byte) keyVersion;
    }

    public byte keyVersion() {
        return keyVersion;
    }

    public byte[] encrypt(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext must not be null");
        }
        byte[] iv = new byte[IV_BYTES];
        secureRandom.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(IV_BYTES + cipherBytes.length);
            buffer.put(iv);
            buffer.put(cipherBytes);
            return buffer.array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM encryption failed", e);
        }
    }

    public String decrypt(byte[] payload) {
        if (payload == null || payload.length <= IV_BYTES + 16) {
            throw new IllegalArgumentException("Invalid AES-GCM ciphertext payload");
        }
        byte[] iv = Arrays.copyOfRange(payload, 0, IV_BYTES);
        byte[] cipherBytes = Arrays.copyOfRange(payload, IV_BYTES, payload.length);
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plainBytes = cipher.doFinal(cipherBytes);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM decryption or authentication failed", e);
        }
    }
}
