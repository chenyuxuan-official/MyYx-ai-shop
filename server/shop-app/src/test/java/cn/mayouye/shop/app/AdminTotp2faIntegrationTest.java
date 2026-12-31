package cn.mayouye.shop.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.admin.AdminAuthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminTotp2faIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired AdminAuthService auth;
    @Autowired JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void clean() {
        jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
        jdbc.execute("DELETE FROM admin_totp_recovery_code");
        jdbc.execute("DELETE FROM audit_log");
        jdbc.execute("DELETE FROM admin_session");
        jdbc.execute("DELETE FROM admin_user");
        jdbc.execute("SET FOREIGN_KEY_CHECKS=1");
        auth.clearLoginGuardForTest("totp-special", null);
    }

    @Test
    void lifecycleSetupEnableAndDisablePersistsAndClearsSecrets() throws Exception {
        var user = auth.createAdminUser("totp-special", "StrongPass2026!", null);
        String cookie = loginCookie();
        mockMvc.perform(get("/api/admin/auth/totp/status").cookie(new Cookie("admin_session", cookie)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false));
        var setup = mockMvc.perform(post("/api/admin/auth/totp/setup").cookie(new Cookie("admin_session", cookie))
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"StrongPass2026!\"}"))
                .andExpect(status().isOk()).andReturn();
        String secret = mapper.readTree(setup.getResponse().getContentAsString()).path("data").path("secret").asText();
        String code = AdminAuthService.generateTotpCode(secret, Instant.now());
        mockMvc.perform(post("/api/admin/auth/totp/enable").cookie(new Cookie("admin_session", cookie))
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.recoveryCodes.length()").value(8));
        mockMvc.perform(get("/api/admin/auth/me").cookie(new Cookie("admin_session", cookie)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totpEnabled").value(true));
        String disableCode = AdminAuthService.generateTotpCode(secret, Instant.now().plusSeconds(31));
        mockMvc.perform(post("/api/admin/auth/totp/disable").cookie(new Cookie("admin_session", cookie))
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"StrongPass2026!\",\"code\":\"" + disableCode + "\"}"))
                .andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM admin_totp_recovery_code WHERE admin_id=?", Integer.class, user.getId()));
        assertArrayEquals(new Object[] {null, null, null}, jdbc.queryForObject("SELECT totp_secret_ciphertext,totp_bound_at,totp_last_used_step FROM admin_user WHERE id=?", (rs, n) -> new Object[] {rs.getObject(1), rs.getObject(2), rs.getObject(3)}, user.getId()));
    }

    private String loginCookie() throws Exception {
        var result = mockMvc.perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"totp-special\",\"password\":\"StrongPass2026!\"}"))
                .andExpect(status().isOk()).andReturn();
        return result.getResponse().getHeader("Set-Cookie").split("[=;]", 3)[1];
    }
}
