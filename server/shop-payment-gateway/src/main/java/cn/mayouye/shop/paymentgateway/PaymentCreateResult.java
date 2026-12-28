package cn.mayouye.shop.paymentgateway;

import java.util.Map;

public record PaymentCreateResult(
        String paymentNo,
        String providerCode,
        String checkoutMode,
        String actionUrl,
        Map<String, String> formFields) {}
