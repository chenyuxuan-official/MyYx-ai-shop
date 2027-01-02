package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.upstream.UpstreamChannelService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.ManualWorkOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.NotificationRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentProofEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.RefundRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.ManualWorkOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.NotificationRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentProofMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.RefundRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端订单、待处理中心与人工代充工单处置服务（API v0.3 §6.4）。
 */
@Service
public class AdminOrderService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public record AdminOrderSummaryVO(
            String id,
            String orderNo,
            String email,
            String productNameSnapshot,
            String specNameSnapshot,
            String fulfillmentNameSnapshot,
            String fulfillmentType,
            String totalAmount,
            String currency,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            boolean needsAttention,
            String attentionReason,
            Instant proofSubmittedAt,
            Instant voucherViewedAt,
            Instant deliveryEmailSentAt,
            Instant paidAt,
            Instant completedAt,
            Instant expiredAt,
            Instant createdAt,
            String manualWorkOrderId,
            String manualWorkOrderStatus,
            boolean manualHasSecretFields,
            Instant manualSecretWipedAt,
            Map<String, String> manualPublicFields,
            String deliverySource) {}

    public record TodoCenterVO(
            PageData<AdminOrderSummaryVO> orders,
            Map<String, Integer> reasonCounts,
            int totalAttentionCount) {}

    public record OrderPaymentItemVO(
            String id,
            String paymentNo,
            String paymentMethodId,
            String channelType,
            String providerCode,
            String channelTradeNo,
            String amount,
            String paidAmount,
            String status,
            String confirmedBy,
            Instant paidAt,
            Instant createdAt) {}

    public record OrderProofItemVO(
            String id,
            String paymentRecordId,
            String payerTradeNo,
            Instant paidTimeClaimed,
            String proofFileKey,
            String proofImageUrl,
            String remark,
            String reviewStatus,
            String reviewedBy,
            Instant reviewedAt,
            String rejectReason,
            Instant createdAt) {}

    public record OrderNotificationItemVO(
            String id,
            String channel,
            String recipient,
            String templateCode,
            String status,
            int attempts,
            String providerMessageId,
            String lastError,
            Instant sentAt,
            Instant createdAt) {}

    public record OrderStatusLogItemVO(
            String id,
            String fromOrderStatus,
            String toOrderStatus,
            String fromPaymentStatus,
            String toPaymentStatus,
            String fromFulfillmentStatus,
            String toFulfillmentStatus,
            String source,
            String operatorId,
            String reason,
            String traceId,
            Instant createdAt) {}

    public record OrderRefundItemVO(
            String id,
            String refundNo,
            String refundMode,
            String amount,
            String status,
            String reason,
            String requestedBy,
            String confirmedBy,
            Instant confirmedAt,
            Instant succeededAt,
            String failureReason,
            Instant createdAt) {}

    public record ManualWorkOrderVO(
            String id,
            String orderId,
            String orderNo,
            String buyerEmail,
            String productNameSnapshot,
            String specNameSnapshot,
            Map<String, String> publicFields,
            boolean hasSecretFields,
            Instant secretWipedAt,
            String status,
            String assignedAdminId,
            String resultMessage,
            String failureReason,
            String internalNote,
            Instant startedAt,
            Instant completedAt,
            Instant createdAt,
            Instant updatedAt) {}

    public record ManualSecretRevealVO(
            String workOrderId,
            String orderNo,
            Map<String, String> secretFields) {}

    public record UpstreamOrderFulfillmentVO(
            String id,
            String channelId,
            String channelName,
            String upstreamProductId,
            String upstreamSkuId,
            String upstreamOrderId,
            String sourceType,
            String status,
            String maxCostPrice,
            String actualCostPrice,
            String codeMask,
            String failureCode,
            String failureMessage,
            int attemptCount,
            Instant lastAttemptAt,
            Instant succeededAt,
            String channelLastBalance,
            String channelLowBalanceThreshold) {}

    public record UpstreamRetryResultVO(
            String orderNo,
            String outboxTaskId,
            String status) {}

    public record AdminOrderDetailVO(
            AdminOrderSummaryVO order,
            String redeemUrlSnapshot,
            String redeemBtnTextSnapshot,
            String redeemGuideSnapshot,
            String demoVideoUrlSnapshot,
            String deliveredVoucherId,
            String deliveredVoucherMask,
            List<OrderPaymentItemVO> payments,
            List<OrderProofItemVO> proofs,
            List<OrderNotificationItemVO> notifications,
            List<OrderStatusLogItemVO> statusLogs,
            ManualWorkOrderVO manualWorkOrder,
            List<OrderRefundItemVO> refunds,
            UpstreamOrderFulfillmentVO upstreamFulfillment,
            String deliverySource) {}

    public record ConfirmPaymentResultVO(
            String orderNo,
            String paymentNo,
            String outcome) {}

    private final ShopOrderMapper shopOrderMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentProofMapper paymentProofMapper;
    private final NotificationRecordMapper notificationRecordMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final ManualWorkOrderMapper manualWorkOrderMapper;
    private final RefundRecordMapper refundRecordMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final UpstreamChannelMapper upstreamChannelMapper;
    private final UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final OutboxDispatcher outboxDispatcher;
    private final VoucherInventoryService voucherInventoryService;
    private final PaymentConfirmService paymentConfirmService;
    private final AdminInventoryService adminInventoryService;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final HmacBlindIndexService hmacBlindIndexService;
    private final AdminAuditService auditService;

    public AdminOrderService(
            ShopOrderMapper shopOrderMapper,
            PaymentRecordMapper paymentRecordMapper,
            PaymentProofMapper paymentProofMapper,
            NotificationRecordMapper notificationRecordMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            ManualWorkOrderMapper manualWorkOrderMapper,
            RefundRecordMapper refundRecordMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            UpstreamChannelMapper upstreamChannelMapper,
            UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper,
            OutboxTaskMapper outboxTaskMapper,
            OutboxDispatcher outboxDispatcher,
            VoucherInventoryService voucherInventoryService,
            PaymentConfirmService paymentConfirmService,
            AdminInventoryService adminInventoryService,
            AesGcmCryptoService aesGcmCryptoService,
            HmacBlindIndexService hmacBlindIndexService,
            AdminAuditService auditService) {
        this.shopOrderMapper = shopOrderMapper;
        this.paymentRecordMapper = paymentRecordMapper;
        this.paymentProofMapper = paymentProofMapper;
        this.notificationRecordMapper = notificationRecordMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.manualWorkOrderMapper = manualWorkOrderMapper;
        this.refundRecordMapper = refundRecordMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.upstreamChannelMapper = upstreamChannelMapper;
        this.upstreamFulfillmentRecordMapper = upstreamFulfillmentRecordMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.outboxDispatcher = outboxDispatcher;
        this.voucherInventoryService = voucherInventoryService;
        this.paymentConfirmService = paymentConfirmService;
        this.adminInventoryService = adminInventoryService;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.hmacBlindIndexService = hmacBlindIndexService;
        this.auditService = auditService;
    }

    public PageData<AdminOrderSummaryVO> listOrders(
            String orderNo,
            String email,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            String fulfillmentType,
            Boolean needsAttention,
            String attentionReason,
            Instant from,
            Instant to,
            int page,
            int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<ShopOrderEntity> countQ = buildOrderFilter(
                orderNo, email, orderStatus, paymentStatus, fulfillmentStatus, fulfillmentType,
                needsAttention, attentionReason, from, to);
        Long total = shopOrderMapper.selectCount(countQ);

        LambdaQueryWrapper<ShopOrderEntity> listQ = buildOrderFilter(
                        orderNo, email, orderStatus, paymentStatus, fulfillmentStatus, fulfillmentType,
                        needsAttention, attentionReason, from, to)
                .orderByDesc(ShopOrderEntity::getId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);
        List<AdminOrderSummaryVO> records = toOrderSummaries(shopOrderMapper.selectList(listQ));
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    public TodoCenterVO listTodos(String attentionReason, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        List<ShopOrderEntity> allAttention = shopOrderMapper.selectList(
                new LambdaQueryWrapper<ShopOrderEntity>().eq(ShopOrderEntity::getNeedsAttention, 1));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ShopOrderEntity o : allAttention) {
            String r = (o.getAttentionReason() == null || o.getAttentionReason().isBlank())
                    ? "OTHER"
                    : o.getAttentionReason();
            counts.merge(r, 1, Integer::sum);
        }

        LambdaQueryWrapper<ShopOrderEntity> countQ = buildOrderFilter(
                null, null, null, null, null, null, true, attentionReason, null, null);
        Long total = shopOrderMapper.selectCount(countQ);

        LambdaQueryWrapper<ShopOrderEntity> listQ = buildOrderFilter(
                        null, null, null, null, null, null, true, attentionReason, null, null)
                .orderByDesc(ShopOrderEntity::getUpdatedAt)
                .orderByDesc(ShopOrderEntity::getId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);
        List<AdminOrderSummaryVO> records = toOrderSummaries(shopOrderMapper.selectList(listQ));
        return new TodoCenterVO(
                PageData.of(records, safePage, safeSize, total == null ? 0L : total),
                counts,
                allAttention.size());
    }

    public AdminOrderDetailVO getOrderDetail(String orderNo) {
        ShopOrderEntity order = requireOrderByNo(orderNo);
        Long orderId = order.getId();

        List<OrderPaymentItemVO> payments = paymentRecordMapper.selectList(
                        new LambdaQueryWrapper<PaymentRecordEntity>()
                                .eq(PaymentRecordEntity::getOrderId, orderId)
                                .orderByDesc(PaymentRecordEntity::getId))
                .stream()
                .map(p -> new OrderPaymentItemVO(
                        String.valueOf(p.getId()),
                        p.getPaymentNo(),
                        String.valueOf(p.getPaymentMethodId()),
                        p.getChannelType(),
                        p.getProviderCode(),
                        p.getChannelTradeNo(),
                        formatMoney(p.getAmount()),
                        p.getPaidAmount() == null ? null : formatMoney(p.getPaidAmount()),
                        p.getStatus(),
                        p.getConfirmedBy() == null ? null : String.valueOf(p.getConfirmedBy()),
                        p.getPaidAt(),
                        p.getCreatedAt()))
                .toList();

        List<OrderProofItemVO> proofs = paymentProofMapper.selectList(
                        new LambdaQueryWrapper<PaymentProofEntity>()
                                .eq(PaymentProofEntity::getOrderId, orderId)
                                .orderByDesc(PaymentProofEntity::getId))
                .stream()
                .map(p -> new OrderProofItemVO(
                        String.valueOf(p.getId()),
                        String.valueOf(p.getPaymentRecordId()),
                        p.getPayerTradeNo(),
                        p.getPaidTimeClaimed(),
                        p.getProofFileKey(),
                        (p.getProofFileKey() == null || p.getProofFileKey().isBlank())
                                ? null
                                : "/api/admin/files/" + p.getProofFileKey(),
                        p.getRemark(),
                        p.getReviewStatus(),
                        p.getReviewedBy() == null ? null : String.valueOf(p.getReviewedBy()),
                        p.getReviewedAt(),
                        p.getRejectReason(),
                        p.getCreatedAt()))
                .toList();

        List<OrderNotificationItemVO> notifications = notificationRecordMapper.selectList(
                        new LambdaQueryWrapper<NotificationRecordEntity>()
                                .eq(NotificationRecordEntity::getOrderId, orderId)
                                .orderByDesc(NotificationRecordEntity::getId))
                .stream()
                .map(n -> new OrderNotificationItemVO(
                        String.valueOf(n.getId()),
                        n.getChannel(),
                        n.getRecipient(),
                        n.getTemplateCode(),
                        n.getStatus(),
                        n.getAttempts() == null ? 0 : n.getAttempts(),
                        n.getProviderMessageId(),
                        n.getLastError(),
                        n.getSentAt(),
                        n.getCreatedAt()))
                .toList();

        List<OrderStatusLogItemVO> statusLogs = orderStatusLogMapper.selectList(
                        new LambdaQueryWrapper<OrderStatusLogEntity>()
                                .eq(OrderStatusLogEntity::getOrderId, orderId)
                                .orderByAsc(OrderStatusLogEntity::getId))
                .stream()
                .map(l -> new OrderStatusLogItemVO(
                        String.valueOf(l.getId()),
                        l.getFromOrderStatus(),
                        l.getToOrderStatus(),
                        l.getFromPaymentStatus(),
                        l.getToPaymentStatus(),
                        l.getFromFulfillmentStatus(),
                        l.getToFulfillmentStatus(),
                        l.getSource(),
                        l.getOperatorId() == null ? null : String.valueOf(l.getOperatorId()),
                        l.getReason(),
                        l.getTraceId(),
                        l.getCreatedAt()))
                .toList();

        VoucherCodeEntity voucher = voucherCodeMapper.selectOne(new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getOrderId, orderId)
                .last("LIMIT 1"));
        String voucherId = voucher == null ? null : String.valueOf(voucher.getId());
        String voucherMask = voucher == null
                ? null
                : AdminInventoryService.maskCode(voucherInventoryService.decryptVoucherCode(voucher));

        ManualWorkOrderEntity work = manualWorkOrderMapper.selectOne(new LambdaQueryWrapper<ManualWorkOrderEntity>()
                .eq(ManualWorkOrderEntity::getOrderId, orderId)
                .last("LIMIT 1"));
        ManualWorkOrderEntity actionableWork = isActionableWorkOrder(work) ? work : null;
        ManualWorkOrderVO workVO = actionableWork == null ? null : toManualWorkOrderVO(actionableWork, order);

        List<OrderRefundItemVO> refunds = refundRecordMapper.selectList(
                        new LambdaQueryWrapper<RefundRecordEntity>()
                                .eq(RefundRecordEntity::getOrderId, orderId)
                                .orderByDesc(RefundRecordEntity::getId))
                .stream()
                .map(r -> new OrderRefundItemVO(
                        String.valueOf(r.getId()),
                        r.getRefundNo(),
                        r.getRefundMode(),
                        formatMoney(r.getAmount()),
                        r.getStatus(),
                        r.getReason(),
                        String.valueOf(r.getRequestedBy()),
                        r.getConfirmedBy() == null ? null : String.valueOf(r.getConfirmedBy()),
                        r.getConfirmedAt(),
                        r.getSucceededAt(),
                        r.getFailureReason(),
                        r.getCreatedAt()))
                .toList();

        UpstreamFulfillmentRecordEntity upRec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderId, orderId)
                        .last("LIMIT 1"));
        UpstreamOrderFulfillmentVO upstreamVO = toUpstreamOrderFulfillmentVO(upRec);
        if (voucherMask == null && upRec != null && upRec.getCodeMask() != null && !upRec.getCodeMask().isBlank()) {
            voucherMask = upRec.getCodeMask();
        }

        return new AdminOrderDetailVO(
                toOrderSummary(order, actionableWork),
                order.getRedeemUrlSnapshot(),
                order.getRedeemBtnTextSnapshot(),
                order.getRedeemGuideSnapshot(),
                order.getDemoVideoUrlSnapshot() == null ? "" : order.getDemoVideoUrlSnapshot(),
                voucherId,
                voucherMask,
                payments,
                proofs,
                notifications,
                statusLogs,
                workVO,
                refunds,
                upstreamVO,
                voucher != null ? "LOCAL_POOL" : (upRec != null && "SUCCEEDED".equals(upRec.getStatus())
                        ? ("MANUAL_RESCUE".equals(upRec.getSourceType()) ? "MANUAL_RESCUE" : "UPSTREAM_API") : "NONE"));
    }

    private UpstreamOrderFulfillmentVO toUpstreamOrderFulfillmentVO(UpstreamFulfillmentRecordEntity rec) {
        if (rec == null) {
            return null;
        }
        UpstreamChannelEntity ch = rec.getChannelId() == null ? null : upstreamChannelMapper.selectById(rec.getChannelId());
        return new UpstreamOrderFulfillmentVO(
                String.valueOf(rec.getId()),
                rec.getChannelId() == null ? null : String.valueOf(rec.getChannelId()),
                ch == null ? "" : ch.getName(),
                rec.getUpstreamProductId() == null ? "" : rec.getUpstreamProductId(),
                rec.getUpstreamSkuId() == null ? "" : rec.getUpstreamSkuId(),
                rec.getUpstreamOrderId() == null ? "" : rec.getUpstreamOrderId(),
                rec.getSourceType() == null ? "UPSTREAM_API" : rec.getSourceType(),
                rec.getStatus() == null ? "PENDING" : rec.getStatus(),
                rec.getMaxCostPriceSnapshot() == null ? null : formatMoney(rec.getMaxCostPriceSnapshot()),
                rec.getActualCostPrice() == null ? null : formatMoney(rec.getActualCostPrice()),
                rec.getCodeMask() == null ? "" : rec.getCodeMask(),
                rec.getFailureCode() == null ? "" : rec.getFailureCode(),
                rec.getFailureMessage() == null ? "" : rec.getFailureMessage(),
                rec.getAttemptCount() == null ? 0 : rec.getAttemptCount(),
                rec.getLastAttemptAt(),
                rec.getSucceededAt(),
                ch == null || ch.getLastBalance() == null ? null : formatMoney(ch.getLastBalance()),
                ch == null || ch.getLowBalanceThreshold() == null ? null : formatMoney(ch.getLowBalanceThreshold()));
    }

    @Transactional
    public ConfirmPaymentResultVO confirmManualPayment(
            String orderNo, String channelTradeNo, String note, Long adminId, String ip) {
        ShopOrderEntity order = requireOrderByNo(orderNo);
        PaymentRecordEntity payment = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getOrderId, order.getId())
                .orderByDesc(PaymentRecordEntity::getId)
                .last("LIMIT 1"));
        if (payment == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "未找到支付记录");
        }
        String tradeNo = (channelTradeNo == null || channelTradeNo.isBlank())
                ? "MANUAL-" + payment.getPaymentNo()
                : channelTradeNo.trim();

        PaymentConfirmService.ConfirmResult result = paymentConfirmService.confirm(
                payment.getPaymentNo(), payment.getAmount(), tradeNo, "ADMIN_MANUAL");

        Instant now = Instant.now();
        payment.setConfirmedBy(adminId);
        payment.setUpdatedAt(now);
        paymentRecordMapper.updateById(payment);

        PaymentProofEntity pendingProof = paymentProofMapper.selectOne(new LambdaQueryWrapper<PaymentProofEntity>()
                .eq(PaymentProofEntity::getOrderId, order.getId())
                .eq(PaymentProofEntity::getReviewStatus, "PENDING")
                .orderByDesc(PaymentProofEntity::getId)
                .last("LIMIT 1"));
        if (pendingProof != null) {
            pendingProof.setReviewStatus("APPROVED");
            pendingProof.setReviewedBy(adminId);
            pendingProof.setReviewedAt(now);
            pendingProof.setUpdatedAt(now);
            paymentProofMapper.updateById(pendingProof);
        }

        auditService.record(
                adminId,
                "ORDER_CONFIRM_PAYMENT",
                "SHOP_ORDER",
                order.getOrderNo(),
                Map.of("paymentNo", payment.getPaymentNo(), "outcome", result.outcome().name(), "note", note == null ? "" : note),
                ip);

        return new ConfirmPaymentResultVO(order.getOrderNo(), payment.getPaymentNo(), result.outcome().name());
    }

    @Transactional
    public void rejectProof(String orderNo, String reason, Long adminId, String ip) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "驳回原因不能为空");
        }
        ShopOrderEntity lookup = requireOrderByNo(orderNo);
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        PaymentProofEntity proof = paymentProofMapper.selectOne(new LambdaQueryWrapper<PaymentProofEntity>()
                .eq(PaymentProofEntity::getOrderId, order.getId())
                .eq(PaymentProofEntity::getReviewStatus, "PENDING")
                .orderByDesc(PaymentProofEntity::getId)
                .last("LIMIT 1"));
        if (proof == null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "当前无待审核的付款凭证");
        }
        Instant now = Instant.now();
        proof.setReviewStatus("REJECTED");
        proof.setReviewedBy(adminId);
        proof.setReviewedAt(now);
        proof.setRejectReason(reason.trim());
        proof.setUpdatedAt(now);
        paymentProofMapper.updateById(proof);

        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);
        shopOrderMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ShopOrderEntity>()
                        .eq(ShopOrderEntity::getId, order.getId())
                        .set(ShopOrderEntity::getAttentionReason, null));

        insertStatusLog(order, order.getOrderStatus(), order.getPaymentStatus(), order.getFulfillmentStatus(),
                adminId, "Proof rejected: " + reason.trim());
        auditService.record(
                adminId,
                "ORDER_REJECT_PROOF",
                "SHOP_ORDER",
                order.getOrderNo(),
                Map.of("proofId", String.valueOf(proof.getId()), "reason", reason.trim()),
                ip);
    }

    @Transactional
    public void retryFulfillment(String orderNo, Long adminId, String ip) {
        ShopOrderEntity lookup = requireOrderByNo(orderNo);
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        if ("REFUNDING".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getOrderStatus())
                || "CANCELLED".equals(order.getOrderStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "退款中/已退款/已取消订单禁止重试发货");
        }
        if (!"PAID".equals(order.getPaymentStatus()) || !"VOUCHER".equals(order.getFulfillmentType())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅已支付的自动发卡订单支持重试发卡");
        }
        if ("DELIVERED".equals(order.getFulfillmentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "订单已完成发卡，禁止重复发卡");
        }
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, order.getSpecId())
                .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (pool == null) {
            throw new BusinessException(ErrorCode.FULFILLMENT_OUT_OF_STOCK, "未找到可用的卡密库存池");
        }
        boolean ok = adminInventoryService.fulfillSingleWaitingOrder(
                order.getId(), pool.getId(), adminId, "admin retry fulfillment");
        if (!ok) {
            throw new BusinessException(ErrorCode.FULFILLMENT_OUT_OF_STOCK, "库存不足，请先导入卡密后再重试");
        }
        auditService.record(adminId, "ORDER_RETRY_FULFILLMENT", "SHOP_ORDER", order.getOrderNo(), Map.of("poolId", String.valueOf(pool.getId())), ip);
    }

    /**
     * 兜底方式 1：管理员手动触发「重新向上游拉卡」（异步 Outbox，仍严格执行查单防重扣 + 最高进货价熔断 + 失败回落待办）。
     */
    @Transactional
    public UpstreamRetryResultVO retryUpstreamFulfillment(String orderNo, Long adminId, String ip) {
        ShopOrderEntity lookup = requireOrderByNo(orderNo);
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        if ("REFUNDING".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getOrderStatus())
                || "CANCELLED".equals(order.getOrderStatus())
                || "EXCEPTION".equals(order.getOrderStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "退款中/已退款/已取消/异常订单禁止重试上游拉卡");
        }
        if (!"PAID".equals(order.getPaymentStatus()) || !("UPSTREAM_API".equals(order.getFulfillmentType())
                || ("VOUCHER".equals(order.getFulfillmentType()) && hasUpstreamRecord(order.getId())))) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅已支付的上游 API 自动发卡订单支持重新拉卡");
        }
        if ("DELIVERED".equals(order.getFulfillmentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "订单已完成发卡，禁止重复拉卡");
        }
        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId())
                        .last("LIMIT 1 FOR UPDATE"));
        if (rec == null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "未找到上游采购记录");
        }
        if ("SUCCEEDED".equals(rec.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "上游采购已完成，禁止重复拉卡");
        }
        Instant now = Instant.now();
        // P0-2 并发互斥：拦截在途上游拉卡或活跃 Outbox 任务，防并发双扣
        if ("PROCESSING".equals(rec.getStatus())
                && rec.getLastAttemptAt() != null
                && java.time.Duration.between(rec.getLastAttemptAt(), now).getSeconds() < 90L) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "上游正在自动拉卡中，请稍候刷新结果，禁止并发重拉");
        }
        Long activeOutbox = outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                .eq(OutboxTaskEntity::getTaskType, "UPSTREAM_FULFILL")
                .eq(OutboxTaskEntity::getBusinessId, order.getOrderNo())
                .in(OutboxTaskEntity::getStatus, List.of("PENDING", "PROCESSING")));
        if (activeOutbox != null && activeOutbox > 0) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "已有进行中的上游拉卡任务，请等待其结束后再试");
        }
        String fromOrder = order.getOrderStatus();
        String fromPay = order.getPaymentStatus();
        String fromFulfill = order.getFulfillmentStatus();

        order.setOrderStatus("PAID");
        order.setFulfillmentStatus("PROCESSING");
        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);
        shopOrderMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ShopOrderEntity>()
                        .eq(ShopOrderEntity::getId, order.getId())
                        .set(ShopOrderEntity::getAttentionReason, null));

        rec.setStatus("PENDING");
        rec.setOperatorId(adminId);
        rec.setUpdatedAt(now);
        upstreamFulfillmentRecordMapper.updateById(rec);

        insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, "admin retry upstream fulfillment");

        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setIdempotencyKey("UPSTREAM_FULFILL_RETRY:" + order.getId() + ":" + UUID.randomUUID());
        task.setTaskType("UPSTREAM_FULFILL");
        task.setBusinessId(order.getOrderNo());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        try {
            task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Serialize upstream retry payload failed", ex);
        }
        task.setStatus("PENDING");
        task.setAttempts(0);
        task.setMaxAttempts(1);
        task.setNextRetryAt(now);
        task.setLastError("");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxTaskMapper.insert(task);
        outboxDispatcher.triggerAfterCommit(task.getId());

        auditService.record(
                adminId,
                "ORDER_UPSTREAM_RETRY",
                "SHOP_ORDER",
                order.getOrderNo(),
                Map.of("outboxTaskId", String.valueOf(task.getId())),
                ip);
        return new UpstreamRetryResultVO(order.getOrderNo(), String.valueOf(task.getId()), "PROCESSING");
    }

    /**
     * 兜底方式 2：管理员手动补填卡密救急（加密写入独立表 upstream_fulfillment_record，不混入本地卡密池，立即发货并邮件通知买家）。
     */
    @Transactional
    public AdminOrderDetailVO manualRescueCode(
            String orderNo, String voucherCode, String redeemUrl, String note, Long adminId, String ip) {
        if (voucherCode == null || voucherCode.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "补发卡密不能为空");
        }
        String trimmedCode = voucherCode.trim();
        if (trimmedCode.length() > 1024) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "卡密长度超限");
        }
        if (redeemUrl != null && !redeemUrl.isBlank()) {
            String u = redeemUrl.trim();
            if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("/redeem")) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "兑换地址格式非法");
            }
        }
        ShopOrderEntity lookup = requireOrderByNo(orderNo);
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        if ("REFUNDING".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getPaymentStatus())
                || "REFUNDED".equals(order.getOrderStatus())
                || "CANCELLED".equals(order.getOrderStatus())
                || "EXCEPTION".equals(order.getOrderStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "退款中/已退款/已取消/异常订单禁止补发卡密");
        }
        if (!"PAID".equals(order.getPaymentStatus()) || !("UPSTREAM_API".equals(order.getFulfillmentType())
                || ("VOUCHER".equals(order.getFulfillmentType()) && hasUpstreamRecord(order.getId())))) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅已支付的上游 API 订单支持手动补填卡密救急");
        }
        if ("DELIVERED".equals(order.getFulfillmentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "订单已完成发卡，禁止重复补发");
        }

        Instant now = Instant.now();
        byte[] cipher = aesGcmCryptoService.encrypt(trimmedCode);
        String codeHash = hmacBlindIndexService.hashNormalizedCode(trimmedCode);
        String codeMask = UpstreamChannelService.maskCode(trimmedCode);

        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId())
                        .last("LIMIT 1 FOR UPDATE"));
        // P0-2 防孤儿卡损：在途上游 HTTP 拉卡尚未结束时禁止手动补卡覆盖
        if (rec != null && "PROCESSING".equals(rec.getStatus())
                && rec.getLastAttemptAt() != null
                && java.time.Duration.between(rec.getLastAttemptAt(), now).getSeconds() < 90L) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "上游拉卡任务正在执行中，请等待其结束后再决定是否手动补卡");
        }
        boolean isNew = (rec == null);
        if (isNew) {
            rec = new UpstreamFulfillmentRecordEntity();
            rec.setOrderId(order.getId());
            rec.setOrderNo(order.getOrderNo());
            rec.setUpstreamProductId("");
            rec.setUpstreamSkuId("");
            rec.setUpstreamOrderId("");
            rec.setAttemptCount(0);
            rec.setCreatedAt(now);
        }
        rec.setSourceType("MANUAL_RESCUE");
        rec.setStatus("SUCCEEDED");
        rec.setCodeCiphertext(cipher);
        rec.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        rec.setCodeHash(codeHash);
        rec.setCodeMask(codeMask);
        rec.setRedeemUrlOverride(redeemUrl == null ? "" : redeemUrl.trim());
        rec.setFailureCode("");
        rec.setFailureMessage("");
        rec.setOperatorId(adminId);
        rec.setSucceededAt(now);
        rec.setUpdatedAt(now);
        if (isNew) {
            upstreamFulfillmentRecordMapper.insert(rec);
        } else {
            upstreamFulfillmentRecordMapper.updateById(rec);
        }

        String fromOrder = order.getOrderStatus();
        String fromPay = order.getPaymentStatus();
        String fromFulfill = order.getFulfillmentStatus();
        order.setOrderStatus("COMPLETED");
        order.setFulfillmentStatus("DELIVERED");
        order.setCompletedAt(now);
        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        if (redeemUrl != null && !redeemUrl.isBlank()) {
            order.setRedeemUrlSnapshot(redeemUrl.trim());
        }
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);
        shopOrderMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ShopOrderEntity>()
                        .eq(ShopOrderEntity::getId, order.getId())
                        .set(ShopOrderEntity::getAttentionReason, null));

        insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId,
                "admin manual rescue code" + (note == null || note.isBlank() ? "" : ": " + note.trim()));

        OutboxTaskEntity emailTask = new OutboxTaskEntity();
        emailTask.setIdempotencyKey("EMAIL:DELIVERED:" + order.getId());
        emailTask.setTaskType("SEND_EMAIL");
        emailTask.setBusinessId(order.getOrderNo());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        payload.put("templateCode", "ORDER_DELIVERED");
        try {
            emailTask.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Serialize rescue email payload failed", ex);
        }
        emailTask.setStatus("PENDING");
        emailTask.setAttempts(0);
        emailTask.setMaxAttempts(5);
        emailTask.setNextRetryAt(now);
        emailTask.setLastError("");
        emailTask.setCreatedAt(now);
        emailTask.setUpdatedAt(now);
        outboxTaskMapper.insert(emailTask);
        outboxDispatcher.triggerAfterCommit(emailTask.getId());

        auditService.record(
                adminId,
                "ORDER_MANUAL_RESCUE_CODE",
                "SHOP_ORDER",
                order.getOrderNo(),
                Map.of("codeMask", codeMask, "note", note == null ? "" : note.trim()),
                ip);
        return getOrderDetail(order.getOrderNo());
    }

    @Transactional
    public String resendDeliveryEmail(String orderNo, Long adminId, String ip) {
        ShopOrderEntity order = requireOrderByNo(orderNo);
        if (!"PAID".equals(order.getPaymentStatus()) || !"DELIVERED".equals(order.getFulfillmentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅已支付且已发货的订单支持重发交付邮件");
        }
        Instant now = Instant.now();
        String template = ("VOUCHER".equals(order.getFulfillmentType()) || "UPSTREAM_API".equals(order.getFulfillmentType()))
                ? "ORDER_DELIVERED"
                : "MANUAL_COMPLETED";
        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setIdempotencyKey("EMAIL:RESEND:" + order.getId() + ":" + UUID.randomUUID());
        task.setTaskType("SEND_EMAIL");
        task.setBusinessId(order.getOrderNo());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        payload.put("templateCode", template);
        payload.put("forceResend", true);
        try {
            task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Serialize resend outbox payload failed", ex);
        }
        task.setStatus("PENDING");
        task.setAttempts(0);
        task.setMaxAttempts(5);
        task.setNextRetryAt(now);
        task.setLastError("");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        outboxTaskMapper.insert(task);
        outboxDispatcher.triggerAfterCommit(task.getId());

        auditService.record(
                adminId,
                "ORDER_RESEND_EMAIL",
                "SHOP_ORDER",
                order.getOrderNo(),
                Map.of("outboxTaskId", String.valueOf(task.getId()), "template", template),
                ip);
        return String.valueOf(task.getId());
    }

    @Transactional
    public void cancelOrder(String orderNo, String reason, Long adminId, String ip) {
        ShopOrderEntity lookup = requireOrderByNo(orderNo);
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        if (!"PENDING_PAYMENT".equals(order.getOrderStatus()) || !"UNPAID".equals(order.getPaymentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅待付款未支付订单支持管理员取消");
        }
        Instant now = Instant.now();
        String fromOrder = order.getOrderStatus();
        String fromPay = order.getPaymentStatus();
        String fromFulfill = order.getFulfillmentStatus();

        order.setOrderStatus("CANCELLED");
        order.setPaymentStatus("EXPIRED");
        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);
        shopOrderMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ShopOrderEntity>()
                        .eq(ShopOrderEntity::getId, order.getId())
                        .set(ShopOrderEntity::getAttentionReason, null));

        String effectiveReason = (reason == null || reason.isBlank()) ? "admin cancel" : reason.trim();
        insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, effectiveReason);
        auditService.record(adminId, "ORDER_CANCEL", "SHOP_ORDER", order.getOrderNo(), Map.of("reason", effectiveReason), ip);
    }

    // ==================== Manual Work Orders ====================

    public PageData<ManualWorkOrderVO> listManualWorkOrders(String status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<ManualWorkOrderEntity> countQ = new LambdaQueryWrapper<>();
        LambdaQueryWrapper<ManualWorkOrderEntity> listQ = new LambdaQueryWrapper<>();
        countQ.ne(ManualWorkOrderEntity::getStatus, "AWAITING_PAYMENT");
        listQ.ne(ManualWorkOrderEntity::getStatus, "AWAITING_PAYMENT");
        if (status != null && !status.isBlank()) {
            countQ.eq(ManualWorkOrderEntity::getStatus, status.trim().toUpperCase());
            listQ.eq(ManualWorkOrderEntity::getStatus, status.trim().toUpperCase());
        }
        Long total = manualWorkOrderMapper.selectCount(countQ);
        listQ.orderByDesc(ManualWorkOrderEntity::getId).last("LIMIT " + safeSize + " OFFSET " + offset);

        List<ManualWorkOrderVO> records = manualWorkOrderMapper.selectList(listQ).stream()
                .map(w -> toManualWorkOrderVO(w, shopOrderMapper.selectById(w.getOrderId())))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    public ManualWorkOrderVO getManualWorkOrder(Long id) {
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (!isActionableWorkOrder(work)) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        return toManualWorkOrderVO(work, shopOrderMapper.selectById(work.getOrderId()));
    }

    public ManualSecretRevealVO revealManualSecret(Long id, Long adminId, String ip) {
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (work == null) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        if (!isActionableWorkOrder(work)) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "未付款订单工单不允许解密查看敏感资料");
        }
        ShopOrderEntity order = shopOrderMapper.selectById(work.getOrderId());
        Map<String, String> secret = Map.of();
        if (work.getSecretFieldsCiphertext() != null && !work.getSecretFieldsCiphertext().isBlank()) {
            String json = aesGcmCryptoService.decrypt(Base64.getDecoder().decode(work.getSecretFieldsCiphertext()));
            secret = parseStringMap(json);
        }
        auditService.record(
                adminId,
                "MANUAL_SECRET_REVEAL",
                "MANUAL_WORK_ORDER",
                String.valueOf(id),
                Map.of("orderNo", order == null ? "" : order.getOrderNo(), "hasSecret", !secret.isEmpty()),
                ip);
        return new ManualSecretRevealVO(String.valueOf(id), order == null ? "" : order.getOrderNo(), secret);
    }

    @Transactional
    public ManualWorkOrderVO startManualWorkOrder(Long id, Long adminId, String ip) {
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (work == null) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        if (!"PENDING".equals(work.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅 PENDING 状态工单允许接单办理");
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(work.getOrderId());
        Instant now = Instant.now();
        work.setStatus("PROCESSING");
        work.setAssignedAdminId(adminId);
        work.setStartedAt(now);
        work.setUpdatedAt(now);
        manualWorkOrderMapper.updateById(work);

        if (order != null) {
            String fromOrder = order.getOrderStatus();
            String fromPay = order.getPaymentStatus();
            String fromFulfill = order.getFulfillmentStatus();
            order.setFulfillmentStatus("PROCESSING");
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);
            insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, "manual work order started");
        }
        auditService.record(adminId, "MANUAL_WORK_START", "MANUAL_WORK_ORDER", String.valueOf(id), Map.of(), ip);
        return toManualWorkOrderVO(work, order);
    }

    @Transactional
    public ManualWorkOrderVO completeManualWorkOrder(
            Long id, String resultMessage, String internalNote, Long adminId, String ip) {
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (work == null) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        if (!"PENDING".equals(work.getStatus()) && !"PROCESSING".equals(work.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "当前工单状态不允许标记完成");
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(work.getOrderId());
        Instant now = Instant.now();
        work.setStatus("COMPLETED");
        if (work.getAssignedAdminId() == null) {
            work.setAssignedAdminId(adminId);
        }
        if (work.getStartedAt() == null) {
            work.setStartedAt(now);
        }
        work.setResultMessage(resultMessage == null ? "" : resultMessage.trim());
        if (internalNote != null) {
            work.setInternalNote(internalNote.trim());
        }
        work.setCompletedAt(now);
        work.setUpdatedAt(now);
        manualWorkOrderMapper.updateById(work);

        if (order != null) {
            String fromOrder = order.getOrderStatus();
            String fromPay = order.getPaymentStatus();
            String fromFulfill = order.getFulfillmentStatus();
            order.setOrderStatus("COMPLETED");
            order.setFulfillmentStatus("DELIVERED");
            order.setCompletedAt(now);
            order.setNeedsAttention(0);
            order.setAttentionReason(null);
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);
            insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, "manual work order completed");

            OutboxTaskEntity task = new OutboxTaskEntity();
            task.setIdempotencyKey("EMAIL:MANUAL_COMPLETED:" + order.getId());
            task.setTaskType("SEND_EMAIL");
            task.setBusinessId(order.getOrderNo());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("orderId", order.getId());
            payload.put("orderNo", order.getOrderNo());
            payload.put("templateCode", "MANUAL_COMPLETED");
            try {
                task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
            } catch (Exception ex) {
                throw new IllegalStateException("Serialize manual complete outbox failed", ex);
            }
            task.setStatus("PENDING");
            task.setAttempts(0);
            task.setMaxAttempts(5);
            task.setNextRetryAt(now);
            task.setLastError("");
            task.setCreatedAt(now);
            task.setUpdatedAt(now);
            outboxTaskMapper.insert(task);
            outboxDispatcher.triggerAfterCommit(task.getId());
        }

        auditService.record(adminId, "MANUAL_WORK_COMPLETE", "MANUAL_WORK_ORDER", String.valueOf(id), Map.of(), ip);
        return toManualWorkOrderVO(work, order);
    }

    @Transactional
    public ManualWorkOrderVO failManualWorkOrder(
            Long id, String failureReason, String internalNote, Long adminId, String ip) {
        if (failureReason == null || failureReason.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "失败原因不能为空");
        }
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (work == null) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        if ("COMPLETED".equals(work.getStatus()) || "AWAITING_PAYMENT".equals(work.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "当前工单状态不允许标记失败");
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(work.getOrderId());
        Instant now = Instant.now();
        work.setStatus("FAILED");
        work.setFailureReason(failureReason.trim());
        if (internalNote != null) {
            work.setInternalNote(internalNote.trim());
        }
        work.setUpdatedAt(now);
        manualWorkOrderMapper.updateById(work);

        if (order != null) {
            String fromOrder = order.getOrderStatus();
            String fromPay = order.getPaymentStatus();
            String fromFulfill = order.getFulfillmentStatus();
            order.setFulfillmentStatus("FAILED");
            order.setNeedsAttention(1);
            order.setAttentionReason("FULFILLMENT_FAILED");
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);
            insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, "manual work failed: " + failureReason.trim());
        }

        auditService.record(adminId, "MANUAL_WORK_FAIL", "MANUAL_WORK_ORDER", String.valueOf(id), Map.of("reason", failureReason.trim()), ip);
        return toManualWorkOrderVO(work, order);
    }

    @Transactional
    public ManualWorkOrderVO wipeManualSecret(Long id, Long adminId, String ip) {
        ManualWorkOrderEntity work = manualWorkOrderMapper.selectById(id);
        if (work == null) {
            throw new BusinessException(ErrorCode.WORK_ORDER_NOT_FOUND);
        }
        if (!isActionableWorkOrder(work)) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "未付款订单工单不允许擦除敏感资料");
        }
        Instant now = Instant.now();
        manualWorkOrderMapper.update(
                null,
                new LambdaUpdateWrapper<ManualWorkOrderEntity>()
                        .eq(ManualWorkOrderEntity::getId, id)
                        .set(ManualWorkOrderEntity::getSecretFieldsCiphertext, null)
                        .set(ManualWorkOrderEntity::getSecretWipedAt, now)
                        .set(ManualWorkOrderEntity::getUpdatedAt, now));
        work.setSecretFieldsCiphertext(null);
        work.setSecretWipedAt(now);
        work.setUpdatedAt(now);
        auditService.record(adminId, "MANUAL_SECRET_WIPE", "MANUAL_WORK_ORDER", String.valueOf(id), Map.of(), ip);
        return toManualWorkOrderVO(work, shopOrderMapper.selectById(work.getOrderId()));
    }

    // ==================== Helpers ====================

    private ShopOrderEntity requireOrderByNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        ShopOrderEntity order = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, orderNo.trim())
                .last("LIMIT 1"));
        if (order == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    private LambdaQueryWrapper<ShopOrderEntity> buildOrderFilter(
            String orderNo,
            String email,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            String fulfillmentType,
            Boolean needsAttention,
            String attentionReason,
            Instant from,
            Instant to) {
        LambdaQueryWrapper<ShopOrderEntity> q = new LambdaQueryWrapper<>();
        if (orderNo != null && !orderNo.isBlank()) {
            q.eq(ShopOrderEntity::getOrderNo, orderNo.trim());
        }
        if (email != null && !email.isBlank()) {
            q.like(ShopOrderEntity::getEmail, email.trim().toLowerCase());
        }
        if (orderStatus != null && !orderStatus.isBlank()) {
            q.eq(ShopOrderEntity::getOrderStatus, orderStatus.trim().toUpperCase());
        }
        if (paymentStatus != null && !paymentStatus.isBlank()) {
            q.eq(ShopOrderEntity::getPaymentStatus, paymentStatus.trim().toUpperCase());
        }
        if (fulfillmentStatus != null && !fulfillmentStatus.isBlank()) {
            q.eq(ShopOrderEntity::getFulfillmentStatus, fulfillmentStatus.trim().toUpperCase());
        }
        String normalizedFulfillmentType = normalizeFulfillmentTypeFilter(fulfillmentType);
        if (normalizedFulfillmentType != null) {
            q.eq(ShopOrderEntity::getFulfillmentType, normalizedFulfillmentType);
        }
        if (needsAttention != null) {
            q.eq(ShopOrderEntity::getNeedsAttention, needsAttention ? 1 : 0);
        }
        if (attentionReason != null && !attentionReason.isBlank()) {
            List<String> reasons = java.util.Arrays.stream(attentionReason.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(String::toUpperCase)
                    .toList();
            if (reasons.size() == 1) {
                q.eq(ShopOrderEntity::getAttentionReason, reasons.get(0));
            } else if (reasons.size() > 1) {
                q.in(ShopOrderEntity::getAttentionReason, reasons);
            }
        }
        if (from != null) {
            q.ge(ShopOrderEntity::getCreatedAt, from);
        }
        if (to != null) {
            q.le(ShopOrderEntity::getCreatedAt, to);
        }
        return q;
    }

    private static String normalizeFulfillmentTypeFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase();
        if ("AUTO_VOUCHER".equals(upper) || "VOUCHER".equals(upper)) {
            return "VOUCHER";
        }
        if ("MANUAL_RECHARGE".equals(upper) || "MANUAL".equals(upper)) {
            return "MANUAL";
        }
        return upper;
    }

    private List<AdminOrderSummaryVO> toOrderSummaries(List<ShopOrderEntity> orders) {
        if (orders == null || orders.isEmpty()) {
            return List.of();
        }
        List<Long> manualOrderIds = orders.stream()
                .filter(o -> "MANUAL".equalsIgnoreCase(o.getFulfillmentType()))
                .map(ShopOrderEntity::getId)
                .toList();
        Map<Long, ManualWorkOrderEntity> workByOrderId = manualOrderIds.isEmpty()
                ? Map.of()
                : manualWorkOrderMapper.selectList(
                                new LambdaQueryWrapper<ManualWorkOrderEntity>()
                                        .in(ManualWorkOrderEntity::getOrderId, manualOrderIds))
                        .stream()
                        .filter(AdminOrderService::isActionableWorkOrder)
                        .collect(Collectors.toMap(
                                ManualWorkOrderEntity::getOrderId,
                                Function.identity(),
                                (a, b) -> a));
        return orders.stream()
                .map(o -> toOrderSummary(o, workByOrderId.get(o.getId())))
                .toList();
    }

    private static boolean isActionableWorkOrder(ManualWorkOrderEntity work) {
        return work != null && !"AWAITING_PAYMENT".equalsIgnoreCase(work.getStatus());
    }

    private AdminOrderSummaryVO toOrderSummary(ShopOrderEntity o, ManualWorkOrderEntity work) {
        return new AdminOrderSummaryVO(
                String.valueOf(o.getId()),
                o.getOrderNo(),
                o.getEmail(),
                o.getProductNameSnapshot(),
                o.getSpecNameSnapshot(),
                o.getFulfillmentNameSnapshot(),
                o.getFulfillmentType(),
                formatMoney(o.getTotalAmount()),
                o.getCurrency(),
                o.getOrderStatus(),
                o.getPaymentStatus(),
                o.getFulfillmentStatus(),
                o.getNeedsAttention() != null && o.getNeedsAttention() == 1,
                o.getAttentionReason(),
                o.getProofSubmittedAt(),
                o.getVoucherViewedAt(),
                o.getDeliveryEmailSentAt(),
                o.getPaidAt(),
                o.getCompletedAt(),
                o.getExpiredAt(),
                o.getCreatedAt(),
                work == null ? null : String.valueOf(work.getId()),
                work == null ? null : work.getStatus(),
                work != null && work.getSecretFieldsCiphertext() != null && !work.getSecretFieldsCiphertext().isBlank(),
                work == null ? null : work.getSecretWipedAt(),
                work == null ? Map.of() : parseStringMap(work.getPublicFieldsJson()),
                deliverySourceForSummary(o, work));
    }

    private String deliverySourceForSummary(ShopOrderEntity order, ManualWorkOrderEntity work) {
        if ("VOUCHER".equals(order.getFulfillmentType())) {
            Long local = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                    .eq(VoucherCodeEntity::getOrderId, order.getId()).eq(VoucherCodeEntity::getStatus, "DELIVERED"));
            if (local != null && local > 0) return "LOCAL_POOL";
        }
        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId()).eq(UpstreamFulfillmentRecordEntity::getStatus, "SUCCEEDED").last("LIMIT 1"));
        return rec == null || !"SUCCEEDED".equals(rec.getStatus()) ? "NONE"
                : ("MANUAL_RESCUE".equals(rec.getSourceType()) ? "MANUAL_RESCUE" : "UPSTREAM_API");
    }

    private boolean hasUpstreamRecord(Long orderId) {
        return upstreamFulfillmentRecordMapper.selectCount(new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                .eq(UpstreamFulfillmentRecordEntity::getOrderId, orderId)) > 0;
    }

    private ManualWorkOrderVO toManualWorkOrderVO(ManualWorkOrderEntity w, ShopOrderEntity order) {
        return new ManualWorkOrderVO(
                String.valueOf(w.getId()),
                String.valueOf(w.getOrderId()),
                order == null ? "" : order.getOrderNo(),
                order == null ? "" : order.getEmail(),
                order == null ? "" : order.getProductNameSnapshot(),
                order == null ? "" : order.getSpecNameSnapshot(),
                parseStringMap(w.getPublicFieldsJson()),
                w.getSecretFieldsCiphertext() != null && !w.getSecretFieldsCiphertext().isBlank(),
                w.getSecretWipedAt(),
                w.getStatus(),
                w.getAssignedAdminId() == null ? null : String.valueOf(w.getAssignedAdminId()),
                w.getResultMessage(),
                w.getFailureReason(),
                w.getInternalNote(),
                w.getStartedAt(),
                w.getCompletedAt(),
                w.getCreatedAt(),
                w.getUpdatedAt());
    }

    private void insertStatusLog(
            ShopOrderEntity order,
            String fromOrder,
            String fromPay,
            String fromFulfill,
            Long adminId,
            String reason) {
        OrderStatusLogEntity log = new OrderStatusLogEntity();
        log.setOrderId(order.getId());
        log.setFromOrderStatus(fromOrder);
        log.setToOrderStatus(order.getOrderStatus());
        log.setFromPaymentStatus(fromPay);
        log.setToPaymentStatus(order.getPaymentStatus());
        log.setFromFulfillmentStatus(fromFulfill);
        log.setToFulfillmentStatus(order.getFulfillmentStatus());
        log.setSource("ADMIN");
        log.setOperatorId(adminId);
        log.setReason(reason);
        log.setTraceId(TraceIdFilter.currentTraceId());
        log.setCreatedAt(Instant.now());
        orderStatusLogMapper.insert(log);
    }

    private static Map<String, String> parseStringMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return OBJECT_MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static String formatMoney(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
