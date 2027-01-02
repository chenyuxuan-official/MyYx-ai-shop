package cn.mayouye.shop.core.payment;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.InventoryLogEntity;
import cn.mayouye.shop.infra.persistence.entity.ManualWorkOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.InventoryLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.ManualWorkOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 统一支付确认与防超发履约服务（严格遵循 DB v0.3 第 11 节锁顺序与事务边界）：
 * 1. 全局加锁顺序：先 SELECT ... FOR UPDATE 锁 shop_order.id，再锁 payment_record，再 FOR UPDATE SKIP LOCKED 领 voucher_code；
 * 2. 同事务写 inventory_log / order_status_log / outbox_task（严禁明文卡密进 payload_json）；
 * 3. 事务提交后通过 afterCommit 异步唤醒 Outbox 发信，事务内零外部网络 I/O。
 */
@Service
public class PaymentConfirmService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public enum ConfirmOutcome {
        DELIVERED,
        OUT_OF_STOCK,
        UPSTREAM_PENDING,
        MANUAL_PENDING,
        DUPLICATE,
        DUPLICATE_PAYMENT,
        PAID_AFTER_CANCEL,
        AMOUNT_MISMATCH,
        ORDER_NOT_FOUND
    }

    public record ConfirmResult(ConfirmOutcome outcome, Long orderId, String orderNo, Long voucherId, Long outboxTaskId) {}

    private final ShopOrderMapper shopOrderMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final InventoryLogMapper inventoryLogMapper;
    private final ManualWorkOrderMapper manualWorkOrderMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;
    private final OutboxDispatcher outboxDispatcher;

    public PaymentConfirmService(
            ShopOrderMapper shopOrderMapper,
            PaymentRecordMapper paymentRecordMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            InventoryLogMapper inventoryLogMapper,
            ManualWorkOrderMapper manualWorkOrderMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            OutboxTaskMapper outboxTaskMapper,
            SpecFulfillmentMethodMapper specFulfillmentMethodMapper,
            UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper,
            OutboxDispatcher outboxDispatcher) {
        this.shopOrderMapper = shopOrderMapper;
        this.paymentRecordMapper = paymentRecordMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.inventoryLogMapper = inventoryLogMapper;
        this.manualWorkOrderMapper = manualWorkOrderMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.upstreamFulfillmentRecordMapper = upstreamFulfillmentRecordMapper;
        this.outboxDispatcher = outboxDispatcher;
    }

    @Transactional
    public ConfirmResult confirm(String paymentNo, BigDecimal paidAmount) {
        return confirm(paymentNo, paidAmount, null, "CALLBACK");
    }

    @Transactional
    public ConfirmResult confirm(
            String paymentNo, BigDecimal paidAmount, String channelTradeNo, String source) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }

        // 非加锁定位 orderId，确保严格按 shop_order.id -> payment_record -> voucher_code 顺序加锁
        PaymentRecordEntity lookup = paymentRecordMapper.selectOne(
                new LambdaQueryWrapper<PaymentRecordEntity>()
                        .eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim())
                        .last("LIMIT 1"));
        if (lookup == null) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }

        // 1. 先锁 shop_order 主行
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getOrderId());
        if (order == null) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }

        // 2. 再锁 payment_record 行
        PaymentRecordEntity payment = paymentRecordMapper.selectByPaymentNoForUpdate(paymentNo.trim());
        if (payment == null) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, order.getId(), order.getOrderNo(), null, null);
        }

        if (paidAmount == null || payment.getAmount() == null
                || paidAmount.compareTo(payment.getAmount()) != 0) {
            Instant mismatchAt = Instant.now();
            String effectiveSource = (source == null || source.isBlank()) ? "CALLBACK" : source;
            order.setNeedsAttention(1);
            order.setAttentionReason("AMOUNT_MISMATCH");
            order.setUpdatedAt(mismatchAt);
            shopOrderMapper.updateById(order);

            insertStatusLog(
                    order,
                    order.getOrderStatus(),
                    order.getPaymentStatus(),
                    order.getFulfillmentStatus(),
                    effectiveSource,
                    "Payment amount mismatch: expected=" + payment.getAmount() + ", actual=" + paidAmount);
            return new ConfirmResult(ConfirmOutcome.AMOUNT_MISMATCH, order.getId(), order.getOrderNo(), null, null);
        }

        // 3. 同一笔支付流水重复回调：严格幂等返回，不重复发卡、不重复写 Outbox
        if ("PAID".equals(payment.getStatus())) {
            return new ConfirmResult(ConfirmOutcome.DUPLICATE, order.getId(), order.getOrderNo(), null, null);
        }

        Instant now = Instant.now();
        String fromOrderStatus = order.getOrderStatus();
        String fromPaymentStatus = order.getPaymentStatus();
        String fromFulfillmentStatus = order.getFulfillmentStatus();
        String normalizedTradeNo = (channelTradeNo == null || channelTradeNo.isBlank()) ? null : channelTradeNo.trim();
        String effectiveSource = (source == null || source.isBlank()) ? "CALLBACK" : source;

        // 4. 同一订单出现第二笔不同支付流水的 PAID：打标 DUPLICATE_PAYMENT，严禁二次发货
        if ("PAID".equals(order.getPaymentStatus())
                || paymentRecordMapper.countPaidByOrderId(order.getId()) > 0) {
            payment.setStatus("PAID");
            payment.setPaidAmount(paidAmount);
            payment.setChannelTradeNo(normalizedTradeNo);
            payment.setPaidAt(now);
            payment.setUpdatedAt(now);
            paymentRecordMapper.updateById(payment);

            order.setNeedsAttention(1);
            order.setAttentionReason("DUPLICATE_PAYMENT");
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);

            insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                    effectiveSource, "Duplicate payment record detected on already-paid order");
            return new ConfirmResult(ConfirmOutcome.DUPLICATE_PAYMENT, order.getId(), order.getOrderNo(), null, null);
        }

        // 5. 关单后收到付款：转 EXCEPTION + PAID_AFTER_CANCEL，严禁自动发卡
        if ("CANCELLED".equals(order.getOrderStatus())) {
            payment.setStatus("PAID");
            payment.setPaidAmount(paidAmount);
            payment.setChannelTradeNo(normalizedTradeNo);
            payment.setPaidAt(now);
            payment.setUpdatedAt(now);
            paymentRecordMapper.updateById(payment);

            order.setOrderStatus("EXCEPTION");
            order.setPaymentStatus("PAID");
            order.setNeedsAttention(1);
            order.setAttentionReason("PAID_AFTER_CANCEL");
            order.setPaidAt(now);
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);

            insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                    effectiveSource, "Payment received after order cancellation");
            return new ConfirmResult(ConfirmOutcome.PAID_AFTER_CANCEL, order.getId(), order.getOrderNo(), null, null);
        }

        if (!"PENDING_PAYMENT".equals(order.getOrderStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "当前订单状态不允许支付确认: " + order.getOrderStatus());
        }

        // 6. 更新支付流水为 PAID
        payment.setStatus("PAID");
        payment.setPaidAmount(paidAmount);
        payment.setChannelTradeNo(normalizedTradeNo);
        payment.setPaidAt(now);
        payment.setUpdatedAt(now);
        paymentRecordMapper.updateById(payment);

        order.setPaymentStatus("PAID");
        order.setPaidAt(now);
        order.setUpdatedAt(now);

        // 7. 按履约类型分流执行
        boolean hybridVoucher = "VOUCHER".equals(order.getFulfillmentType()) && isHybridVoucher(order);
        if ("VOUCHER".equals(order.getFulfillmentType()) && !hybridVoucher) {
            VoucherPoolEntity pool = voucherPoolMapper.selectOne(
                    new LambdaQueryWrapper<VoucherPoolEntity>()
                            .eq(VoucherPoolEntity::getSpecId, order.getSpecId())
                            .last("LIMIT 1"));

            VoucherCodeEntity voucher = (pool != null && "ACTIVE".equals(pool.getStatus()))
                    ? voucherCodeMapper.selectNextAvailableForUpdateSkipLocked(pool.getId())
                    : null;

            if (voucher != null) {
                int updated = voucherCodeMapper.markDelivered(voucher.getId(), order.getId(), now);
                if (updated != 1) {
                    throw new IllegalStateException("Atomic voucher claim failed for voucherId=" + voucher.getId());
                }

                InventoryLogEntity invLog = new InventoryLogEntity();
                invLog.setPoolId(pool.getId());
                invLog.setVoucherCodeId(voucher.getId());
                invLog.setAction("DELIVER");
                invLog.setOrderId(order.getId());
                invLog.setBatchNo(voucher.getBatchNo());
                invLog.setReason("auto deliver on payment confirm");
                invLog.setCreatedAt(now);
                inventoryLogMapper.insert(invLog);

                order.setOrderStatus("COMPLETED");
                order.setFulfillmentStatus("DELIVERED");
                order.setCompletedAt(now);
                order.setNeedsAttention(0);
                order.setAttentionReason(null);
                shopOrderMapper.updateById(order);

                insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                        effectiveSource, "Payment confirmed and voucher delivered");

                OutboxTaskEntity emailTask = insertEmailOutboxTask(
                        order, "EMAIL:DELIVERED:" + order.getId(), "ORDER_DELIVERED", now);
                outboxDispatcher.triggerAfterCommit(emailTask.getId());

                return new ConfirmResult(
                        ConfirmOutcome.DELIVERED, order.getId(), order.getOrderNo(), voucher.getId(), emailTask.getId());
            } else {
                // 缺货：订单置 PAID / PAID / OUT_OF_STOCK + needs_attention=1
                order.setOrderStatus("PAID");
                order.setFulfillmentStatus("OUT_OF_STOCK");
                order.setNeedsAttention(1);
                order.setAttentionReason("OUT_OF_STOCK");
                shopOrderMapper.updateById(order);

                insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                        effectiveSource, "Payment confirmed but voucher pool out of stock");

                OutboxTaskEntity oosTask = insertEmailOutboxTask(
                        order, "EMAIL:OUT_OF_STOCK:" + order.getId(), "ORDER_OUT_OF_STOCK", now);
                outboxDispatcher.triggerAfterCommit(oosTask.getId());

                return new ConfirmResult(
                        ConfirmOutcome.OUT_OF_STOCK, order.getId(), order.getOrderNo(), null, oosTask.getId());
            }
        } else if ("UPSTREAM_API".equals(order.getFulfillmentType()) || hybridVoucher) {
            // 上游 API 自动发卡：事务内严禁任何外部 HTTP I/O，写独立采购记录 + Outbox 后 afterCommit 异步拉卡
            SpecFulfillmentMethodEntity sfm = specFulfillmentMethodMapper.selectOne(
                    new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                            .eq(SpecFulfillmentMethodEntity::getSpecId, order.getSpecId())
                            .eq(SpecFulfillmentMethodEntity::getMethodId, order.getFulfillmentMethodId())
                            .last("LIMIT 1"));

            order.setOrderStatus("PAID");
            order.setFulfillmentStatus("PROCESSING");
            order.setNeedsAttention(0);
            order.setAttentionReason(null);
            shopOrderMapper.updateById(order);

            UpstreamFulfillmentRecordEntity existingRec = upstreamFulfillmentRecordMapper.selectOne(
                    new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                            .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId())
                            .last("LIMIT 1"));
            if (existingRec == null) {
                UpstreamFulfillmentRecordEntity rec = new UpstreamFulfillmentRecordEntity();
                rec.setOrderId(order.getId());
                rec.setOrderNo(order.getOrderNo());
                rec.setChannelId(sfm == null ? null : sfm.getUpstreamChannelId());
                rec.setUpstreamProductId(sfm == null || sfm.getUpstreamProductId() == null ? "" : sfm.getUpstreamProductId());
                rec.setUpstreamSkuId(sfm == null || sfm.getUpstreamSkuId() == null ? "" : sfm.getUpstreamSkuId());
                rec.setUpstreamOrderId("");
                rec.setSourceType(hybridVoucher ? "HYBRID_PENDING" : "UPSTREAM_API");
                rec.setStatus("PENDING");
                rec.setMaxCostPriceSnapshot(sfm == null ? null : sfm.getMaxCostPrice());
                rec.setKeyVersion(1);
                rec.setCodeHash("");
                rec.setCodeMask("");
                rec.setRedeemUrlOverride("");
                rec.setFailureCode("");
                rec.setFailureMessage("");
                rec.setAttemptCount(0);
                rec.setCreatedAt(now);
                rec.setUpdatedAt(now);
                upstreamFulfillmentRecordMapper.insert(rec);
            }

            insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                    effectiveSource, "Payment confirmed and queued for upstream API fulfillment");

            OutboxTaskEntity upstreamTask = insertUpstreamFulfillOutboxTask(order, now);
            outboxDispatcher.triggerAfterCommit(upstreamTask.getId());

            return new ConfirmResult(
                    ConfirmOutcome.UPSTREAM_PENDING, order.getId(), order.getOrderNo(), null, upstreamTask.getId());
        } else {
            // 人工代充：同事务激活/建唯一 manual_work_order + 受理邮件 Outbox
            order.setOrderStatus("PAID");
            order.setFulfillmentStatus("PENDING");
            order.setNeedsAttention(1);
            order.setAttentionReason("MANUAL_PENDING");
            shopOrderMapper.updateById(order);

            ManualWorkOrderEntity existingWork = manualWorkOrderMapper.selectOne(
                    new LambdaQueryWrapper<ManualWorkOrderEntity>()
                            .eq(ManualWorkOrderEntity::getOrderId, order.getId())
                            .last("LIMIT 1"));
            if (existingWork != null) {
                existingWork.setStatus("PENDING");
                existingWork.setUpdatedAt(now);
                manualWorkOrderMapper.updateById(existingWork);
            } else {
                ManualWorkOrderEntity workOrder = new ManualWorkOrderEntity();
                workOrder.setOrderId(order.getId());
                workOrder.setPublicFieldsJson("{}");
                workOrder.setSecretKeyVersion(1);
                workOrder.setStatus("PENDING");
                workOrder.setResultMessage("");
                workOrder.setFailureReason("");
                workOrder.setInternalNote("");
                workOrder.setCreatedAt(now);
                workOrder.setUpdatedAt(now);
                manualWorkOrderMapper.insert(workOrder);
            }

            insertStatusLog(order, fromOrderStatus, fromPaymentStatus, fromFulfillmentStatus,
                    effectiveSource, "Payment confirmed and manual work order created");

            OutboxTaskEntity manualTask = insertEmailOutboxTask(
                    order, "EMAIL:MANUAL_PENDING:" + order.getId(), "MANUAL_PENDING", now);
            outboxDispatcher.triggerAfterCommit(manualTask.getId());

            return new ConfirmResult(
                    ConfirmOutcome.MANUAL_PENDING, order.getId(), order.getOrderNo(), null, manualTask.getId());
        }
    }

    private boolean isHybridVoucher(ShopOrderEntity order) {
        SpecFulfillmentMethodEntity sfm = specFulfillmentMethodMapper.selectOne(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, order.getSpecId())
                        .eq(SpecFulfillmentMethodEntity::getMethodId, order.getFulfillmentMethodId())
                        .last("LIMIT 1"));
        return sfm != null && sfm.getUpstreamChannelId() != null
                && sfm.getUpstreamSkuId() != null && !sfm.getUpstreamSkuId().isBlank();
    }

    @Transactional
    public ConfirmResult markAmountMismatch(
            String paymentNo, BigDecimal receivedAmount, String channelTradeNo, String source) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }
        PaymentRecordEntity lookup = paymentRecordMapper.selectOne(
                new LambdaQueryWrapper<PaymentRecordEntity>()
                        .eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim())
                        .last("LIMIT 1"));
        if (lookup == null) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getOrderId());
        if (order == null) {
            return new ConfirmResult(ConfirmOutcome.ORDER_NOT_FOUND, null, null, null, null);
        }
        PaymentRecordEntity payment = paymentRecordMapper.selectByPaymentNoForUpdate(paymentNo.trim());
        Instant now = Instant.now();
        String effectiveSource = (source == null || source.isBlank()) ? "CALLBACK" : source;
        order.setNeedsAttention(1);
        order.setAttentionReason("AMOUNT_MISMATCH");
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);

        insertStatusLog(
                order,
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                effectiveSource,
                "Payment amount mismatch: expected="
                        + (payment == null ? "null" : payment.getAmount())
                        + ", actual=" + receivedAmount
                        + (channelTradeNo == null || channelTradeNo.isBlank() ? "" : ", tradeNo=" + channelTradeNo.trim()));
        return new ConfirmResult(ConfirmOutcome.AMOUNT_MISMATCH, order.getId(), order.getOrderNo(), null, null);
    }

    private OutboxTaskEntity insertEmailOutboxTask(
            ShopOrderEntity order, String idempotencyKey, String templateCode, Instant now) {
        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setIdempotencyKey(idempotencyKey);
        task.setTaskType("SEND_EMAIL");
        task.setBusinessId(order.getOrderNo());
        // 严禁在 payload_json 中写入明文卡密或密钥
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        payload.put("templateCode", templateCode);
        try {
            task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize outbox payload", ex);
        }
        task.setStatus("PENDING");
        task.setAttempts(0);
        task.setMaxAttempts(5);
        task.setNextRetryAt(now);
        task.setLastError("");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxTaskMapper.insert(task);
        return task;
    }

    private OutboxTaskEntity insertUpstreamFulfillOutboxTask(ShopOrderEntity order, Instant now) {
        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setIdempotencyKey("UPSTREAM_FULFILL:" + order.getId());
        task.setTaskType("UPSTREAM_FULFILL");
        task.setBusinessId(order.getOrderNo());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        try {
            task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize upstream outbox payload", ex);
        }
        task.setStatus("PENDING");
        task.setAttempts(0);
        // 严禁盲目自动重试上游下单扣款，单次交由 Handler 精准执行先查单/熔断/转待办
        task.setMaxAttempts(1);
        task.setNextRetryAt(now);
        task.setLastError("");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxTaskMapper.insert(task);
        return task;
    }

    private void insertStatusLog(
            ShopOrderEntity order,
            String fromOrderStatus,
            String fromPaymentStatus,
            String fromFulfillmentStatus,
            String source,
            String reason) {
        OrderStatusLogEntity log = new OrderStatusLogEntity();
        log.setOrderId(order.getId());
        log.setFromOrderStatus(fromOrderStatus);
        log.setToOrderStatus(order.getOrderStatus());
        log.setFromPaymentStatus(fromPaymentStatus);
        log.setToPaymentStatus(order.getPaymentStatus());
        log.setFromFulfillmentStatus(fromFulfillmentStatus);
        log.setToFulfillmentStatus(order.getFulfillmentStatus());
        log.setSource(source);
        log.setReason(reason);
        log.setTraceId(TraceIdFilter.currentTraceId());
        log.setCreatedAt(Instant.now());
        orderStatusLogMapper.insert(log);
    }
}
