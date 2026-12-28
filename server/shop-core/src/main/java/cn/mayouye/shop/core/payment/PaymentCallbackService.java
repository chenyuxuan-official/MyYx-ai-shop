package cn.mayouye.shop.core.payment;

import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 支付回调与回跳映射领域服务骨架（Day-0 内存表，M1 接入 MyBatis payment_record + 行锁 PaymentConfirmService）。
 */
@Service
public class PaymentCallbackService {

    public record PendingPaymentInfo(String paymentNo, String orderNo, BigDecimal amount) {}

    private final ConcurrentHashMap<String, PendingPaymentInfo> paymentIndex = new ConcurrentHashMap<>();
    private final ZPayGatewayAdapter zPayGatewayAdapter;

    public PaymentCallbackService(ZPayConfig zPayConfig) {
        this.zPayGatewayAdapter = new ZPayGatewayAdapter(zPayConfig);
    }

    public void registerPendingPayment(String paymentNo, String orderNo, BigDecimal amount) {
        paymentIndex.put(paymentNo, new PendingPaymentInfo(paymentNo, orderNo, amount));
    }

    public Optional<String> resolveOrderNoByPaymentNo(String paymentNo) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        PendingPaymentInfo info = paymentIndex.get(paymentNo.trim());
        return info == null ? Optional.empty() : Optional.of(info.orderNo());
    }

    public boolean verifyZPayCallback(Map<String, String> params) {
        if (params == null) {
            return false;
        }
        String paymentNo = params.get("out_trade_no");
        if (paymentNo == null || paymentNo.isBlank()) {
            return false;
        }
        PendingPaymentInfo info = paymentIndex.get(paymentNo.trim());
        if (info == null) {
            return false;
        }
        return zPayGatewayAdapter.verifyCallback(params, info.amount());
    }
}
