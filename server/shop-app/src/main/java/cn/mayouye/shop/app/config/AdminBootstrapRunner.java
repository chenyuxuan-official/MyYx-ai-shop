package cn.mayouye.shop.app.config;

import cn.mayouye.shop.core.admin.AdminAuthService;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 生产首次启动的安全管理员引导。仅在管理员表为空时执行一次。 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);
    private static final String[] WEAK_WORDS = {
        "password", "changeme", "change-me", "admin", "administrator", "default",
        "secret", "example", "test", "123456", "qwerty", "mayouye", "shop"
    };

    private final JdbcTemplate db;
    private final AdminAuthService adminAuthService;
    private final String username;
    private final String password;

    public AdminBootstrapRunner(
            JdbcTemplate db,
            AdminAuthService adminAuthService,
            @Value("${shop.bootstrap.admin-username:}") String username,
            @Value("${shop.bootstrap.admin-password:}") String password) {
        this.db = db;
        this.adminAuthService = adminAuthService;
        this.username = username;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM admin_user", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return;
        }
        if (!isStrongBootstrapPassword(password)) {
            log.warn("Bootstrap administrator was skipped because the configured password is weak or too short");
            return;
        }
        adminAuthService.createAdminUser(username.trim(), password, null);
        log.warn("Bootstrap administrator created. Remove SHOP_BOOTSTRAP_ADMIN_USERNAME and "
                + "SHOP_BOOTSTRAP_ADMIN_PASSWORD immediately, then bind TOTP.");
    }

    static boolean isStrongBootstrapPassword(String candidate) {
        if (candidate == null || candidate.length() < 12) {
            return false;
        }
        String normalized = candidate.toLowerCase(Locale.ROOT);
        for (String weakWord : WEAK_WORDS) {
            if (normalized.contains(weakWord)) {
                return false;
            }
        }
        return true;
    }
}
