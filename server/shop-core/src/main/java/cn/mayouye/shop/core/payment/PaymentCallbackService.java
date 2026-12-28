package cn.mayouye.shop.core.payment;

import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.infra.persistence.entity.PaymentCallbackLogEntity;
import cn.mayouye.shop.infra.persistence.mapper.PaymentCallbackLogMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * ZPay 异步回调校验与审计日志服务（全部基于真实 MySQL 持久层，零内存假桥接）。
 */
@Service
public class PaymentCallbackService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final PaymentConfirmService paymentConfirmService;
    private final OrderService orderService;
    private final PaymentCallbackLogMapper callbackLogMapper;

    public PaymentCallbackService(
            PaymentGatewayRegistry paymentGatewayRegistry,
            PaymentConfirmService paymentConfirmService,
            OrderService orderService,
            PaymentCallbackLogMapper callbackLogMapper) {
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.paymentConfirmService = paymentConfirmService;
        this.orderService = orderService;
        this.callbackLogMapper = callbackLogMapper;
    }

    public Optional<String> resolveOrderNoByPaymentNo(String paymentNo) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        return orderService.orderNoByPaymentNo(paymentNo.trim());
    }

    public boolean verifyZPayCallback(Map<String, String> params) {
        if (params == null) {
            return false;
        }
        String paymentNo = params.getOrDefault("out_trade_no", "").trim();
        String channelTradeNo = params.get("trade_no");
        BigDecimal callbackAmount = parseMoney(params.get("money"));
        String redactedPayload = redactPayload(params);

        if (paymentNo.isBlank()) {
            saveCallbackLog("", channelTradeNo, callbackAmount, false, false, "ORDER_NOT_FOUND", "missing out_trade_no", redactedPayload);
            return false;
        }

        Optional<BigDecimal> expectedAmountOpt = orderService.amountByPaymentNo(paymentNo);
        if (expectedAmountOpt.isEmpty()) {
            saveCallbackLog(paymentNo, channelTradeNo, callbackAmount, false, false, "ORDER_NOT_FOUND", "payment_no not found", redactedPayload);
            return false;
        }

        BigDecimal expectedAmount = expectedAmountOpt.get();
        ZPayGatewayAdapter adapter = paymentGatewayRegistry.zpay();
        boolean valid;
        try {
            valid = adapter.verifyCallback(params, expectedAmount);
        } catch (RuntimeException ex) {
            saveCallbackLog(paymentNo, channelTradeNo, callbackAmount, false, false, "ERROR",
                    ZPayGatewayAdapter.redactSensitiveText(ex.getMessage()), redactedPayload);
            return false;
        }

        if (!valid) {
            boolean amountMatch = callbackAmount != null && callbackAmount.compareTo(expectedAmount) == 0;
            String result = amountMatch ? "REJECTED_SIGN" : "REJECTED_AMOUNT";
            saveCallbackLog(paymentNo, channelTradeNo, callbackAmount, false, amountMatch, result, "callback verification failed", redactedPayload);
            return false;
        }

        PaymentConfirmService.ConfirmResult confirmResult = paymentConfirmService.confirm(
                paymentNo, callbackAmount, channelTradeNo, "CALLBACK");
        String processResult = switch (confirmResult.outcome()) {
            case DELIVERED, OUT_OF_STOCK, MANUAL_PENDING -> "SUCCESS";
            case DUPLICATE -> "DUPLICATE";
            case DUPLICATE_PAYMENT, PAID_AFTER_CANCEL -> "ANOMALY";
            case ORDER_NOT_FOUND -> "ORDER_NOT_FOUND";
        };
        saveCallbackLog(paymentNo, channelTradeNo, callbackAmount, true, true, processResult, "", redactedPayload);
        return true;
    }

    private void saveCallbackLog(
            String paymentNo,
            String channelTradeNo,
            BigDecimal callbackAmount,
            boolean signValid,
            boolean amountValid,
            String processResult,
            String failureReason,
            String payloadRedacted) {
        PaymentCallbackLogEntity log = new PaymentCallbackLogEntity();
        log.setChannelType("AGGREGATE_PAY");
        log.setProviderCode("ZPAY");
        log.setPaymentNo(paymentNo == null ? "" : paymentNo);
        log.setChannelTradeNo(channelTradeNo == null || channelTradeNo.isBlank() ? null : channelTradeNo.trim());
        log.setCallbackAmount(callbackAmount);
        log.setSignatureValid(signValid ? 1 : 0);
        log.setAmountValid(amountValid ? 1 : 0);
        log.setProcessResult(processResult);
        log.setFailureReason(failureReason == null ? "" : failureReason);
        log.setPayloadRedacted(payloadRedacted);
        log.setTraceId(TraceIdFilter.currentTraceId());
        log.setReceivedAt(Instant.now());
        callbackLogMapper.insert(log);
    }

    private static BigDecimal parseMoney(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String redactPayload(Map<String, String> params) {
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if ("key".equalsIgnoreCase(k) || "sign".equalsIgnoreCase(k)) {
                safe.put(k, "***");
            } else {
                safe.put(k, ZPayGatewayAdapter.redactSensitiveText(v));
            }
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(safe);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
