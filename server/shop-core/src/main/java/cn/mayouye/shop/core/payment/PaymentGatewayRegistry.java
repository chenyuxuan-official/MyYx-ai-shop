package cn.mayouye.shop.core.payment;

import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.paymentgateway.MockAggregatePaymentGateway;
import cn.mayouye.shop.paymentgateway.PaymentGatewayAdapter;
import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * 聚合支付适配器注册中心：核心业务通过 providerCode 解耦具体渠道实现。
 * 优先从 payment_method.config_ciphertext 解密加载 ZPay 配置（空或未配置时回退环境变量 ZPayConfig Bean），
 * 并支持管理后台保存网关配置后安全热刷新。
 */
@Component
public class PaymentGatewayRegistry {

    private static final Logger log = LoggerFactory.getLogger(PaymentGatewayRegistry.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final Map<String, PaymentGatewayAdapter> adapters = new ConcurrentHashMap<>();
    private final ZPayConfig fallbackZPayConfig;
    private final PaymentMethodMapper paymentMethodMapper;
    private final AesGcmCryptoService aesGcmCryptoService;
    private volatile ZPayGatewayAdapter zPayGatewayAdapter;
    private final MockAggregatePaymentGateway mockGateway;

    public PaymentGatewayRegistry(
            ZPayConfig zPayConfig,
            Environment env,
            PaymentMethodMapper paymentMethodMapper,
            AesGcmCryptoService aesGcmCryptoService) {
        this.fallbackZPayConfig = zPayConfig;
        this.paymentMethodMapper = paymentMethodMapper;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.zPayGatewayAdapter = new ZPayGatewayAdapter(zPayConfig);
        this.mockGateway = new MockAggregatePaymentGateway();
        register(this.zPayGatewayAdapter);
        if (env.acceptsProfiles(Profiles.of("(dev | test) & !prod & !production"))
                && env.getProperty("shop.payment.mock-enabled", Boolean.class, false)) {
            register(mockGateway);
        }
    }

    @PostConstruct
    void initFromDatabase() {
        try {
            refreshZPayFromDb();
        } catch (RuntimeException ex) {
            log.warn("Skipped initial DB ZPay config load, using env fallback: {}", ex.getClass().getSimpleName());
        }
    }

    public void refreshZPayFromDb() {
        if (paymentMethodMapper == null || aesGcmCryptoService == null) {
            return;
        }
        PaymentMethodEntity pm = paymentMethodMapper.selectOne(new LambdaQueryWrapper<PaymentMethodEntity>()
                .eq(PaymentMethodEntity::getProviderCode, "ZPAY")
                .last("LIMIT 1"));
        ZPayConfig resolved = resolveZPayConfig(pm).orElse(fallbackZPayConfig);
        ZPayGatewayAdapter updated = new ZPayGatewayAdapter(resolved);
        this.zPayGatewayAdapter = updated;
        register(updated);
    }

    private Optional<ZPayConfig> resolveZPayConfig(PaymentMethodEntity pm) {
        if (pm == null || pm.getConfigCiphertext() == null) {
            return Optional.empty();
        }
        String stored = pm.getConfigCiphertext().trim();
        if (stored.isEmpty() || "{}".equals(stored)) {
            return Optional.empty();
        }
        try {
            String json = stored.startsWith("ENC:")
                    ? aesGcmCryptoService.decrypt(Base64.getDecoder().decode(stored.substring(4)))
                    : stored;
            Map<String, Object> map = OBJECT_MAPPER.readValue(json, new TypeReference<>() {});
            String pid = str(map.get("pid"));
            String key = str(map.get("key"));
            if (pid.isBlank() || key.isBlank()) {
                return Optional.empty();
            }
            String baseUrl = str(map.get("gatewayBaseUrl"));
            if (baseUrl.isBlank()) {
                baseUrl = fallbackZPayConfig.gatewayBaseUrl();
            }
            String cid = str(map.get("cid"));
            String checkoutMode = str(map.get("checkoutMode"));
            if (checkoutMode.isBlank()) {
                checkoutMode = fallbackZPayConfig.checkoutMode();
            }
            boolean originalRefundEnabled = Boolean.TRUE.equals(map.get("originalRefundEnabled"))
                    || "true".equalsIgnoreCase(str(map.get("originalRefundEnabled")));
            return Optional.of(new ZPayConfig(baseUrl, pid, key, cid, checkoutMode, originalRefundEnabled));
        } catch (Exception ex) {
            log.warn("Failed to decode DB ZPay config, keeping fallback: {}", ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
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
