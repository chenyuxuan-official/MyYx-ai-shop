package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.core.site.SiteConfigService;
import cn.mayouye.shop.core.site.SiteConfigVO;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.FileAssetEntity;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentCallbackLogEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.RefundRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SiteSettingEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.FileAssetMapper;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentCallbackLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.RefundRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SiteSettingMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import cn.mayouye.shop.paymentgateway.PaymentGatewayAdapter;
import cn.mayouye.shop.paymentgateway.PaymentQuery;
import cn.mayouye.shop.paymentgateway.RefundResult;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 管理端支付配置、流水查单、二次确认退款风控、文件上传/读取、站点配置与运维总览服务（API v0.3 §6.5 & §6.6）。
 */
@Service
public class AdminPaymentAndOpsService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Set<String> ALLOWED_IMAGE_MIME = Set.of("image/png", "image/jpeg", "image/webp");
    private static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    private static final String REFUND_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter ISO_DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    public record PaymentMethodAdminVO(
            String id,
            String name,
            String channelType,
            String providerCode,
            String subChannel,
            String description,
            boolean active,
            int sortOrder,
            String gatewayBaseUrl,
            String gatewayPidMasked,
            boolean gatewayKeyConfigured,
            String gatewayCid,
            String checkoutMode,
            boolean originalRefundEnabled,
            String manualQrFileKey,
            String manualQrPublicUrl,
            String manualQrReceiverName,
            String manualQrInstructions,
            Instant updatedAt) {}

    public record PaymentMethodUpdateCommand(
            String name,
            String description,
            Boolean active,
            Integer sortOrder) {}

    public record GatewayConfigCommand(
            String gatewayBaseUrl,
            String pid,
            String key,
            String cid,
            String checkoutMode,
            Boolean originalRefundEnabled) {}

    public record ManualQrConfigCommand(
            String qrFileKey,
            String receiverName,
            String instructions) {}

    public record CallbackLogItemVO(
            String id,
            String channelType,
            String providerCode,
            String paymentNo,
            String channelTradeNo,
            String callbackAmount,
            boolean signatureValid,
            boolean amountValid,
            String processResult,
            String failureReason,
            String payloadRedacted,
            String traceId,
            Instant receivedAt) {}

    public record AdminPaymentRecordVO(
            String id,
            String orderId,
            String orderNo,
            String paymentNo,
            String channelType,
            String providerCode,
            String channelTradeNo,
            String amount,
            String paidAmount,
            String status,
            String confirmedBy,
            Instant paidAt,
            Instant expiredAt,
            Instant createdAt,
            List<CallbackLogItemVO> callbacks) {}

    public record PaymentSyncResultVO(
            String paymentNo,
            String orderNo,
            String gatewayState,
            String confirmOutcome) {}

    public record AdminRefundVO(
            String id,
            String refundNo,
            String orderId,
            String orderNo,
            String paymentRecordId,
            String refundMode,
            String channelRefundNo,
            String amount,
            String currency,
            String status,
            String reason,
            boolean highRiskVoucherExposed,
            String requestedBy,
            String confirmedBy,
            Instant confirmedAt,
            Instant succeededAt,
            String failureReason,
            Instant createdAt) {}

    public record CreateRefundCommand(
            String reason,
            String refundMode,
            boolean highRiskAcknowledged) {}

    public record UploadedFileVO(
            String fileKey,
            String publicUrl,
            String visibility,
            String contentType,
            long sizeBytes) {}

    public record StoredFileResource(
            String fileKey,
            String contentType,
            byte[] content) {}

    public record AdminSiteConfigVO(
            String siteName,
            String announcement,
            SiteConfigVO.SupportContactVO supportContact,
            List<String> upcomingBrands,
            String ownerAlertEmail) {}

    public record UpdateSiteConfigCommand(
            String siteName,
            String announcement,
            String supportTg,
            String supportWechat,
            String supportEmail,
            String supportHours,
            List<String> upcomingBrands,
            String ownerAlertEmail) {

        public UpdateSiteConfigCommand(
                String siteName,
                String announcement,
                String supportTg,
                String supportWechat,
                String supportEmail,
                String supportHours,
                List<String> upcomingBrands) {
            this(siteName, announcement, supportTg, supportWechat, supportEmail, supportHours, upcomingBrands, null);
        }
    }

    public record OutboxTaskVO(
            String id,
            String idempotencyKey,
            String taskType,
            String businessId,
            String status,
            int attempts,
            int maxAttempts,
            Instant nextRetryAt,
            String lastError,
            Instant createdAt,
            Instant updatedAt) {}

    public record DailyTrendVO(
            String date,
            long paidAmountCents,
            String paidAmount,
            int paidOrderCount,
            int totalOrderCount) {}

    public record FulfillmentBreakdownVO(
            String fulfillmentType,
            String label,
            int totalOrderCount,
            int paidOrderCount,
            long paidAmountCents,
            String paidAmount) {}

    public record SpecStockLevelVO(
            String specId,
            String poolId,
            String brandName,
            String specName,
            String poolName,
            int availableCount,
            int lowStockThreshold,
            String stockLevel) {}

    public record DashboardSummaryVO(
            int todayOrderCount,
            int todayPaidOrderCount,
            String todayPaidRevenue,
            int totalPaidOrderCount,
            String totalPaidRevenue,
            int pendingAttentionCount,
            Map<String, Integer> attentionByReason,
            int lowStockPoolCount,
            int failedOutboxCount,
            int pendingOutboxCount,
            List<DailyTrendVO> dailyTrends,
            List<FulfillmentBreakdownVO> fulfillmentBreakdown,
            List<SpecStockLevelVO> specStockLevels) {}

    private final PaymentMethodMapper paymentMethodMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentCallbackLogMapper paymentCallbackLogMapper;
    private final ShopOrderMapper shopOrderMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final RefundRecordMapper refundRecordMapper;
    private final FileAssetMapper fileAssetMapper;
    private final SiteSettingMapper siteSettingMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final ProductSpecMapper productSpecMapper;
    private final ProductBrandMapper productBrandMapper;
    private final SiteConfigService siteConfigService;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final PaymentConfirmService paymentConfirmService;
    private final OutboxDispatcher outboxDispatcher;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final AdminAuditService auditService;
    private final Path localStorageRoot;
    private final SecureRandom secureRandom = new SecureRandom();

    public AdminPaymentAndOpsService(
            PaymentMethodMapper paymentMethodMapper,
            PaymentRecordMapper paymentRecordMapper,
            PaymentCallbackLogMapper paymentCallbackLogMapper,
            ShopOrderMapper shopOrderMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            RefundRecordMapper refundRecordMapper,
            FileAssetMapper fileAssetMapper,
            SiteSettingMapper siteSettingMapper,
            OutboxTaskMapper outboxTaskMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            ProductSpecMapper productSpecMapper,
            ProductBrandMapper productBrandMapper,
            SiteConfigService siteConfigService,
            PaymentGatewayRegistry paymentGatewayRegistry,
            PaymentConfirmService paymentConfirmService,
            OutboxDispatcher outboxDispatcher,
            AesGcmCryptoService aesGcmCryptoService,
            AdminAuditService auditService,
            @Value("${shop.storage.local-root:./data/uploads}") String localRoot) {
        this.paymentMethodMapper = paymentMethodMapper;
        this.paymentRecordMapper = paymentRecordMapper;
        this.paymentCallbackLogMapper = paymentCallbackLogMapper;
        this.shopOrderMapper = shopOrderMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.refundRecordMapper = refundRecordMapper;
        this.fileAssetMapper = fileAssetMapper;
        this.siteSettingMapper = siteSettingMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.productSpecMapper = productSpecMapper;
        this.productBrandMapper = productBrandMapper;
        this.siteConfigService = siteConfigService;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.paymentConfirmService = paymentConfirmService;
        this.outboxDispatcher = outboxDispatcher;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.auditService = auditService;
        this.localStorageRoot = Path.of(localRoot).toAbsolutePath().normalize();
    }

    // ==================== Payment Methods ====================

    public List<PaymentMethodAdminVO> listPaymentMethods() {
        return paymentMethodMapper.selectList(new LambdaQueryWrapper<PaymentMethodEntity>()
                        .orderByAsc(PaymentMethodEntity::getSortOrder)
                        .orderByAsc(PaymentMethodEntity::getId))
                .stream()
                .map(this::toPaymentMethodVO)
                .toList();
    }

    @Transactional
    public PaymentMethodAdminVO updatePaymentMethod(
            Long id, PaymentMethodUpdateCommand cmd, Long adminId, String ip) {
        PaymentMethodEntity pm = paymentMethodMapper.selectById(id);
        if (pm == null) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "支付方式不存在");
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            pm.setName(cmd.name().trim());
        }
        if (cmd.description() != null) {
            pm.setDescription(cmd.description().trim());
        }
        if (cmd.active() != null) {
            pm.setIsActive(cmd.active() ? 1 : 0);
        }
        if (cmd.sortOrder() != null) {
            pm.setSortOrder(cmd.sortOrder());
        }
        pm.setUpdatedAt(Instant.now());
        paymentMethodMapper.updateById(pm);
        auditService.record(
                adminId,
                "PAYMENT_METHOD_UPDATE",
                "PAYMENT_METHOD",
                String.valueOf(id),
                Map.of("name", pm.getName(), "active", pm.getIsActive() == 1, "channelType", pm.getChannelType()),
                ip);
        return toPaymentMethodVO(pm);
    }

    @Transactional
    public PaymentMethodAdminVO updateGatewayConfig(
            Long id, GatewayConfigCommand cmd, Long adminId, String ip) {
        PaymentMethodEntity pm = paymentMethodMapper.selectById(id);
        if (pm == null) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "支付方式不存在");
        }
        if (!"AGGREGATE_PAY".equals(pm.getChannelType())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "仅聚合支付渠道支持网关配置");
        }
        Map<String, Object> existing = decryptConfigMap(pm.getConfigCiphertext());
        Map<String, Object> updated = new LinkedHashMap<>(existing);
        if (cmd.gatewayBaseUrl() != null && !cmd.gatewayBaseUrl().isBlank()) {
            updated.put("gatewayBaseUrl", validateGatewayBaseUrl(cmd.gatewayBaseUrl()));
        }
        if (cmd.pid() != null && !cmd.pid().isBlank()) {
            updated.put("pid", cmd.pid().trim());
        }
        if (cmd.key() != null && !cmd.key().isBlank()) {
            updated.put("key", cmd.key().trim());
        }
        if (cmd.cid() != null) {
            updated.put("cid", cmd.cid().trim());
        }
        if (cmd.checkoutMode() != null && !cmd.checkoutMode().isBlank()) {
            updated.put("checkoutMode", cmd.checkoutMode().trim().toUpperCase());
        }
        if (cmd.originalRefundEnabled() != null) {
            updated.put("originalRefundEnabled", cmd.originalRefundEnabled());
        }

        pm.setConfigCiphertext(encryptConfigMap(updated));
        pm.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        pm.setUpdatedAt(Instant.now());
        paymentMethodMapper.updateById(pm);

        if ("ZPAY".equalsIgnoreCase(pm.getProviderCode())) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        paymentGatewayRegistry.refreshZPayFromDb();
                    }
                });
            } else {
                paymentGatewayRegistry.refreshZPayFromDb();
            }
        }

        auditService.record(
                adminId,
                "PAYMENT_GATEWAY_CONFIG_UPDATE",
                "PAYMENT_METHOD",
                String.valueOf(id),
                Map.of(
                        "gatewayBaseUrl", String.valueOf(updated.getOrDefault("gatewayBaseUrl", "")),
                        "pidMasked", maskSecret(String.valueOf(updated.getOrDefault("pid", ""))),
                        "keyUpdated", cmd.key() != null && !cmd.key().isBlank()),
                ip);
        return toPaymentMethodVO(pm);
    }

    @Transactional
    public PaymentMethodAdminVO updateManualQrConfig(
            Long id, ManualQrConfigCommand cmd, Long adminId, String ip) {
        PaymentMethodEntity pm = paymentMethodMapper.selectById(id);
        if (pm == null) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "支付方式不存在");
        }
        if (!"MANUAL_QR".equals(pm.getChannelType())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "仅人工收款码渠道支持收款码配置");
        }
        Map<String, Object> cfg = new LinkedHashMap<>(decryptConfigMap(pm.getConfigCiphertext()));
        if (cmd.qrFileKey() != null) {
            String fk = cmd.qrFileKey().trim();
            cfg.put("qrFileKey", fk);
            cfg.put("qrCodePublicUrl", fk.isEmpty() ? "" : "/api/shop/files/" + fk);
        }
        if (cmd.receiverName() != null) {
            cfg.put("receiverName", cmd.receiverName().trim());
        }
        if (cmd.instructions() != null) {
            cfg.put("instructions", cmd.instructions().trim());
        }
        pm.setConfigCiphertext(encryptConfigMap(cfg));
        pm.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        pm.setUpdatedAt(Instant.now());
        paymentMethodMapper.updateById(pm);

        auditService.record(
                adminId,
                "PAYMENT_MANUAL_QR_CONFIG_UPDATE",
                "PAYMENT_METHOD",
                String.valueOf(id),
                Map.of("qrFileKey", String.valueOf(cfg.getOrDefault("qrFileKey", ""))),
                ip);
        return toPaymentMethodVO(pm);
    }

    // ==================== Payment Records & Active Sync ====================

    public PageData<AdminPaymentRecordVO> listPaymentRecords(
            String orderNo, String paymentNo, String status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        Long orderIdFilter = null;
        if (orderNo != null && !orderNo.isBlank()) {
            ShopOrderEntity o = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getOrderNo, orderNo.trim())
                    .last("LIMIT 1"));
            if (o == null) {
                return PageData.of(List.of(), safePage, safeSize, 0L);
            }
            orderIdFilter = o.getId();
        }

        LambdaQueryWrapper<PaymentRecordEntity> countQ = buildPaymentFilter(orderIdFilter, paymentNo, status);
        Long total = paymentRecordMapper.selectCount(countQ);
        LambdaQueryWrapper<PaymentRecordEntity> listQ = buildPaymentFilter(orderIdFilter, paymentNo, status)
                .orderByDesc(PaymentRecordEntity::getId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);

        List<AdminPaymentRecordVO> records = paymentRecordMapper.selectList(listQ).stream()
                .map(this::toAdminPaymentRecordVO)
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    public PaymentSyncResultVO syncPayment(String paymentNo, Long adminId, String ip) {
        if (paymentNo == null || paymentNo.isBlank()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "支付流水号不能为空");
        }
        PaymentRecordEntity payment = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim())
                .last("LIMIT 1"));
        if (payment == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "支付记录不存在");
        }
        ShopOrderEntity order = shopOrderMapper.selectById(payment.getOrderId());
        String orderNo = order == null ? "" : order.getOrderNo();

        if ("PAID".equals(payment.getStatus())) {
            return new PaymentSyncResultVO(payment.getPaymentNo(), orderNo, "PAID", "DUPLICATE");
        }
        if (!"AGGREGATE_PAY".equals(payment.getChannelType())) {
            throw new BusinessException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "人工收款码渠道不支持上游自动查单");
        }

        PaymentGatewayAdapter adapter = paymentGatewayRegistry.find(payment.getProviderCode())
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "未注册的支付渠道: " + payment.getProviderCode()));
        PaymentQuery query = adapter.query(payment.getPaymentNo());
        String gatewayState;
        if (!query.querySucceeded()) {
            gatewayState = query.orderNotFound() ? "NOT_FOUND" : "UNKNOWN";
        } else if (query.refunded()) {
            gatewayState = "REFUNDED";
        } else if (query.paid()) {
            gatewayState = "PAID";
        } else {
            gatewayState = "UNPAID";
        }
        String outcome = "NO_CHANGE";
        if (query.querySucceeded() && query.paid()) {
            BigDecimal paidAmount = query.paidAmount() == null ? payment.getAmount() : query.paidAmount();
            PaymentConfirmService.ConfirmResult res = paymentConfirmService.confirm(
                    payment.getPaymentNo(), paidAmount, query.channelTradeNo(), "ADMIN_SYNC");
            outcome = res.outcome().name();
        }

        auditService.record(
                adminId,
                "PAYMENT_ACTIVE_SYNC",
                "PAYMENT_RECORD",
                payment.getPaymentNo(),
                Map.of("gatewayState", gatewayState, "outcome", outcome),
                ip);
        return new PaymentSyncResultVO(payment.getPaymentNo(), orderNo, gatewayState, outcome);
    }

    // ==================== Refunds & High-Risk Review ====================

    public PageData<AdminRefundVO> listRefunds(String orderNo, String status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        Long orderIdFilter = null;
        if (orderNo != null && !orderNo.isBlank()) {
            ShopOrderEntity o = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getOrderNo, orderNo.trim())
                    .last("LIMIT 1"));
            if (o == null) {
                return PageData.of(List.of(), safePage, safeSize, 0L);
            }
            orderIdFilter = o.getId();
        }

        LambdaQueryWrapper<RefundRecordEntity> countQ = buildRefundFilter(orderIdFilter, status);
        Long total = refundRecordMapper.selectCount(countQ);
        LambdaQueryWrapper<RefundRecordEntity> listQ = buildRefundFilter(orderIdFilter, status)
                .orderByDesc(RefundRecordEntity::getId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);

        List<AdminRefundVO> records = refundRecordMapper.selectList(listQ).stream()
                .map(r -> toRefundVO(r, shopOrderMapper.selectById(r.getOrderId())))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    @Transactional
    public AdminRefundVO createRefund(
            String orderNo,
            String idempotencyKey,
            CreateRefundCommand cmd,
            Long adminId,
            String ip) {
        if (cmd == null || cmd.reason() == null || cmd.reason().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "退款原因不能为空");
        }
        String idemKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? "REFUND-" + UUID.randomUUID()
                : idempotencyKey.trim();

        RefundRecordEntity existing = refundRecordMapper.selectOne(new LambdaQueryWrapper<RefundRecordEntity>()
                .eq(RefundRecordEntity::getIdempotencyKey, idemKey)
                .last("LIMIT 1"));
        if (existing != null) {
            return toRefundVO(existing, shopOrderMapper.selectById(existing.getOrderId()));
        }

        ShopOrderEntity lookup = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, orderNo.trim())
                .last("LIMIT 1"));
        if (lookup == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(lookup.getId());
        if (!"PAID".equals(order.getPaymentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅已支付订单支持申请退款");
        }

        Long activeRefunds = refundRecordMapper.selectCount(new LambdaQueryWrapper<RefundRecordEntity>()
                .eq(RefundRecordEntity::getOrderId, order.getId())
                .in(RefundRecordEntity::getStatus, List.of("PENDING_CONFIRM", "PROCESSING", "SUCCEEDED")));
        if (activeRefunds != null && activeRefunds > 0) {
            throw new BusinessException(ErrorCode.REFUND_PROCESSING, "该订单已有进行中或已完成的退款记录");
        }

        // ADR-07 v2 硬红线：已显密或已发送卡密邮件均触发高危售后人工复核拦截（70004）
        boolean highRisk = order.getVoucherViewedAt() != null || order.getDeliveryEmailSentAt() != null;
        if (highRisk && !cmd.highRiskAcknowledged()) {
            throw new BusinessException(
                    ErrorCode.REFUND_HIGH_RISK_REVIEW,
                    "该订单卡密已展示或已邮件送达，须人工售后复核并显式确认后方可创建退款申请");
        }

        PaymentRecordEntity paidPayment = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getOrderId, order.getId())
                .eq(PaymentRecordEntity::getStatus, "PAID")
                .orderByDesc(PaymentRecordEntity::getId)
                .last("LIMIT 1"));
        if (paidPayment == null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "未找到已支付流水记录");
        }

        String mode = (cmd.refundMode() == null || cmd.refundMode().isBlank())
                ? "OFFLINE_RECORD"
                : cmd.refundMode().trim().toUpperCase();
        if (!Set.of("ORIGINAL_ROUTE", "OFFLINE_RECORD").contains(mode)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "退款方式仅支持 ORIGINAL_ROUTE 或 OFFLINE_RECORD");
        }

        Instant now = Instant.now();
        RefundRecordEntity refund = new RefundRecordEntity();
        refund.setRefundNo(generateRefundNo(now));
        refund.setIdempotencyKey(idemKey);
        refund.setOrderId(order.getId());
        refund.setPaymentRecordId(paidPayment.getId());
        refund.setRefundMode(mode);
        refund.setAmount(order.getTotalAmount());
        refund.setCurrency(order.getCurrency());
        refund.setStatus("PENDING_CONFIRM");
        refund.setReason(cmd.reason().trim());
        refund.setRequestedBy(adminId);
        refund.setFailureReason("");
        refund.setCreatedAt(now);
        refund.setUpdatedAt(now);
        refundRecordMapper.insert(refund);

        String fromOrder = order.getOrderStatus();
        String fromPay = order.getPaymentStatus();
        String fromFulfill = order.getFulfillmentStatus();
        order.setPaymentStatus("REFUNDING");
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);
        insertStatusLog(order, fromOrder, fromPay, fromFulfill, adminId, "Refund requested: " + refund.getRefundNo());

        auditService.record(
                adminId,
                "REFUND_CREATE",
                "REFUND_RECORD",
                String.valueOf(refund.getId()),
                Map.of("orderNo", order.getOrderNo(), "refundMode", mode, "highRisk", highRisk),
                ip);
        return toRefundVO(refund, order);
    }

    @Transactional
    public AdminRefundVO confirmRefund(Long refundId, String note, Long adminId, String ip) {
        RefundRecordEntity refund = refundRecordMapper.selectById(refundId);
        if (refund == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "退款记录不存在");
        }
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(refund.getOrderId());
        if (order == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        if ("SUCCEEDED".equals(refund.getStatus())) {
            return toRefundVO(refund, order);
        }
        if (!"PENDING_CONFIRM".equals(refund.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "当前退款状态不允许二次确认: " + refund.getStatus());
        }

        PaymentRecordEntity payment = paymentRecordMapper.selectById(refund.getPaymentRecordId());
        Instant now = Instant.now();
        refund.setConfirmedBy(adminId);
        refund.setConfirmedAt(now);

        if ("ORIGINAL_ROUTE".equals(refund.getRefundMode())
                && payment != null
                && "AGGREGATE_PAY".equals(payment.getChannelType())) {
            PaymentGatewayAdapter adapter = paymentGatewayRegistry.find(payment.getProviderCode())
                    .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "未注册的支付渠道"));
            RefundResult gatewayRes = adapter.refund(
                    payment.getPaymentNo(), payment.getAmount(), refund.getAmount());
            if ("PROCESSING".equals(gatewayRes.status())) {
                refund.setRefundMode(gatewayRes.refundMode() == null || gatewayRes.refundMode().isBlank()
                        ? "GATEWAY_ORIGINAL"
                        : gatewayRes.refundMode());
                refund.setStatus("PROCESSING");
                refund.setFailureReason(gatewayRes.message() == null ? "gateway refund outcome unknown" : gatewayRes.message());
                refund.setUpdatedAt(now);
                refundRecordMapper.updateById(refund);

                order.setNeedsAttention(1);
                order.setAttentionReason("REFUND_FAILED");
                order.setUpdatedAt(now);
                shopOrderMapper.updateById(order);

                auditService.record(
                        adminId,
                        "REFUND_CONFIRM_PROCESSING",
                        "REFUND_RECORD",
                        String.valueOf(refundId),
                        Map.of("orderNo", order.getOrderNo(), "reason", refund.getFailureReason()),
                        ip);
                return toRefundVO(refund, order);
            }
            if (!"SUCCEEDED".equals(gatewayRes.status())) {
                refund.setStatus("FAILED");
                refund.setFailureReason(gatewayRes.message() == null ? "gateway refund failed" : gatewayRes.message());
                refund.setUpdatedAt(now);
                refundRecordMapper.updateById(refund);

                // 原路退款失败恢复订单支付状态并打待处理标记
                order.setPaymentStatus("PAID");
                order.setNeedsAttention(1);
                order.setAttentionReason("REFUND_FAILED");
                order.setUpdatedAt(now);
                shopOrderMapper.updateById(order);

                auditService.record(
                        adminId,
                        "REFUND_CONFIRM_FAILED",
                        "REFUND_RECORD",
                        String.valueOf(refundId),
                        Map.of("orderNo", order.getOrderNo(), "reason", refund.getFailureReason()),
                        ip);
                throw new BusinessException(ErrorCode.REFUND_FAILED, refund.getFailureReason());
            }
            if (gatewayRes.refundMode() != null && !gatewayRes.refundMode().isBlank()) {
                refund.setRefundMode(gatewayRes.refundMode());
            }
            refund.setChannelRefundNo("GW-" + refund.getRefundNo());
        } else {
            refund.setRefundMode("OFFLINE_RECORD");
            refund.setChannelRefundNo("OFFLINE-" + refund.getRefundNo());
        }

        refund.setStatus("SUCCEEDED");
        refund.setSucceededAt(now);
        refund.setUpdatedAt(now);
        refundRecordMapper.updateById(refund);

        if (payment != null) {
            payment.setStatus("REFUNDED");
            payment.setUpdatedAt(now);
            paymentRecordMapper.updateById(payment);
        }

        String fromOrder = order.getOrderStatus();
        String fromPay = order.getPaymentStatus();
        String fromFulfill = order.getFulfillmentStatus();
        order.setOrderStatus("REFUNDED");
        order.setPaymentStatus("REFUNDED");
        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);

        insertStatusLog(
                order,
                fromOrder,
                fromPay,
                fromFulfill,
                adminId,
                "Refund confirmed: " + refund.getRefundNo() + (note == null || note.isBlank() ? "" : " (" + note.trim() + ")"));

        auditService.record(
                adminId,
                "REFUND_CONFIRM",
                "REFUND_RECORD",
                String.valueOf(refundId),
                Map.of("orderNo", order.getOrderNo(), "refundMode", refund.getRefundMode(), "amount", formatMoney(refund.getAmount())),
                ip);
        return toRefundVO(refund, order);
    }

    // ==================== Files ====================

    @Transactional
    public UploadedFileVO uploadFile(
            String contentType, byte[] bytes, String bizType, String visibility, Long adminId, String ip) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_BYTES) {
            throw new BusinessException(ErrorCode.INVALID_FILE, "文件大小须在 1B ~ 5MB 之间");
        }
        String normalizedMime = contentType == null ? "" : contentType.trim().toLowerCase();
        if (!ALLOWED_IMAGE_MIME.contains(normalizedMime)) {
            throw new BusinessException(ErrorCode.INVALID_FILE, "仅支持 PNG / JPG / WEBP 图片");
        }
        String vis = (visibility == null || visibility.isBlank()) ? "PUBLIC" : visibility.trim().toUpperCase();
        if (!Set.of("PUBLIC", "PRIVATE").contains(vis)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "visibility 仅支持 PUBLIC 或 PRIVATE");
        }
        String effectiveBiz = (bizType == null || bizType.isBlank()) ? "PRODUCT_IMAGE" : bizType.trim().toUpperCase();
        String ext = switch (normalizedMime) {
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> ".jpg";
        };
        String fileKey = "adm_" + UUID.randomUUID().toString().replace("-", "") + ext;
        String relativePath = ("PUBLIC".equals(vis) ? "public/" : "private/") + fileKey;

        try {
            Path target = localStorageRoot.resolve(relativePath).normalize();
            if (!target.startsWith(localStorageRoot)) {
                throw new BusinessException(ErrorCode.INVALID_FILE, "非法存储路径");
            }
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Write uploaded file failed", ex);
        }

        FileAssetEntity asset = new FileAssetEntity();
        asset.setFileKey(fileKey);
        asset.setBizType(effectiveBiz);
        asset.setVisibility(vis);
        asset.setStorageProvider("LOCAL");
        asset.setStoragePath(relativePath);
        asset.setContentType(normalizedMime);
        asset.setSizeBytes((long) bytes.length);
        asset.setSha256(sha256Hex(bytes));
        asset.setUploaderType("ADMIN");
        asset.setCreatedAt(Instant.now());
        fileAssetMapper.insert(asset);

        String url = "PUBLIC".equals(vis) ? "/api/shop/files/" + fileKey : "/api/admin/files/" + fileKey;
        auditService.record(
                adminId,
                "FILE_UPLOAD",
                "FILE_ASSET",
                fileKey,
                Map.of("bizType", effectiveBiz, "visibility", vis, "sizeBytes", bytes.length),
                ip);
        return new UploadedFileVO(fileKey, url, vis, normalizedMime, bytes.length);
    }

    public Optional<StoredFileResource> loadAdminFile(String fileKey) {
        if (fileKey == null || fileKey.isBlank() || !fileKey.matches("[A-Za-z0-9._-]{1,128}")) {
            return Optional.empty();
        }
        FileAssetEntity asset = fileAssetMapper.selectOne(new LambdaQueryWrapper<FileAssetEntity>()
                .eq(FileAssetEntity::getFileKey, fileKey.trim())
                .last("LIMIT 1"));
        if (asset == null || !"LOCAL".equalsIgnoreCase(asset.getStorageProvider())) {
            return Optional.empty();
        }
        try {
            Path root = localStorageRoot.toRealPath();
            Path rel = Path.of(asset.getStoragePath());
            if (rel.isAbsolute() || !root.resolve(rel).normalize().startsWith(root)) {
                return Optional.empty();
            }
            Path resolved = root.resolve(rel).toRealPath();
            if (!resolved.startsWith(root) || !Files.isRegularFile(resolved)) {
                return Optional.empty();
            }
            return Optional.of(new StoredFileResource(asset.getFileKey(), asset.getContentType(), Files.readAllBytes(resolved)));
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    // ==================== Site Config ====================

    public AdminSiteConfigVO getSiteConfig() {
        SiteConfigVO base = siteConfigService.loadFromDb();
        SiteSettingEntity alertRow = siteSettingMapper.selectOne(new LambdaQueryWrapper<SiteSettingEntity>()
                .eq(SiteSettingEntity::getSettingKey, "owner_alert_email")
                .last("LIMIT 1"));
        String ownerAlertEmail = alertRow == null || alertRow.getSettingValue() == null ? "" : alertRow.getSettingValue().trim();
        return new AdminSiteConfigVO(
                base.siteName(),
                base.announcement(),
                base.supportContact(),
                base.upcomingBrands(),
                ownerAlertEmail);
    }

    @Transactional
    public AdminSiteConfigVO updateSiteConfig(UpdateSiteConfigCommand cmd, Long adminId, String ip) {
        Instant now = Instant.now();
        if (cmd.siteName() != null && !cmd.siteName().isBlank()) {
            upsertSetting("site_name", cmd.siteName().trim(), adminId, now);
        }
        if (cmd.announcement() != null) {
            upsertSetting("announcement", cmd.announcement().trim(), adminId, now);
        }
        if (cmd.supportTg() != null) {
            upsertSetting("support_tg", cmd.supportTg().trim(), adminId, now);
        }
        if (cmd.supportWechat() != null) {
            upsertSetting("support_wechat", cmd.supportWechat().trim(), adminId, now);
        }
        if (cmd.supportEmail() != null) {
            upsertSetting("support_email", cmd.supportEmail().trim(), adminId, now);
        }
        if (cmd.supportHours() != null) {
            upsertSetting("support_hours", cmd.supportHours().trim(), adminId, now);
        }
        if (cmd.upcomingBrands() != null) {
            try {
                upsertSetting("upcoming_brands_json", OBJECT_MAPPER.writeValueAsString(cmd.upcomingBrands()), adminId, now);
            } catch (Exception ex) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "upcomingBrands 序列化失败");
            }
        }
        if (cmd.ownerAlertEmail() != null) {
            String trimmedAlert = cmd.ownerAlertEmail().trim();
            if (!trimmedAlert.isEmpty() && !trimmedAlert.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "店主告警邮箱格式不正确");
            }
            upsertSetting("owner_alert_email", trimmedAlert, adminId, now);
        }
        siteConfigService.evictPublicSiteConfigCache();
        auditService.record(adminId, "SITE_CONFIG_UPDATE", "SITE_SETTING", "global", Map.of("siteName", cmd.siteName() == null ? "" : cmd.siteName()), ip);
        return getSiteConfig();
    }

    // ==================== Outbox & Dashboard ====================

    public PageData<OutboxTaskVO> listOutboxTasks(String status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<OutboxTaskEntity> countQ = new LambdaQueryWrapper<>();
        LambdaQueryWrapper<OutboxTaskEntity> listQ = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank()) {
            countQ.eq(OutboxTaskEntity::getStatus, status.trim().toUpperCase());
            listQ.eq(OutboxTaskEntity::getStatus, status.trim().toUpperCase());
        }
        Long total = outboxTaskMapper.selectCount(countQ);
        listQ.orderByDesc(OutboxTaskEntity::getId).last("LIMIT " + safeSize + " OFFSET " + offset);

        List<OutboxTaskVO> records = outboxTaskMapper.selectList(listQ).stream()
                .map(t -> new OutboxTaskVO(
                        String.valueOf(t.getId()),
                        t.getIdempotencyKey(),
                        t.getTaskType(),
                        t.getBusinessId(),
                        t.getStatus(),
                        t.getAttempts() == null ? 0 : t.getAttempts(),
                        t.getMaxAttempts() == null ? 5 : t.getMaxAttempts(),
                        t.getNextRetryAt(),
                        t.getLastError(),
                        t.getCreatedAt(),
                        t.getUpdatedAt()))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    @Transactional
    public void retryOutboxTask(Long taskId, Long adminId, String ip) {
        OutboxTaskEntity task = outboxTaskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "Outbox 任务不存在");
        }
        if (!"FAILED".equals(task.getStatus()) && !"DEAD".equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅失败或死信状态的 Outbox 任务允许手动重试");
        }
        Instant now = Instant.now();
        task.setStatus("PENDING");
        task.setNextRetryAt(now);
        task.setLockedBy(null);
        task.setLockedUntil(null);
        task.setUpdatedAt(now);
        outboxTaskMapper.updateById(task);
        outboxDispatcher.triggerAfterCommit(taskId);
        auditService.record(adminId, "OUTBOX_RETRY", "OUTBOX_TASK", String.valueOf(taskId), Map.of("businessId", task.getBusinessId()), ip);
    }

    public DashboardSummaryVO getDashboardSummary() {
        LocalDate todayShanghai = LocalDate.now(SHANGHAI_ZONE);
        Instant todayStart = todayShanghai.atStartOfDay(SHANGHAI_ZONE).toInstant();
        LocalDate firstTrendDay = todayShanghai.minusDays(6);

        Map<LocalDate, DailyAccumulator> trendBuckets = new LinkedHashMap<>();
        for (int i = 0; i < 7; i++) {
            trendBuckets.put(firstTrendDay.plusDays(i), new DailyAccumulator());
        }

        FulfillmentAccumulator voucherAcc = new FulfillmentAccumulator("VOUCHER", "本地卡密发卡");
        FulfillmentAccumulator upstreamAcc = new FulfillmentAccumulator("UPSTREAM_API", "上游自动发卡");
        FulfillmentAccumulator manualAcc = new FulfillmentAccumulator("MANUAL", "人工代充");

        List<ShopOrderEntity> allOrders = shopOrderMapper.selectList(null);

        int todayOrders = 0;
        int todayPaid = 0;
        BigDecimal todayRev = BigDecimal.ZERO;
        int totalPaid = 0;
        BigDecimal totalRev = BigDecimal.ZERO;
        int attentionCount = 0;
        Map<String, Integer> attentionByReason = new LinkedHashMap<>();

        for (ShopOrderEntity o : allOrders) {
            BigDecimal amount = o.getTotalAmount() == null ? BigDecimal.ZERO : o.getTotalAmount();
            boolean isManual = "MANUAL".equalsIgnoreCase(o.getFulfillmentType())
                    || "MANUAL_RECHARGE".equalsIgnoreCase(o.getFulfillmentType());
            boolean isUpstream = "UPSTREAM_API".equalsIgnoreCase(o.getFulfillmentType());
            FulfillmentAccumulator fulfillmentAcc = isManual ? manualAcc : (isUpstream ? upstreamAcc : voucherAcc);
            fulfillmentAcc.totalOrderCount++;

            if (o.getCreatedAt() != null) {
                if (!o.getCreatedAt().isBefore(todayStart)) {
                    todayOrders++;
                }
                LocalDate createdDay = o.getCreatedAt().atZone(SHANGHAI_ZONE).toLocalDate();
                DailyAccumulator createdBucket = trendBuckets.get(createdDay);
                if (createdBucket != null) {
                    createdBucket.totalOrderCount++;
                }
            }

            boolean isPaid = "PAID".equals(o.getPaymentStatus());
            if (isPaid) {
                totalPaid++;
                totalRev = totalRev.add(amount);
                fulfillmentAcc.paidOrderCount++;
                fulfillmentAcc.paidAmount = fulfillmentAcc.paidAmount.add(amount);
                if (o.getPaidAt() != null) {
                    if (!o.getPaidAt().isBefore(todayStart)) {
                        todayPaid++;
                        todayRev = todayRev.add(amount);
                    }
                    LocalDate paidDay = o.getPaidAt().atZone(SHANGHAI_ZONE).toLocalDate();
                    DailyAccumulator paidBucket = trendBuckets.get(paidDay);
                    if (paidBucket != null) {
                        paidBucket.paidOrderCount++;
                        paidBucket.paidAmount = paidBucket.paidAmount.add(amount);
                    }
                }
            }

            if (o.getNeedsAttention() != null && o.getNeedsAttention() == 1) {
                attentionCount++;
                String r = (o.getAttentionReason() == null || o.getAttentionReason().isBlank())
                        ? "OTHER"
                        : o.getAttentionReason();
                attentionByReason.merge(r, 1, Integer::sum);
            }
        }

        List<DailyTrendVO> dailyTrends = trendBuckets.entrySet().stream()
                .map(entry -> new DailyTrendVO(
                        ISO_DATE_FMT.format(entry.getKey()),
                        toCents(entry.getValue().paidAmount),
                        formatMoney(entry.getValue().paidAmount),
                        entry.getValue().paidOrderCount,
                        entry.getValue().totalOrderCount))
                .toList();

        List<FulfillmentBreakdownVO> fulfillmentBreakdown = List.of(
                voucherAcc.toVO(),
                upstreamAcc.toVO(),
                manualAcc.toVO());

        List<VoucherPoolEntity> activePools = voucherPoolMapper.selectList(
                new LambdaQueryWrapper<VoucherPoolEntity>().eq(VoucherPoolEntity::getStatus, "ACTIVE"));
        Set<Long> specIds = activePools.stream()
                .map(VoucherPoolEntity::getSpecId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, ProductSpecEntity> specMap = specIds.isEmpty()
                ? Map.of()
                : productSpecMapper.selectBatchIds(specIds).stream()
                        .collect(Collectors.toMap(ProductSpecEntity::getId, Function.identity(), (a, b) -> a));
        Set<Long> brandIds = specMap.values().stream()
                .map(ProductSpecEntity::getBrandId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, ProductBrandEntity> brandMap = brandIds.isEmpty()
                ? Map.of()
                : productBrandMapper.selectBatchIds(brandIds).stream()
                        .collect(Collectors.toMap(ProductBrandEntity::getId, Function.identity(), (a, b) -> a));

        int lowStockPools = 0;
        List<SpecStockLevelVO> specStockLevels = new ArrayList<>(activePools.size());
        for (VoucherPoolEntity pool : activePools) {
            ProductSpecEntity spec = pool.getSpecId() == null ? null : specMap.get(pool.getSpecId());
            if (spec != null && "ARCHIVED".equals(spec.getStatus())) {
                continue;
            }
            int avail = (int) voucherCodeMapper.countAvailableByPoolId(pool.getId());
            int threshold = pool.getLowStockThreshold() == null ? 5 : pool.getLowStockThreshold();
            if (avail <= threshold) {
                lowStockPools++;
            }
            String stockLevel = avail <= 0 ? "EMPTY" : (avail <= threshold ? "LOW" : "HEALTHY");
            ProductBrandEntity brand = (spec == null || spec.getBrandId() == null)
                    ? null
                    : brandMap.get(spec.getBrandId());
            specStockLevels.add(new SpecStockLevelVO(
                    pool.getSpecId() == null ? "" : String.valueOf(pool.getSpecId()),
                    String.valueOf(pool.getId()),
                    brand == null ? "" : brand.getName(),
                    spec == null ? pool.getName() : spec.getName(),
                    pool.getName(),
                    avail,
                    threshold,
                    stockLevel));
        }
        specStockLevels.sort(Comparator
                .comparingInt((SpecStockLevelVO s) -> stockLevelRank(s.stockLevel()))
                .thenComparingInt(SpecStockLevelVO::availableCount)
                .thenComparing(SpecStockLevelVO::specId));

        Long failedOutbox = outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                .in(OutboxTaskEntity::getStatus, List.of("FAILED", "DEAD")));
        Long pendingOutbox = outboxTaskMapper.selectCount(new LambdaQueryWrapper<OutboxTaskEntity>()
                .in(OutboxTaskEntity::getStatus, List.of("PENDING", "PROCESSING")));

        return new DashboardSummaryVO(
                todayOrders,
                todayPaid,
                formatMoney(todayRev),
                totalPaid,
                formatMoney(totalRev),
                attentionCount,
                attentionByReason,
                lowStockPools,
                failedOutbox == null ? 0 : failedOutbox.intValue(),
                pendingOutbox == null ? 0 : pendingOutbox.intValue(),
                dailyTrends,
                fulfillmentBreakdown,
                specStockLevels);
    }

    private static final class DailyAccumulator {
        BigDecimal paidAmount = BigDecimal.ZERO;
        int paidOrderCount = 0;
        int totalOrderCount = 0;
    }

    private static final class FulfillmentAccumulator {
        final String fulfillmentType;
        final String label;
        int totalOrderCount = 0;
        int paidOrderCount = 0;
        BigDecimal paidAmount = BigDecimal.ZERO;

        FulfillmentAccumulator(String fulfillmentType, String label) {
            this.fulfillmentType = fulfillmentType;
            this.label = label;
        }

        FulfillmentBreakdownVO toVO() {
            return new FulfillmentBreakdownVO(
                    fulfillmentType,
                    label,
                    totalOrderCount,
                    paidOrderCount,
                    toCents(paidAmount),
                    formatMoney(paidAmount));
        }
    }

    private static int stockLevelRank(String stockLevel) {
        if ("EMPTY".equals(stockLevel)) {
            return 0;
        }
        if ("LOW".equals(stockLevel)) {
            return 1;
        }
        return 2;
    }

    private static long toCents(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v)
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    // ==================== Helpers ====================

    private void upsertSetting(String key, String value, Long adminId, Instant now) {
        SiteSettingEntity existing = siteSettingMapper.selectById(key);
        if (existing == null) {
            SiteSettingEntity e = new SiteSettingEntity();
            e.setSettingKey(key);
            e.setSettingValue(value);
            e.setUpdatedBy(adminId);
            e.setUpdatedAt(now);
            siteSettingMapper.insert(e);
        } else {
            existing.setSettingValue(value);
            existing.setUpdatedBy(adminId);
            existing.setUpdatedAt(now);
            siteSettingMapper.updateById(existing);
        }
    }

    private PaymentMethodAdminVO toPaymentMethodVO(PaymentMethodEntity pm) {
        Map<String, Object> cfg = decryptConfigMap(pm.getConfigCiphertext());
        String pid = String.valueOf(cfg.getOrDefault("pid", ""));
        String key = String.valueOf(cfg.getOrDefault("key", ""));
        String qrKey = String.valueOf(cfg.getOrDefault("qrFileKey", ""));
        return new PaymentMethodAdminVO(
                String.valueOf(pm.getId()),
                pm.getName(),
                pm.getChannelType(),
                pm.getProviderCode(),
                pm.getSubChannel(),
                pm.getDescription(),
                pm.getIsActive() != null && pm.getIsActive() == 1,
                pm.getSortOrder() == null ? 0 : pm.getSortOrder(),
                String.valueOf(cfg.getOrDefault("gatewayBaseUrl", "")),
                pid.isBlank() ? "" : maskSecret(pid),
                !key.isBlank(),
                String.valueOf(cfg.getOrDefault("cid", "")),
                String.valueOf(cfg.getOrDefault("checkoutMode", "")),
                Boolean.TRUE.equals(cfg.get("originalRefundEnabled")),
                qrKey,
                qrKey.isBlank() ? "" : "/api/shop/files/" + qrKey,
                String.valueOf(cfg.getOrDefault("receiverName", "")),
                String.valueOf(cfg.getOrDefault("instructions", "")),
                pm.getUpdatedAt());
    }

    private AdminPaymentRecordVO toAdminPaymentRecordVO(PaymentRecordEntity p) {
        ShopOrderEntity order = shopOrderMapper.selectById(p.getOrderId());
        List<CallbackLogItemVO> callbacks = paymentCallbackLogMapper.selectList(
                        new LambdaQueryWrapper<PaymentCallbackLogEntity>()
                                .eq(PaymentCallbackLogEntity::getPaymentNo, p.getPaymentNo())
                                .orderByDesc(PaymentCallbackLogEntity::getId)
                                .last("LIMIT 10"))
                .stream()
                .map(c -> new CallbackLogItemVO(
                        String.valueOf(c.getId()),
                        c.getChannelType(),
                        c.getProviderCode(),
                        c.getPaymentNo(),
                        c.getChannelTradeNo(),
                        c.getCallbackAmount() == null ? null : formatMoney(c.getCallbackAmount()),
                        c.getSignatureValid() != null && c.getSignatureValid() == 1,
                        c.getAmountValid() != null && c.getAmountValid() == 1,
                        c.getProcessResult(),
                        c.getFailureReason(),
                        c.getPayloadRedacted(),
                        c.getTraceId(),
                        c.getReceivedAt()))
                .toList();
        return new AdminPaymentRecordVO(
                String.valueOf(p.getId()),
                String.valueOf(p.getOrderId()),
                order == null ? "" : order.getOrderNo(),
                p.getPaymentNo(),
                p.getChannelType(),
                p.getProviderCode(),
                p.getChannelTradeNo(),
                formatMoney(p.getAmount()),
                p.getPaidAmount() == null ? null : formatMoney(p.getPaidAmount()),
                p.getStatus(),
                p.getConfirmedBy() == null ? null : String.valueOf(p.getConfirmedBy()),
                p.getPaidAt(),
                p.getExpiredAt(),
                p.getCreatedAt(),
                callbacks);
    }

    private AdminRefundVO toRefundVO(RefundRecordEntity r, ShopOrderEntity order) {
        boolean highRisk = order != null
                && (order.getVoucherViewedAt() != null || order.getDeliveryEmailSentAt() != null);
        return new AdminRefundVO(
                String.valueOf(r.getId()),
                r.getRefundNo(),
                String.valueOf(r.getOrderId()),
                order == null ? "" : order.getOrderNo(),
                String.valueOf(r.getPaymentRecordId()),
                r.getRefundMode(),
                r.getChannelRefundNo(),
                formatMoney(r.getAmount()),
                r.getCurrency(),
                r.getStatus(),
                r.getReason(),
                highRisk,
                String.valueOf(r.getRequestedBy()),
                r.getConfirmedBy() == null ? null : String.valueOf(r.getConfirmedBy()),
                r.getConfirmedAt(),
                r.getSucceededAt(),
                r.getFailureReason(),
                r.getCreatedAt());
    }

    private LambdaQueryWrapper<PaymentRecordEntity> buildPaymentFilter(
            Long orderId, String paymentNo, String status) {
        LambdaQueryWrapper<PaymentRecordEntity> q = new LambdaQueryWrapper<>();
        if (orderId != null) {
            q.eq(PaymentRecordEntity::getOrderId, orderId);
        }
        if (paymentNo != null && !paymentNo.isBlank()) {
            q.eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim());
        }
        if (status != null && !status.isBlank()) {
            q.eq(PaymentRecordEntity::getStatus, status.trim().toUpperCase());
        }
        return q;
    }

    private LambdaQueryWrapper<RefundRecordEntity> buildRefundFilter(Long orderId, String status) {
        LambdaQueryWrapper<RefundRecordEntity> q = new LambdaQueryWrapper<>();
        if (orderId != null) {
            q.eq(RefundRecordEntity::getOrderId, orderId);
        }
        if (status != null && !status.isBlank()) {
            q.eq(RefundRecordEntity::getStatus, status.trim().toUpperCase());
        }
        return q;
    }

    private String encryptConfigMap(Map<String, Object> map) {
        try {
            String json = OBJECT_MAPPER.writeValueAsString(map);
            return "ENC:" + Base64.getEncoder().encodeToString(aesGcmCryptoService.encrypt(json));
        } catch (Exception ex) {
            throw new IllegalStateException("Encrypt payment config failed", ex);
        }
    }

    private Map<String, Object> decryptConfigMap(String stored) {
        if (stored == null || stored.isBlank() || "{}".equals(stored.trim())) {
            return Map.of();
        }
        try {
            String json = stored.startsWith("ENC:")
                    ? aesGcmCryptoService.decrypt(Base64.getDecoder().decode(stored.substring(4)))
                    : stored;
            return OBJECT_MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return Map.of();
        }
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

    private String generateRefundNo(Instant now) {
        StringBuilder sb = new StringBuilder(22);
        sb.append("RFD").append(DATE_FMT.format(now));
        for (int i = 0; i < 10; i++) {
            sb.append(REFUND_CHARS.charAt(secureRandom.nextInt(REFUND_CHARS.length())));
        }
        return sb.toString();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 failed", ex);
        }
    }

    private static String validateGatewayBaseUrl(String rawUrl) {
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "网关域名格式非法");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "聚合支付网关仅允许 https:// 协议");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank() || uri.getUserInfo() != null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "网关域名主机非法或禁止包含认证信息");
        }
        String lowerHost = host.toLowerCase();
        String bareHost = lowerHost.startsWith("[") && lowerHost.endsWith("]")
                ? lowerHost.substring(1, lowerHost.length() - 1)
                : lowerHost;
        if ("localhost".equals(bareHost)
                || bareHost.endsWith(".localhost")
                || bareHost.endsWith(".local")
                || bareHost.endsWith(".internal")
                || "0.0.0.0".equals(bareHost)
                || "::1".equals(bareHost)
                || "::".equals(bareHost)
                || bareHost.startsWith("127.")
                || bareHost.startsWith("10.")
                || bareHost.startsWith("192.168.")
                || bareHost.startsWith("169.254.")
                || bareHost.matches("^172\\.(1[6-9]|2\\d|3[01])\\..*")
                || bareHost.matches("^100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\..*")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "禁止配置本机、回环、内网或链路本地网关地址");
        }
        if (bareHost.matches("^[0-9.]+$") || bareHost.contains(":")) {
            try {
                InetAddress addr = InetAddress.getByName(bareHost);
                byte[] bytes = addr.getAddress();
                boolean isIpv6Ula = bytes.length == 16 && ((bytes[0] & 0xFE) == 0xFC);
                boolean isIpv4CgnatOrZero = bytes.length == 4
                        && ((bytes[0] & 0xFF) == 0
                                || ((bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64));
                if (addr.isAnyLocalAddress()
                        || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress()
                        || addr.isMulticastAddress()
                        || isIpv6Ula
                        || isIpv4CgnatOrZero) {
                    throw new BusinessException(ErrorCode.INVALID_PARAM, "禁止配置内网或受限 IP 网关地址");
                }
            } catch (BusinessException be) {
                throw be;
            } catch (Exception ex) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "网关 IP 格式非法");
            }
        }
        return trimmed;
    }

    private static String maskSecret(String s) {
        if (s == null || s.length() <= 4) {
            return "****";
        }
        return s.substring(0, 2) + "****" + s.substring(s.length() - 2);
    }

    private static String formatMoney(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
