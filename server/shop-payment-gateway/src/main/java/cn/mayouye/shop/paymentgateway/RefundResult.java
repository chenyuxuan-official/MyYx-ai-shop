package cn.mayouye.shop.paymentgateway;

public record RefundResult(
        String refundMode,
        String status,
        boolean gatewayCalled,
        String message) {}
