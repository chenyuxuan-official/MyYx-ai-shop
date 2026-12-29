package cn.mayouye.shop.paymentgateway;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentQuery(
        String paymentNo,
        String channelTradeNo,
        boolean querySucceeded,
        boolean paid,
        BigDecimal paidAmount,
        Instant paidAtUtc,
        String rawMessage,
        boolean orderNotFound,
        boolean refunded) {
    public PaymentQuery(String paymentNo, String channelTradeNo, boolean querySucceeded, boolean paid,
            BigDecimal paidAmount, Instant paidAtUtc, String rawMessage) {
        this(paymentNo, channelTradeNo, querySucceeded, paid, paidAmount, paidAtUtc, rawMessage, false, false);
    }

    public PaymentQuery(String paymentNo, String channelTradeNo, boolean querySucceeded, boolean paid,
            BigDecimal paidAmount, Instant paidAtUtc, String rawMessage, boolean orderNotFound) {
        this(paymentNo, channelTradeNo, querySucceeded, paid, paidAmount, paidAtUtc, rawMessage, orderNotFound, false);
    }
}
