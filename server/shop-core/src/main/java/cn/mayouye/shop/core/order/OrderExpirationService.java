package cn.mayouye.shop.core.order;

import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.paymentgateway.PaymentQuery;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderExpirationService {
    private static final Logger log = LoggerFactory.getLogger(OrderExpirationService.class);
    private static final String DUE = """
            order_status='PENDING_PAYMENT' AND payment_status='UNPAID'
            AND proof_submitted_at IS NULL AND expired_at <= NOW(3)
            """;
    private final JdbcTemplate db;
    private final ShopOrderMapper orders;
    private final PaymentGatewayRegistry gateways;
    private final PaymentConfirmService confirm;
    private final TransactionTemplate tx;

    public OrderExpirationService(JdbcTemplate db, ShopOrderMapper orders, PaymentGatewayRegistry gateways,
            PaymentConfirmService confirm, PlatformTransactionManager manager) {
        this.db = db;
        this.orders = orders;
        this.gateways = gateways;
        this.confirm = confirm;
        this.tx = new TransactionTemplate(manager);
    }

    private record Attempt(String number, String channel, String provider, String status) {}

    private List<Attempt> attempts(long id, boolean lock) {
        return db.query("""
                SELECT payment_no, channel_type, provider_code, status FROM payment_record
                WHERE order_id=? ORDER BY id
                """ + (lock ? " FOR UPDATE" : ""),
                (rs, i) -> new Attempt(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), id);
    }

    @Scheduled(initialDelayString = "${shop.order.expiration-delay-ms:30000}",
            fixedDelayString = "${shop.order.expiration-delay-ms:30000}")
    public void expireDueOrders() {
        long cursor = 0;
        while (true) {
            List<Long> ids = db.queryForList("SELECT id FROM shop_order WHERE " + DUE
                    + " AND id > ? ORDER BY id LIMIT 100", Long.class, cursor);
            if (ids.isEmpty()) return;
            for (long id : ids) {
                cursor = id;
                try {
                    expire(id);
                } catch (RuntimeException ex) {
                    log.warn("Expiration deferred for order id={} ({})", id, ex.getClass().getSimpleName());
                }
            }
        }
    }

    private void expire(long id) {
        List<Attempt> before = attempts(id, false);
        if (before.isEmpty()) return;
        // Query every outstanding aggregate attempt outside the transaction. Unknown is not unpaid.
        for (Attempt attempt : before) {
            if ("FAILED".equals(attempt.status())) continue;
            if (!"PENDING".equals(attempt.status())) return;
            if ("MANUAL_QR".equals(attempt.channel())) continue;
            if (!"AGGREGATE_PAY".equals(attempt.channel())) return;
            PaymentQuery query = gateways.find(attempt.provider()).map(g -> g.query(attempt.number())).orElse(null);
            if (query == null || !attempt.number().equals(query.paymentNo())) return;
            if (query.querySucceeded() && query.paid()) {
                confirm.confirm(attempt.number(), query.paidAmount(), query.channelTradeNo(), "SYNC");
                return;
            }
            if (query.querySucceeded() && query.refunded()) {
                return;
            }
            if (!query.querySucceeded() && !query.orderNotFound()) return;
        }

        tx.executeWithoutResult(ignored -> {
            if (orders.selectByIdForUpdate(id) == null || !before.equals(attempts(id, true))) return;
            if (db.update("UPDATE shop_order SET order_status='CANCELLED', updated_at=NOW(3) WHERE id=? AND "
                    + DUE, id) != 1) return;
            db.update("UPDATE payment_record SET status='FAILED', updated_at=NOW(3) WHERE order_id=? AND status='PENDING'", id);
            db.update("""
                    INSERT INTO order_status_log (order_id,from_order_status,to_order_status,
                        from_payment_status,to_payment_status,from_fulfillment_status,to_fulfillment_status,
                        source,reason,created_at)
                    SELECT id,'PENDING_PAYMENT',order_status,payment_status,payment_status,
                        fulfillment_status,fulfillment_status,'SCHEDULER','Payment expired',NOW(3)
                    FROM shop_order WHERE id=?
                    """, id);
        });
    }
}
