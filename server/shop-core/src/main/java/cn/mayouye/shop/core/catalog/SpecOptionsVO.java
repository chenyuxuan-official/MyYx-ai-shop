package cn.mayouye.shop.core.catalog;

import java.util.List;

/**
 * 规格下单选项响应（严格对齐 API v0.3 第 5.1 节 GAP-04）。
 * 严禁暴露卡密底数、成本价、上游编码或渠道密钥。
 */
public record SpecOptionsVO(
        String specId,
        String brandId,
        String brandName,
        String specName,
        String description,
        String intro,
        String demoVideoUrl,
        String basePrice,
        boolean mustReadAck,
        String mustRead,
        List<FulfillmentOptionVO> fulfillmentMethods,
        List<PaymentOptionVO> paymentMethods) {

    public record RequiredFieldVO(
            String key,
            String label,
            boolean required,
            boolean secret,
            String placeholder) {}

    public record FulfillmentOptionVO(
            String methodId,
            String name,
            String type,
            String description,
            String priceDelta,
            String effectivePrice,
            boolean available,
            String stockStatus,
            Integer manualRemaining,
            boolean allowBackorder,
            List<RequiredFieldVO> requiredFields) {}

    public record PaymentOptionVO(
            String paymentMethodId,
            String name,
            String channelType,
            String subChannel,
            String description,
            String qrCodePublicUrl) {}
}
