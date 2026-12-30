package cn.mayouye.shop.app;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.mayouye.shop.app.config.AdminBootstrapRunner;
import cn.mayouye.shop.core.admin.AdminAuthService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

class AdminBootstrapRunnerTest {
    private final JdbcTemplate db = org.mockito.Mockito.mock(JdbcTemplate.class);
    private final AdminAuthService auth = org.mockito.Mockito.mock(AdminAuthService.class);

    @Test
    void emptyDatabaseCreatesConfiguredAdmin() {
        when(db.queryForObject("SELECT COUNT(*) FROM admin_user", Integer.class)).thenReturn(0);
        new AdminBootstrapRunner(db, auth, "first-admin", "SafeBootstrapPass2026!")
                .run(new DefaultApplicationArguments());
        verify(auth).createAdminUser("first-admin", "SafeBootstrapPass2026!", null);
    }

    @Test
    void nonEmptyDatabaseSkipsBootstrapIdempotently() {
        when(db.queryForObject("SELECT COUNT(*) FROM admin_user", Integer.class)).thenReturn(1);
        new AdminBootstrapRunner(db, auth, "first-admin", "SafeBootstrapPass2026!")
                .run(new DefaultApplicationArguments());
        verify(auth, never())
                .createAdminUser(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    @Test
    void weakOrShortPasswordIsRejected() {
        when(db.queryForObject("SELECT COUNT(*) FROM admin_user", Integer.class)).thenReturn(0);
        new AdminBootstrapRunner(db, auth, "first-admin", "password123")
                .run(new DefaultApplicationArguments());
        verify(auth, never())
                .createAdminUser(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    @Test
    void missingConfigurationSilentlySkips() {
        when(db.queryForObject("SELECT COUNT(*) FROM admin_user", Integer.class)).thenReturn(0);
        new AdminBootstrapRunner(db, auth, "", "")
                .run(new DefaultApplicationArguments());
        verify(auth, never())
                .createAdminUser(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }
}
