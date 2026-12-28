package cn.mayouye.shop.paymentgateway;

import java.math.BigDecimal;

public record PaymentRequest(
        String paymentNo,
        BigDecimal amount,
        String subject,
        String subChannel,
        String notifyUrl,
        String returnUrl,
        String clientIp,
        String extraParam) {}
