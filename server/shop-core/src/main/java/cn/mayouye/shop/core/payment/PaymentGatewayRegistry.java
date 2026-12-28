package cn.mayouye.shop.core.payment;

import cn.mayouye.shop.paymentgateway.MockAggregatePaymentGateway;
import cn.mayouye.shop.paymentgateway.PaymentGatewayAdapter;
import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 聚合支付适配器注册中心：核心业务通过 providerCode 解耦具体渠道实现。
 */
@Component
public class PaymentGatewayRegistry {

    private final Map<String, PaymentGatewayAdapter> adapters = new ConcurrentHashMap<>();
    private final ZPayGatewayAdapter zPayGatewayAdapter;
    private final MockAggregatePaymentGateway mockGateway;

    public PaymentGatewayRegistry(ZPayConfig zPayConfig, Environment env) {
        this.zPayGatewayAdapter = new ZPayGatewayAdapter(zPayConfig);
        this.mockGateway = new MockAggregatePaymentGateway();
        register(zPayGatewayAdapter);
        if (env.acceptsProfiles(Profiles.of("(dev | test) & !prod & !production"))
                && env.getProperty("shop.payment.mock-enabled", Boolean.class, false)) {
            register(mockGateway);
        }
    }

    public void register(PaymentGatewayAdapter adapter) {
        adapters.put(adapter.providerCode().toUpperCase(Locale.ROOT), adapter);
    }

    public Optional<PaymentGatewayAdapter> find(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(adapters.get(providerCode.trim().toUpperCase(Locale.ROOT)));
    }

    public ZPayGatewayAdapter zpay() {
        return zPayGatewayAdapter;
    }

    public MockAggregatePaymentGateway mock() {
        return mockGateway;
    }
}
