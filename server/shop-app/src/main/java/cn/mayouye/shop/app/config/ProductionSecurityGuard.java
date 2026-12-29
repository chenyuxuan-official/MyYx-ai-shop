package cn.mayouye.shop.app.config;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Prevents the application from starting with development credentials outside dev/test. */
@Component
public class ProductionSecurityGuard {
    private static final Set<String> WEAK_MARKERS =
            Set.of(
                    "dev-placeholder",
                    "dev_placeholder",
                    "replace_me",
                    "changeme",
                    "example",
                    "0123456789abcdef",
                    "0000000000000000");

    private final Environment environment;

    public ProductionSecurityGuard(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void validateAtStartup() {
        if (isDevelopmentOrTestProfile()) {
            return;
        }
        validateProductionConfiguration();
    }

    void validateProductionConfiguration() {
        String masterKey = requiredLongSecret("shop.crypto.master-key");
        String hashPepper = requiredLongSecret("shop.crypto.hash-pepper");
        String cookieSecret = requiredLongSecret("shop.security.order-cookie-secret");
        if (masterKey.equals(hashPepper) || masterKey.equals(cookieSecret) || hashPepper.equals(cookieSecret)) {
            fail("security secrets must be mutually different");
        }

        requireExactlyFalse("shop.payment.mock-enabled");
        requireExactlyFalse("shop.demo-seed.enabled");
        requireExactlyTrue("shop.security.cookie.secure");
        requiredNonWeak("shop.payment.zpay.pid");
        requiredNonWeak("shop.payment.zpay.key");
    }

    private boolean isDevelopmentOrTestProfile() {
        String[] profiles = environment.getActiveProfiles();
        boolean hasDevOrTest = Arrays.stream(profiles).anyMatch(p -> p.equals("dev") || p.equals("test"));
        boolean hasProduction = Arrays.stream(profiles).anyMatch(p -> p.equals("prod") || p.equals("production"));
        return hasDevOrTest && !hasProduction;
    }

    private String requiredLongSecret(String property) {
        String value = requiredNonWeak(property);
        if (value.getBytes(StandardCharsets.UTF_8).length < 32) {
            fail(property + " must be at least 32 UTF-8 bytes");
        }
        return value;
    }

    private String requiredNonWeak(String property) {
        String value = environment.getProperty(property);
        if (value == null || value.isBlank()) {
            fail(property + " must be configured");
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        if (WEAK_MARKERS.stream().anyMatch(normalized::contains)) {
            fail(property + " contains a weak placeholder");
        }
        return value.trim();
    }

    private void requireExactlyFalse(String property) {
        if (!"false".equalsIgnoreCase(environment.getProperty(property))) {
            fail(property + " must be false");
        }
    }

    private void requireExactlyTrue(String property) {
        if (!"true".equalsIgnoreCase(environment.getProperty(property))) {
            fail(property + " must be true");
        }
    }

    private void fail(String message) {
        throw new IllegalStateException("Production security validation failed: " + message);
    }
}
