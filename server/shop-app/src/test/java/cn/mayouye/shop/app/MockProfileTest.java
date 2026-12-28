package cn.mayouye.shop.app;

import static org.assertj.core.api.Assertions.assertThat;
import cn.mayouye.shop.app.config.DemoSeed;
import cn.mayouye.shop.app.controller.MockPaymentCallbackController;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MockProfileTest {
    @ParameterizedTest
    @CsvSource({"prod,true", "production,true", "'dev,prod',true", "dev,false", "test,false"})
    void mockAndSeedStayClosed(String profiles, boolean enabled) {
        new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=" + profiles, "shop.payment.mock-enabled=" + enabled,
                        "shop.demo-seed.enabled=true")
                .withUserConfiguration(MockPaymentCallbackController.class, DemoSeed.class)
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(MockPaymentCallbackController.class)
                        .doesNotHaveBean(DemoSeed.class));
    }
}
