package cn.mayouye.shop.app;

import static org.assertj.core.api.Assertions.assertThat;

import cn.mayouye.shop.app.config.ProductionSecurityGuard;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.mail.ResendMailSender;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProductionSecurityGuardTest {
    private static final String MASTER = "a".repeat(32);
    private static final String PEPPER = "b".repeat(32);
    private static final String COOKIE = "c".repeat(32);
    private static final String PID = "10001";
    private static final String VALID_GATEWAY_CRED = "test_only_zpay_signing_2026";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(ProductionSecurityGuard.class);

    @Test
    void noProfileFailsClosed() {
        assertFails("shop.crypto.master-key=");
    }

    @Test
    void productionProfilesFailClosedIncludingMixedDev() {
        assertFails("spring.profiles.active=prod", "shop.crypto.master-key=");
        assertFails("spring.profiles.active=production", "shop.crypto.master-key=");
        assertFails("spring.profiles.active=dev,prod", "shop.crypto.master-key=");
    }

    @Test
    void devAndTestProfilesAreAllowed() {
        assertPasses("spring.profiles.active=dev");
        assertPasses("spring.profiles.active=test");
        assertPasses("spring.profiles.active=dev,test");
    }

    @Test
    void shortOrWeakSecretsAreRejected() {
        assertFails("shop.crypto.master-key=short");
        assertFails("shop.crypto.hash-pepper=dev-placeholder-" + "x".repeat(32));
        assertFails("shop.security.order-cookie-secret=replace_me-" + "x".repeat(32));
    }

    @Test
    void reusedSecretsAreRejected() {
        assertFails("shop.crypto.hash-pepper=" + MASTER);
    }

    @Test
    void unsafeOperationalFlagsAreRejected() {
        assertFails("shop.payment.mock-enabled=true");
        assertFails("shop.demo-seed.enabled=true");
        assertFails("shop.security.cookie.secure=false");
    }

    @Test
    void missingOrWeakZpayCredentialsAreRejected() {
        assertFails("shop.payment.zpay.pid=");
        assertFails("shop.payment.zpay.key=example-production-key");
    }

    @Test
    void productionMailProviderAndResendConfigAreEnforced() {
        assertFails("shop.mail.provider=mock");
        assertFails("shop.mail.provider=");
        assertFails("shop.mail.resend.api-key=");
        assertFails("shop.mail.resend.api-key=REPLACE_ME_RESEND_API_KEY");
        assertFails("shop.mail.resend.from=");
        assertFails("shop.mail.resend.from=not-an-email");
        assertFails("shop.mail.resend.from=noreply@example.com");
        assertFails("shop.mail.resend.from=Shop <noreply@example.org>");
        assertPasses("shop.mail.resend.from=麻油夜宵AI小铺 <noreply@mayouye.cn>");
    }

    @Test
    void resendProviderStartsWithResendSenderAndWithoutMockSender() {
        new ApplicationContextRunner()
                .withUserConfiguration(ProductionSecurityGuard.class, ResendMailSender.class, LogMockMailSender.class)
                .withPropertyValues(baseProperties())
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(ResendMailSender.class);
                    assertThat(ctx).doesNotHaveBean(LogMockMailSender.class);
                });
    }

    @Test
    void validProductionConfigurationPasses() {
        assertPasses();
    }

    private void assertPasses(String... extra) {
        runner.withPropertyValues(baseProperties(extra)).run(ctx -> assertThat(ctx).hasNotFailed());
    }

    private void assertFails(String... extra) {
        runner.withPropertyValues(baseProperties(extra)).run(ctx -> {
            assertThat(ctx).hasFailed();
            Throwable root = ctx.getStartupFailure();
            while (root.getCause() != null) {
                root = root.getCause();
            }
            assertThat(root).isInstanceOf(IllegalStateException.class);
            assertThat(root).hasMessageContaining("Production security validation failed");
            assertThat(ctx.getStartupFailure()).hasMessageNotContaining(MASTER);
            assertThat(ctx.getStartupFailure()).hasMessageNotContaining("test_only_resend_cred_2026");
        });
    }

    private String[] baseProperties(String... extra) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("shop.crypto.master-key", MASTER);
        values.put("shop.crypto.hash-pepper", PEPPER);
        values.put("shop.security.order-cookie-secret", COOKIE);
        values.put("shop.payment.mock-enabled", "false");
        values.put("shop.demo-seed.enabled", "false");
        values.put("shop.security.cookie.secure", "true");
        values.put("shop.payment.zpay.pid", PID);
        values.put("shop.payment.zpay.key", VALID_GATEWAY_CRED);
        values.put("shop.mail.provider", "resend");
        values.put("shop.mail.resend.api-key", "test_only_resend_cred_2026");
        values.put("shop.mail.resend.from", "noreply@mayouye.cn");
        for (String property : extra) {
            int separator = property.indexOf('=');
            values.put(property.substring(0, separator), property.substring(separator + 1));
        }
        return values.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue()).toArray(String[]::new);
    }
}
