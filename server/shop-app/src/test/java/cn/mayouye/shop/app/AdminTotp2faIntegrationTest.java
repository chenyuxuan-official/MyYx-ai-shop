package cn.mayouye.shop.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminTotp2faIntegrationTest {

    private static final String USERNAME = "totp-special";
    private static final String PASSWORD = "StrongPass2026!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminAuthService auth;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RedisGuardService redisGuardService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void clean() {
        List<Long> existingIds = jdbc.queryForList("SELECT id FROM admin_user", Long.class);
        long currentStep = Instant.now().getEpochSecond() / 30L;
        for (Long id : existingIds) {
            clearAllTotpRedisKeys(id, currentStep);
        }
        jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
        jdbc.execute("DELETE FROM admin_totp_recovery_code");
        jdbc.execute("DELETE FROM audit_log");
        jdbc.execute("DELETE FROM admin_session");
        jdbc.execute("DELETE FROM admin_user");
        jdbc.execute("SET FOREIGN_KEY_CHECKS=1");
        auth.clearLoginGuardForTest(USERNAME, null);
    }

    @Test
    void lifecycleSetupEnableRevokesOtherSessionsAndDisableClearsDb() throws Exception {
        var user = auth.createAdminUser(USERNAME, PASSWORD, null);
        clearAllTotpRedisKeys(user.getId(), Instant.now().getEpochSecond() / 30L);

        String cookieA = loginExpectingOk();
        String cookieB = loginExpectingOk();

        mockMvc.perform(get("/api/admin/auth/totp/status").cookie(new Cookie("admin_session", cookieA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.remainingRecoveryCodes").value(0));

        // Wrong password rejected AND persisted as ADMIN_TOTP_PASSWORD_FAILED audit log (REQUIRES_NEW)
        mockMvc.perform(post("/api/admin/auth/totp/setup")
                        .cookie(new Cookie("admin_session", cookieA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"WrongPass!\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action='ADMIN_TOTP_PASSWORD_FAILED' AND admin_id=?",
                Integer.class, user.getId()) >= 1,
                "Failed password verification audit log must survive outer transaction rollback");

        // Setup returns Base32 secret and otpauth URI
        MvcResult setup = mockMvc.perform(post("/api/admin/auth/totp/setup")
                        .cookie(new Cookie("admin_session", cookieA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resetting").value(false))
                .andExpect(jsonPath("$.data.expiresInSeconds").value(600))
                .andReturn();
        JsonNode setupData = mapper.readTree(setup.getResponse().getContentAsString()).path("data");
        String secret = setupData.path("secret").asText();
        String otpauthUri = setupData.path("otpauthUri").asText();
        assertEquals(32, secret.length());
        assertTrue(otpauthUri.startsWith("otpauth://totp/"));
        assertTrue(otpauthUri.contains("secret=" + secret));

        // Wrong TOTP code fails enable
        mockMvc.perform(post("/api/admin/auth/totp/enable")
                        .cookie(new Cookie("admin_session", cookieA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));

        // Valid TOTP enables 2FA, returns 8 unique recovery codes, keeps session A, revokes session B
        String enableCode = AdminAuthService.generateTotpCode(secret, Instant.now().minusSeconds(30));
        MvcResult enableRes = mockMvc.perform(post("/api/admin/auth/totp/enable")
                        .cookie(new Cookie("admin_session", cookieA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + enableCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.admin.totpEnabled").value(true))
                .andExpect(jsonPath("$.data.admin.remainingRecoveryCodes").value(8))
                .andExpect(jsonPath("$.data.revokedOtherSessions").value(1))
                .andExpect(jsonPath("$.data.recoveryCodes.length()").value(8))
                .andReturn();
        List<String> recoveryCodes = extractStringList(
                mapper.readTree(enableRes.getResponse().getContentAsString()).path("data").path("recoveryCodes"));
        assertEquals(8, new HashSet<>(recoveryCodes).size());
        for (String rc : recoveryCodes) {
            assertTrue(rc.matches("[A-Z2-9]{4}-[A-Z2-9]{4}"), "Unexpected recovery code format: " + rc);
        }

        // Session A survives, Session B is revoked
        mockMvc.perform(get("/api/admin/auth/me").cookie(new Cookie("admin_session", cookieA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totpEnabled").value(true))
                .andExpect(jsonPath("$.data.remainingRecoveryCodes").value(8));
        mockMvc.perform(get("/api/admin/auth/me").cookie(new Cookie("admin_session", cookieB)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20003));

        // Disable using next step TOTP clears all nullable DB columns and recovery codes
        String disableCode = AdminAuthService.generateTotpCode(secret, Instant.now().plusSeconds(30));
        mockMvc.perform(post("/api/admin/auth/totp/disable")
                        .cookie(new Cookie("admin_session", cookieA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"code\":\"" + disableCode + "\"}"))
                .andExpect(status().isOk());

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_totp_recovery_code WHERE admin_id=?", Integer.class, user.getId()));
        Object[] cols = jdbc.queryForObject(
                "SELECT totp_enabled, totp_secret_ciphertext, totp_bound_at, totp_last_used_step FROM admin_user WHERE id=?",
                (rs, n) -> new Object[] {rs.getInt(1), rs.getObject(2), rs.getObject(3), rs.getObject(4)},
                user.getId());
        assertArrayEquals(new Object[] {0, null, null, null}, cols);
        assertNoSecretsInAuditLog(List.of(secret), recoveryCodes);
    }

    @Test
    void loginVerifyBlocksReplayAndConsumesRecoveryCodeAtomically() throws Exception {
        var user = auth.createAdminUser(USERNAME, PASSWORD, null);
        clearAllTotpRedisKeys(user.getId(), Instant.now().getEpochSecond() / 30L);

        String adminCookie = loginExpectingOk();
        SetupBundle bundle = setupAndEnable(adminCookie, Instant.now().minusSeconds(30));

        // Fresh login requires TOTP (403 / 20002)
        String pendingCookie1 = loginExpectingTotpRequired();
        mockMvc.perform(get("/api/admin/auth/me").cookie(new Cookie("admin_session", pendingCookie1)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20002));

        // Verify with current step TOTP succeeds
        String currentCode = AdminAuthService.generateTotpCode(bundle.secret(), Instant.now());
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingCookie1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + currentCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totpEnabled").value(true));
        mockMvc.perform(get("/api/admin/auth/me").cookie(new Cookie("admin_session", pendingCookie1)))
                .andExpect(status().isOk());

        // Replaying the exact same 6-digit TOTP code on a new login must be rejected AND audited
        String pendingCookie2 = loginExpectingTotpRequired();
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingCookie2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + currentCode + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action='ADMIN_TOTP_VERIFY_FAILED' AND admin_id=?",
                Integer.class, user.getId()) >= 1,
                "Failed TOTP verification audit log must persist via REQUIRES_NEW");

        // Replaying the already-used login TOTP code on sensitive management endpoints (disable / reset / recovery-codes/reset) must also be blocked
        mockMvc.perform(post("/api/admin/auth/totp/disable")
                        .cookie(new Cookie("admin_session", pendingCookie1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"code\":\"" + currentCode + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));
        mockMvc.perform(post("/api/admin/auth/totp/reset")
                        .cookie(new Cookie("admin_session", pendingCookie1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"currentCode\":\"" + currentCode + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));
        mockMvc.perform(post("/api/admin/auth/totp/recovery-codes/reset")
                        .cookie(new Cookie("admin_session", pendingCookie1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"currentCode\":\"" + currentCode + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));

        // Verify with one-time recovery code (lowercase & space normalization) succeeds once
        String rc0 = bundle.recoveryCodes().get(0);
        String messyRc0 = rc0.replace("-", " ").toLowerCase(Locale.ROOT);
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingCookie2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + messyRc0 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remainingRecoveryCodes").value(7));
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action='ADMIN_TOTP_RECOVERY_CODE_USED' AND admin_id=?",
                Integer.class, user.getId()) >= 1);

        // Reusing the same recovery code must fail
        String pendingCookie3 = loginExpectingTotpRequired();
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingCookie3))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + rc0 + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));

        assertNoSecretsInAuditLog(List.of(bundle.secret()), bundle.recoveryCodes());
    }

    @Test
    void recoveryResetRebindAndLockoutWorkWithoutLeakingSecrets() throws Exception {
        var user = auth.createAdminUser(USERNAME, PASSWORD, null);
        clearAllTotpRedisKeys(user.getId(), Instant.now().getEpochSecond() / 30L);

        String adminCookie = loginExpectingOk();
        SetupBundle first = setupAndEnable(adminCookie, Instant.now().minusSeconds(30));

        // Reset recovery codes invalidates old batch and issues 8 new codes
        String stepNowCode = AdminAuthService.generateTotpCode(first.secret(), Instant.now());
        MvcResult resetRcRes = mockMvc.perform(post("/api/admin/auth/totp/recovery-codes/reset")
                        .cookie(new Cookie("admin_session", adminCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"currentCode\":\"" + stepNowCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(8))
                .andReturn();
        List<String> secondCodes = extractStringList(
                mapper.readTree(resetRcRes.getResponse().getContentAsString()).path("data"));

        String pendingOldRc = loginExpectingTotpRequired();
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingOldRc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + first.recoveryCodes().get(0) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10004));

        // Rebind authenticator using current password + new recovery code
        MvcResult rebindSetup = mockMvc.perform(post("/api/admin/auth/totp/reset")
                        .cookie(new Cookie("admin_session", adminCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"currentCode\":\"" + secondCodes.get(0) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resetting").value(true))
                .andReturn();
        String newSecret = mapper.readTree(rebindSetup.getResponse().getContentAsString())
                .path("data").path("secret").asText();
        assertNotEquals(first.secret(), newSecret);

        String newEnableCode = AdminAuthService.generateTotpCode(newSecret, Instant.now().minusSeconds(30));
        MvcResult rebindEnable = mockMvc.perform(post("/api/admin/auth/totp/enable")
                        .cookie(new Cookie("admin_session", adminCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + newEnableCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.admin.remainingRecoveryCodes").value(8))
                .andReturn();
        List<String> thirdCodes = extractStringList(
                mapper.readTree(rebindEnable.getResponse().getContentAsString()).path("data").path("recoveryCodes"));

        // Old secret fails, lockout triggers on 5th consecutive failure (HTTP 429 / code 20004)
        String pendingLock = loginExpectingTotpRequired();
        for (int i = 1; i <= 4; i++) {
            mockMvc.perform(post("/api/admin/auth/totp/verify")
                            .cookie(new Cookie("admin_session", pendingLock))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"111111\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10004));
        }
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingLock))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"111111\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(20004));

        // Even a valid code is blocked while locked
        String validNewCode = AdminAuthService.generateTotpCode(newSecret, Instant.now().plusSeconds(30));
        mockMvc.perform(post("/api/admin/auth/totp/verify")
                        .cookie(new Cookie("admin_session", pendingLock))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + validNewCode + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(20004));

        List<String> allCodes = new ArrayList<>();
        allCodes.addAll(first.recoveryCodes());
        allCodes.addAll(secondCodes);
        allCodes.addAll(thirdCodes);
        assertNoSecretsInAuditLog(List.of(first.secret(), newSecret), allCodes);
    }

    private record SetupBundle(String secret, List<String> recoveryCodes) {}

    private SetupBundle setupAndEnable(String adminCookie, Instant codeAt) throws Exception {
        MvcResult setup = mockMvc.perform(post("/api/admin/auth/totp/setup")
                        .cookie(new Cookie("admin_session", adminCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String secret = mapper.readTree(setup.getResponse().getContentAsString()).path("data").path("secret").asText();
        String code = AdminAuthService.generateTotpCode(secret, codeAt);
        MvcResult enable = mockMvc.perform(post("/api/admin/auth/totp/enable")
                        .cookie(new Cookie("admin_session", adminCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        List<String> codes = extractStringList(
                mapper.readTree(enable.getResponse().getContentAsString()).path("data").path("recoveryCodes"));
        return new SetupBundle(secret, codes);
    }

    private String loginExpectingOk() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + USERNAME + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return extractCookie(result);
    }

    private String loginExpectingTotpRequired() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + USERNAME + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20002))
                .andExpect(jsonPath("$.data.totpRequired").value(true))
                .andReturn();
        return extractCookie(result);
    }

    private static String extractCookie(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookie);
        return setCookie.split("[=;]", 3)[1];
    }

    private static List<String> extractStringList(JsonNode arrayNode) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            out.add(n.asText());
        }
        return out;
    }

    private void assertNoSecretsInAuditLog(List<String> secrets, List<String> recoveryCodes) {
        List<String> details = jdbc.queryForList("SELECT detail_json FROM audit_log", String.class);
        assertFalse(details.isEmpty());
        String joined = String.join("\n", details);
        for (String s : secrets) {
            assertFalse(joined.contains(s), "Plaintext TOTP secret leaked into audit_log");
        }
        for (String rc : recoveryCodes) {
            assertFalse(joined.contains(rc), "Plaintext recovery code leaked into audit_log");
            assertFalse(joined.contains(rc.replace("-", "")), "Normalized recovery code leaked into audit_log");
        }
    }

    private void clearAllTotpRedisKeys(Long adminId, long currentStep) {
        auth.clearLoginGuardForTest(USERNAME, adminId);
        redisGuardService.deleteKey("admin:totp:setup:" + adminId);
        redisGuardService.deleteKey("admin:totp:password:" + adminId);
        redisGuardService.deleteKey("admin:totp:password:fail:" + adminId);
        for (long s = currentStep - 3; s <= currentStep + 3; s++) {
            redisGuardService.deleteKey("admin:totp:used:" + adminId + ":" + s);
        }
    }
}
