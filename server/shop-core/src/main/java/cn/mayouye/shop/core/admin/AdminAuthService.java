package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.persistence.entity.AdminSessionEntity;
import cn.mayouye.shop.infra.persistence.entity.AdminUserEntity;
import cn.mayouye.shop.infra.persistence.mapper.AdminSessionMapper;
import cn.mayouye.shop.infra.persistence.mapper.AdminUserMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理员认证与 MySQL 会话服务（ADR-02 / API v0.3 §6.1）：
 * 1. admin_session 唯一存 MySQL（仅存 sessionToken 的 SHA-256 哈希，不存 Redis 会话）；
 * 2. PBKDF2WithHmacSHA256 强哈希密码校验（拒绝明文回退）；
 * 3. RFC 6238 TOTP（Base32 密钥 AES-256-GCM 密文存库，±1 步长 30s 窗口）；
 * 4. Redis 登录/TOTP 连续失败 5 次锁定 15 分钟（20004）。
 */
@Service
public class AdminAuthService {

    public static final String SESSION_COOKIE_NAME = "admin_session";
    public static final long SESSION_TTL_SECONDS = 12 * 3600L;

    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int PBKDF2_KEY_BITS = 256;
    private static final int MAX_LOGIN_FAILURES = 5;
    private static final Duration LOGIN_LOCK_DURATION = Duration.ofMinutes(15);
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    public record AdminProfileVO(
            String id,
            String username,
            boolean totpEnabled,
            String status,
            Instant lastLoginAt,
            Instant createdAt) {}

    public record LoginOutcome(
            String rawSessionToken,
            boolean totpRequired,
            AdminProfileVO admin) {}

    public record AdminPrincipal(Long adminId, String username, Long sessionId) {}

    private final AdminUserMapper adminUserMapper;
    private final AdminSessionMapper adminSessionMapper;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final RedisGuardService redisGuardService;
    private final AdminAuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();

    public AdminAuthService(
            AdminUserMapper adminUserMapper,
            AdminSessionMapper adminSessionMapper,
            AesGcmCryptoService aesGcmCryptoService,
            RedisGuardService redisGuardService,
            AdminAuditService auditService) {
        this.adminUserMapper = adminUserMapper;
        this.adminSessionMapper = adminSessionMapper;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.redisGuardService = redisGuardService;
        this.auditService = auditService;
    }

    @Transactional
    public LoginOutcome login(String username, String password, String ip, String userAgent) {
        String normalizedUser = username == null ? "" : username.trim();
        if (normalizedUser.isBlank() || password == null || password.isBlank()) {
            throw new BusinessException(ErrorCode.ADMIN_BAD_CREDENTIALS);
        }
        String rateKey = normalizedUser.toLowerCase(Locale.ROOT);
        if (redisGuardService.getValue("admin:login:lock:" + rateKey) != null) {
            throw new BusinessException(ErrorCode.ADMIN_LOGIN_LOCKED);
        }

        AdminUserEntity user = adminUserMapper.selectOne(new LambdaQueryWrapper<AdminUserEntity>()
                .eq(AdminUserEntity::getUsername, normalizedUser)
                .last("LIMIT 1"));
        if (user == null
                || !"ACTIVE".equals(user.getStatus())
                || !verifyPasswordHash(password, user.getPasswordHash())) {
            long failures = redisGuardService.incrementWithTtl(
                    "admin:login:fail:" + rateKey, LOGIN_LOCK_DURATION);
            if (failures >= MAX_LOGIN_FAILURES) {
                redisGuardService.setValue("admin:login:lock:" + rateKey, "1", LOGIN_LOCK_DURATION);
                throw new BusinessException(ErrorCode.ADMIN_LOGIN_LOCKED);
            }
            throw new BusinessException(ErrorCode.ADMIN_BAD_CREDENTIALS);
        }

        redisGuardService.deleteKey("admin:login:fail:" + rateKey);
        redisGuardService.deleteKey("admin:login:lock:" + rateKey);

        boolean totpRequired = user.getTotpEnabled() != null && user.getTotpEnabled() == 1;
        Instant now = Instant.now();
        String rawToken = generateSessionToken();

        AdminSessionEntity session = new AdminSessionEntity();
        session.setSessionTokenHash(sha256Hex(rawToken));
        session.setAdminId(user.getId());
        session.setTotpVerified(totpRequired ? 0 : 1);
        session.setIp(truncate(ip, 64));
        session.setUserAgentSummary(truncate(userAgent, 255));
        session.setExpiresAt(now.plusSeconds(SESSION_TTL_SECONDS));
        session.setCreatedAt(now);
        session.setLastSeenAt(now);
        adminSessionMapper.insert(session);

        if (!totpRequired) {
            user.setLastLoginAt(now);
            user.setUpdatedAt(now);
            adminUserMapper.updateById(user);
            auditService.record(
                    user.getId(),
                    "ADMIN_LOGIN",
                    "ADMIN_SESSION",
                    String.valueOf(session.getId()),
                    Map.of("totpRequired", false),
                    ip);
        } else {
            auditService.record(
                    user.getId(),
                    "ADMIN_LOGIN_TOTP_PENDING",
                    "ADMIN_SESSION",
                    String.valueOf(session.getId()),
                    Map.of("totpRequired", true),
                    ip);
        }

        return new LoginOutcome(rawToken, totpRequired, toProfile(user));
    }

    @Transactional
    public AdminProfileVO verifyTotp(String rawSessionToken, String code, String ip) {
        if (rawSessionToken == null || rawSessionToken.isBlank()) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }
        String tokenHash = sha256Hex(rawSessionToken.trim());
        Instant now = Instant.now();
        AdminSessionEntity session = adminSessionMapper.selectOne(new LambdaQueryWrapper<AdminSessionEntity>()
                .eq(AdminSessionEntity::getSessionTokenHash, tokenHash)
                .isNull(AdminSessionEntity::getRevokedAt)
                .gt(AdminSessionEntity::getExpiresAt, now)
                .last("LIMIT 1"));
        if (session == null) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }

        AdminUserEntity user = adminUserMapper.selectById(session.getAdminId());
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }

        String lockKey = "admin:totp:lock:" + user.getId();
        if (redisGuardService.getValue(lockKey) != null) {
            throw new BusinessException(ErrorCode.ADMIN_LOGIN_LOCKED);
        }

        String base32Secret = decryptTotpSecret(user.getTotpSecretCiphertext());
        if (base32Secret == null || !verifyTotpCode(base32Secret, code, now)) {
            long failures = redisGuardService.incrementWithTtl(
                    "admin:totp:fail:" + user.getId(), LOGIN_LOCK_DURATION);
            if (failures >= MAX_LOGIN_FAILURES) {
                redisGuardService.setValue(lockKey, "1", LOGIN_LOCK_DURATION);
                throw new BusinessException(ErrorCode.ADMIN_LOGIN_LOCKED);
            }
            throw new BusinessException(ErrorCode.INVALID_VERIFY_CODE, "TOTP 验证码无效");
        }

        redisGuardService.deleteKey("admin:totp:fail:" + user.getId());
        redisGuardService.deleteKey(lockKey);

        session.setTotpVerified(1);
        session.setLastSeenAt(now);
        adminSessionMapper.updateById(session);

        user.setLastLoginAt(now);
        user.setUpdatedAt(now);
        adminUserMapper.updateById(user);

        auditService.record(
                user.getId(),
                "ADMIN_TOTP_VERIFIED",
                "ADMIN_SESSION",
                String.valueOf(session.getId()),
                Map.of("verified", true),
                ip);

        return toProfile(user);
    }

    public AdminPrincipal authenticate(String rawSessionToken) {
        if (rawSessionToken == null || rawSessionToken.isBlank()) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }
        String tokenHash = sha256Hex(rawSessionToken.trim());
        Instant now = Instant.now();
        AdminSessionEntity session = adminSessionMapper.selectOne(new LambdaQueryWrapper<AdminSessionEntity>()
                .eq(AdminSessionEntity::getSessionTokenHash, tokenHash)
                .isNull(AdminSessionEntity::getRevokedAt)
                .gt(AdminSessionEntity::getExpiresAt, now)
                .last("LIMIT 1"));
        if (session == null) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }
        if (session.getTotpVerified() == null || session.getTotpVerified() != 1) {
            throw new BusinessException(ErrorCode.ADMIN_TOTP_REQUIRED);
        }
        AdminUserEntity user = adminUserMapper.selectById(session.getAdminId());
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }
        adminSessionMapper.update(
                null,
                new LambdaUpdateWrapper<AdminSessionEntity>()
                        .eq(AdminSessionEntity::getId, session.getId())
                        .set(AdminSessionEntity::getLastSeenAt, now));
        return new AdminPrincipal(user.getId(), user.getUsername(), session.getId());
    }

    public AdminProfileVO me(Long adminId) {
        AdminUserEntity user = adminUserMapper.selectById(adminId);
        if (user == null) {
            throw new BusinessException(ErrorCode.ADMIN_SESSION_INVALID);
        }
        return toProfile(user);
    }

    @Transactional
    public void logout(String rawSessionToken, Long adminId, String ip) {
        if (rawSessionToken != null && !rawSessionToken.isBlank()) {
            String tokenHash = sha256Hex(rawSessionToken.trim());
            adminSessionMapper.update(
                    null,
                    new LambdaUpdateWrapper<AdminSessionEntity>()
                            .eq(AdminSessionEntity::getSessionTokenHash, tokenHash)
                            .isNull(AdminSessionEntity::getRevokedAt)
                            .set(AdminSessionEntity::getRevokedAt, Instant.now()));
        }
        auditService.record(adminId, "ADMIN_LOGOUT", "ADMIN_SESSION", "", Map.of(), ip);
    }

    @Transactional
    public int logoutAll(Long adminId, String ip) {
        int count = adminSessionMapper.update(
                null,
                new LambdaUpdateWrapper<AdminSessionEntity>()
                        .eq(AdminSessionEntity::getAdminId, adminId)
                        .isNull(AdminSessionEntity::getRevokedAt)
                        .set(AdminSessionEntity::getRevokedAt, Instant.now()));
        auditService.record(
                adminId,
                "ADMIN_LOGOUT_ALL",
                "ADMIN_USER",
                String.valueOf(adminId),
                Map.of("revokedSessions", count),
                ip);
        return count;
    }

    /** 创建或确保管理员存在（供 dev 演示种子与集成测试使用）。 */
    @Transactional
    public AdminUserEntity createAdminUser(String username, String rawPassword, String base32TotpSecret) {
        Instant now = Instant.now();
        AdminUserEntity existing = adminUserMapper.selectOne(new LambdaQueryWrapper<AdminUserEntity>()
                .eq(AdminUserEntity::getUsername, username.trim())
                .last("LIMIT 1"));
        if (existing != null) {
            return existing;
        }
        AdminUserEntity user = new AdminUserEntity();
        user.setUsername(username.trim());
        user.setPasswordHash(hashPassword(rawPassword));
        if (base32TotpSecret != null && !base32TotpSecret.isBlank()) {
            byte[] cipher = aesGcmCryptoService.encrypt(base32TotpSecret.trim().toUpperCase(Locale.ROOT));
            user.setTotpSecretCiphertext(Base64.getEncoder().encodeToString(cipher));
            user.setTotpKeyVersion((int) aesGcmCryptoService.keyVersion());
            user.setTotpEnabled(1);
        } else {
            user.setTotpSecretCiphertext(null);
            user.setTotpKeyVersion((int) aesGcmCryptoService.keyVersion());
            user.setTotpEnabled(0);
        }
        user.setStatus("ACTIVE");
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        adminUserMapper.insert(user);
        return user;
    }

    public void clearLoginGuardForTest(String username, Long adminId) {
        if (username != null) {
            String key = username.trim().toLowerCase(Locale.ROOT);
            redisGuardService.deleteKey("admin:login:fail:" + key);
            redisGuardService.deleteKey("admin:login:lock:" + key);
        }
        if (adminId != null) {
            redisGuardService.deleteKey("admin:totp:fail:" + adminId);
            redisGuardService.deleteKey("admin:totp:lock:" + adminId);
        }
    }

    public String hashPassword(String rawPassword) {
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword, salt, PBKDF2_ITERATIONS);
        return "pbkdf2$"
                + Base64.getEncoder().encodeToString(salt)
                + "$" + PBKDF2_ITERATIONS
                + "$" + Base64.getEncoder().encodeToString(derived);
    }

    public static boolean verifyPasswordHash(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null || !storedHash.startsWith("pbkdf2$")) {
            return false;
        }
        String[] parts = storedHash.split("\\$", 4);
        if (parts.length != 4) {
            return false;
        }
        try {
            byte[] salt = Base64.getDecoder().decode(parts[1]);
            int iterations = Integer.parseInt(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(rawPassword, salt, iterations);
            return MessageDigest.isEqual(actual, expected);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static String generateTotpCode(String base32Secret, Instant at) {
        byte[] key = decodeBase32(base32Secret);
        long step = at.getEpochSecond() / 30L;
        return computeHotp(key, step);
    }

    public static boolean verifyTotpCode(String base32Secret, String candidateCode, Instant now) {
        if (base32Secret == null || base32Secret.isBlank() || candidateCode == null) {
            return false;
        }
        String trimmed = candidateCode.trim();
        if (!trimmed.matches("\\d{6}")) {
            return false;
        }
        try {
            byte[] key = decodeBase32(base32Secret);
            long currentStep = now.getEpochSecond() / 30L;
            for (long offset = -1; offset <= 1; offset++) {
                String expected = computeHotp(key, currentStep + offset);
                if (MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.US_ASCII),
                        trimmed.getBytes(StandardCharsets.US_ASCII))) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private String decryptTotpSecret(String ciphertextB64) {
        if (ciphertextB64 == null || ciphertextB64.isBlank()) {
            return null;
        }
        try {
            return aesGcmCryptoService.decrypt(Base64.getDecoder().decode(ciphertextB64));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String computeHotp(byte[] key, long counter) {
        byte[] data = new byte[8];
        long value = counter;
        for (int i = 7; i >= 0; i--) {
            data[i] = (byte) (value & 0xFF);
            value >>>= 8;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(data);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return String.format("%06d", binary % 1_000_000);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA1 failed", ex);
        }
    }

    private static byte[] decodeBase32(String input) {
        String clean = input.replaceAll("[\\s=-]", "").toUpperCase(Locale.ROOT);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Empty Base32 secret");
        }
        byte[] out = new byte[(clean.length() * 5) / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int outPos = 0;
        for (int i = 0; i < clean.length(); i++) {
            int val = BASE32_ALPHABET.indexOf(clean.charAt(i));
            if (val < 0) {
                throw new IllegalArgumentException("Invalid Base32 char");
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out[outPos++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return out;
    }

    private static byte[] pbkdf2(String rawPassword, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, iterations, PBKDF2_KEY_BITS);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("PBKDF2 derivation failed", ex);
        }
    }

    private String generateSessionToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static AdminProfileVO toProfile(AdminUserEntity u) {
        return new AdminProfileVO(
                String.valueOf(u.getId()),
                u.getUsername(),
                u.getTotpEnabled() != null && u.getTotpEnabled() == 1,
                u.getStatus(),
                u.getLastLoginAt(),
                u.getCreatedAt());
    }
}
