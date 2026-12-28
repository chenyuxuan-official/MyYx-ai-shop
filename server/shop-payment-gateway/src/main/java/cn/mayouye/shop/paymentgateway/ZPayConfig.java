package cn.mayouye.shop.paymentgateway;

/**
 * ZPay 渠道运行配置（生产环境须从 payment_method.config_ciphertext 解密加载，严禁硬编码）。
 */
public record ZPayConfig(
        String gatewayBaseUrl,
        String pid,
        String key,
        String cid,
        String checkoutMode,
        boolean originalRefundEnabled) {

    public ZPayConfig {
        if (gatewayBaseUrl == null || !gatewayBaseUrl.startsWith("https://")) {
            throw new IllegalArgumentException("ZPay gatewayBaseUrl must start with https://");
        }
        if (pid == null || pid.isBlank()) {
            throw new IllegalArgumentException("ZPay pid must not be blank");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("ZPay key must not be blank");
        }
        if (checkoutMode == null || checkoutMode.isBlank()) {
            checkoutMode = "SUBMIT_POST";
        }
        gatewayBaseUrl = gatewayBaseUrl.endsWith("/")
                ? gatewayBaseUrl.substring(0, gatewayBaseUrl.length() - 1)
                : gatewayBaseUrl;
    }
}
