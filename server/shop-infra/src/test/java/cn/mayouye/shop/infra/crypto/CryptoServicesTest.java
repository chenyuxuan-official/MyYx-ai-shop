package cn.mayouye.shop.infra.crypto;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CryptoServicesTest {

    private static final byte[] TEST_MASTER_KEY =
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TEST_PEPPER =
            "test-hmac-pepper-secret-value-2026".getBytes(StandardCharsets.UTF_8);

    @Test
    void aesGcmRoundTripUsesRandomIvAndRejectsTampering() {
        AesGcmCryptoService crypto = new AesGcmCryptoService(TEST_MASTER_KEY, 1);
        byte[] first = crypto.encrypt("GPT-VOUCHER-ABCD-1234");
        byte[] second = crypto.encrypt("GPT-VOUCHER-ABCD-1234");

        assertFalse(Arrays.equals(first, second), "Random 12-byte IV must produce distinct ciphertexts");
        assertEquals("GPT-VOUCHER-ABCD-1234", crypto.decrypt(first));
        assertEquals("GPT-VOUCHER-ABCD-1234", crypto.decrypt(second));

        byte[] tampered = Arrays.copyOf(first, first.length);
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(IllegalStateException.class, () -> crypto.decrypt(tampered));
    }

    @Test
    void hmacBlindIndexIsDeterministic64HexChars() {
        HmacBlindIndexService blindIndex = new HmacBlindIndexService(TEST_PEPPER);
        String h1 = blindIndex.hashNormalizedCode("  CODE-XYZ-999  ");
        String h2 = blindIndex.hashNormalizedCode("CODE-XYZ-999");

        assertEquals(64, h1.length());
        assertEquals(h1, h2);
        assertTrue(h1.matches("[0-9a-f]{64}"));
    }
}
