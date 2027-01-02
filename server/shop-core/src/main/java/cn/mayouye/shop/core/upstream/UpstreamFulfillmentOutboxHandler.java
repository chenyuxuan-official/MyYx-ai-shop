package cn.mayouye.shop.core.upstream;

import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.outbox.OutboxTaskHandler;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamSkuCacheEntity;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamSkuCacheMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.persistence.mapper.InventoryLogMapper;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.entity.InventoryLogEntity;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 上游 API 自动发卡 Outbox 异步履约处理器（严格执行 4 道资金与稳定性护栏）：
 * 1. 事务隔离：全部外部 HTTP I/O 均在 DB 事务之外执行，短事务仅用于抢占锁与结果落库；
 * 2. 幂等防重扣：以不可变 shop_order.order_no 作为 downstream_order_no；重试或超时严禁盲目重发 POST /orders，必须先查单确认；
 * 3. 单品最高允许进货价熔断（max_cost_price）：拉卡前查实时价，超标直接拦截不扣款并转待办+店主告警邮件；
 * 4. 失败平滑兜底不吞单：遇 402 余额不足、403 IP 受限、涨价熔断或通道故障，订单落 PAID/OUT_OF_STOCK + needs_attention=1 并发店主告警邮件；
 *    拉回卡密加密存入独立表 upstream_fulfillment_record，严禁混入本地 voucher_code 待售库存池。
 */
@Component
public class UpstreamFulfillmentOutboxHandler implements OutboxTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(UpstreamFulfillmentOutboxHandler.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long IN_FLIGHT_LEASE_GUARD_SECONDS = 90L;

    private final ShopOrderMapper shopOrderMapper;
    private final UpstreamChannelMapper channelMapper;
    private final UpstreamSkuCacheMapper skuCacheMapper;
    private final UpstreamFulfillmentRecordMapper fulfillmentRecordMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final ObjectProvider<OutboxDispatcher> outboxDispatcherProvider;
    private final UpstreamChannelService channelService;
    private final DujiaoNextProtocolClient protocolClient;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final HmacBlindIndexService hmacBlindIndexService;
    private final OwnerAlertService ownerAlertService;
    private final TransactionTemplate requiresNewTx;
    private final VoucherCodeMapper voucherCodeMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final InventoryLogMapper inventoryLogMapper;
    private final cn.mayouye.shop.core.inventory.VoucherInventoryService voucherInventoryService;

    public UpstreamFulfillmentOutboxHandler(
            ShopOrderMapper shopOrderMapper,
            UpstreamChannelMapper channelMapper,
            UpstreamSkuCacheMapper skuCacheMapper,
            UpstreamFulfillmentRecordMapper fulfillmentRecordMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            OutboxTaskMapper outboxTaskMapper,
            ObjectProvider<OutboxDispatcher> outboxDispatcherProvider,
            UpstreamChannelService channelService,
            DujiaoNextProtocolClient protocolClient,
            AesGcmCryptoService aesGcmCryptoService,
            HmacBlindIndexService hmacBlindIndexService,
            OwnerAlertService ownerAlertService,
            PlatformTransactionManager transactionManager,
            VoucherCodeMapper voucherCodeMapper,
            VoucherPoolMapper voucherPoolMapper,
            InventoryLogMapper inventoryLogMapper,
            cn.mayouye.shop.core.inventory.VoucherInventoryService voucherInventoryService) {
        this.shopOrderMapper = shopOrderMapper;
        this.channelMapper = channelMapper;
        this.skuCacheMapper = skuCacheMapper;
        this.fulfillmentRecordMapper = fulfillmentRecordMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.outboxDispatcherProvider = outboxDispatcherProvider;
        this.channelService = channelService;
        this.protocolClient = protocolClient;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.hmacBlindIndexService = hmacBlindIndexService;
        this.ownerAlertService = ownerAlertService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.voucherCodeMapper = voucherCodeMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.inventoryLogMapper = inventoryLogMapper;
        this.voucherInventoryService = voucherInventoryService;
    }

    @Override
    public boolean supports(String taskType) {
        return "UPSTREAM_FULFILL".equals(taskType);
    }

    private record ClaimContext(
            ShopOrderEntity order,
            UpstreamFulfillmentRecordEntity record,
            boolean shouldQueryFirst) {}

    private record UpstreamOrderOutcome(
            boolean found,
            boolean succeeded,
            boolean pending,
            String upstreamOrderId,
            String cardCode,
            BigDecimal actualCostPrice,
            BigDecimal remainingBalance,
            String redeemUrlOverride,
            String failureCode,
            String failureMessage) {}

    @Override
    public void handle(OutboxTaskEntity task) {
        JsonNode payload = UpstreamChannelService.parseJsonOrEmpty(task.getPayloadJson());
        long orderId = payload.path("orderId").asLong(0L);
        if (orderId <= 0L) {
            throw new IllegalArgumentException("Invalid orderId in UPSTREAM_FULFILL payload");
        }

        // 核验 Outbox 租约有效，防止过期执行者并发重扣
        if (task.getId() != null && task.getLockedBy() != null && !task.getLockedBy().isBlank()) {
            int validLease = outboxTaskMapper.countActiveLease(task.getId(), task.getLockedBy(), Instant.now());
            if (validLease <= 0) {
                return;
            }
        }

        // 1. 短事务抢占订单与上游采购记录执行权（事务内零 HTTP I/O）
        ClaimContext ctx = requiresNewTx.execute(status -> {
            ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(orderId);
            if (order == null) {
                return null;
            }
            if (!"PAID".equals(order.getPaymentStatus())
                    || "DELIVERED".equals(order.getFulfillmentStatus())
                    || "CANCELLED".equals(order.getOrderStatus())
                    || "REFUNDING".equals(order.getPaymentStatus())
                    || "REFUNDED".equals(order.getPaymentStatus())
                    || "REFUNDED".equals(order.getOrderStatus())) {
                return null;
            }
            UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectOne(
                    new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                            .eq(UpstreamFulfillmentRecordEntity::getOrderId, orderId)
                            .last("LIMIT 1 FOR UPDATE"));
            if (rec == null || "SUCCEEDED".equals(rec.getStatus())) {
                return null;
            }
            if (!("UPSTREAM_API".equals(order.getFulfillmentType())
                    || ("VOUCHER".equals(order.getFulfillmentType())
                        && !"SUCCEEDED".equals(rec.getStatus()) && !"SKIPPED_LOCAL".equals(rec.getStatus())))) {
                return null;
            }
            Instant now = Instant.now();
            // P0-2 并发互斥：已有另一线程在途执行上游 HTTP 采购（90s 内），严禁并发重入双扣
            if ("PROCESSING".equals(rec.getStatus())
                    && rec.getLastAttemptAt() != null
                    && Duration.between(rec.getLastAttemptAt(), now).getSeconds() < IN_FLIGHT_LEASE_GUARD_SECONDS) {
                return null;
            }
            int prevAttempts = rec.getAttemptCount() == null ? 0 : rec.getAttemptCount();
            boolean queryFirst = (rec.getUpstreamOrderId() != null && !rec.getUpstreamOrderId().isBlank())
                    || prevAttempts > 0
                    || "QUERYING".equals(rec.getStatus())
                    || "TIMEOUT_UNCERTAIN".equals(rec.getFailureCode());
            rec.setStatus("PROCESSING");
            if (queryFirst || "UPSTREAM_API".equals(order.getFulfillmentType())) {
                rec.setAttemptCount(prevAttempts + 1);
            }
            rec.setLastAttemptAt(now);
            rec.setUpdatedAt(now);
            fulfillmentRecordMapper.updateById(rec);
            return new ClaimContext(order, rec, queryFirst);
        });

        if (ctx == null) {
            return;
        }

        ShopOrderEntity order = ctx.order();
        UpstreamFulfillmentRecordEntity record = ctx.record();
        UpstreamChannelEntity channel = record.getChannelId() == null
                ? null
                : channelMapper.selectById(record.getChannelId());
        if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) {
            failToTodo(order, record, channel, "CHANNEL_UNAVAILABLE", "UPSTREAM_FULFILL_FAILED",
                    "上游渠道不存在或已停用，未发起上游扣款", null);
            return;
        }

        UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);

        if (!ctx.shouldQueryFirst() && "VOUCHER".equals(order.getFulfillmentType())) {
            LocalAttempt local = tryLocalPriority(order, record, channel, creds);
            if (local == LocalAttempt.DELIVERED || local == LocalAttempt.FAILED || local == LocalAttempt.ABORT) return;
            // The local pool is empty or every rejected card was invalidated.
            // Persist the upstream attempt only at the point where an upstream
            // purchase is actually about to start.
            requiresNewTx.execute(s -> {
                UpstreamFulfillmentRecordEntity locked = fulfillmentRecordMapper.selectByIdForUpdate(record.getId());
                if (locked != null) {
                    int prev = locked.getAttemptCount() == null ? 0 : locked.getAttemptCount();
                    locked.setSourceType("UPSTREAM_API"); locked.setStatus("PROCESSING");
                    locked.setAttemptCount(prev + 1); locked.setLastAttemptAt(Instant.now()); locked.setUpdatedAt(Instant.now());
                    fulfillmentRecordMapper.updateById(locked);
                    record.setSourceType(locked.getSourceType()); record.setAttemptCount(locked.getAttemptCount());
                }
                return null;
            });
        }

        // 2. 护栏（P0-1 Fail-Closed）：重试/超时/已有上游单号时严禁盲目重发 POST /orders，必须先查单确认！
        if (ctx.shouldQueryFirst()) {
            UpstreamOrderOutcome queried = queryUpstreamOrder(channel, creds, record.getUpstreamOrderId(), order.getOrderNo());
            if (queried == null) {
                // 查单本身异常或超时（结果未知）：必须 fail-closed 绝不穿透重扣！
                failToTodo(order, record, channel, "TIMEOUT_UNCERTAIN", "UPSTREAM_FULFILL_FAILED",
                        "重试前查单失败或响应异常，无法确认上游是否已扣款，为防双扣已拦截下单并转待办", null);
                return;
            }
            if (queried.found()) {
                if (queried.succeeded() && queried.cardCode() != null && !queried.cardCode().isBlank()) {
                    completeDelivery(order, record, channel, queried);
                    return;
                }
                if (queried.pending()) {
                    failToTodo(order, record, channel, "UPSTREAM_PROCESSING", "UPSTREAM_FULFILL_FAILED",
                            "上游订单仍在处理中（上游单号：" + queried.upstreamOrderId() + "），已拦截重复扣款，请稍后查询或重试",
                            queried.upstreamOrderId());
                    return;
                }
            }
        }

        // 3. 护栏（P1-1 Fail-Closed）：单品最高允许进货价熔断（拉卡前强制实时核价，查价失败或超标均拦截不扣款）
        if (record.getMaxCostPriceSnapshot() != null) {
            BigDecimal livePrice = fetchLiveUnitPriceStrict(channel, creds, record.getUpstreamProductId(), record.getUpstreamSkuId());
            if (livePrice == null) {
                String msg = "拉卡前实时核价失败，无法校验单品最高允许进货价 ¥"
                        + fmt(record.getMaxCostPriceSnapshot()) + "，已自动拦截且未扣款";
                failToTodo(order, record, channel, "PRICE_CHECK_FAILED", "UPSTREAM_PRICE_EXCEEDED", msg, null);
                return;
            }
            if (livePrice.compareTo(record.getMaxCostPriceSnapshot()) > 0) {
                String msg = "上游实时进货价 ¥" + fmt(livePrice)
                        + " 超过单品最高允许进货价 ¥" + fmt(record.getMaxCostPriceSnapshot())
                        + "，已自动熔断拦截且未扣款";
                failToTodo(order, record, channel, "PRICE_EXCEEDED", "UPSTREAM_PRICE_EXCEEDED", msg, null);
                return;
            }
        }

        // 4. 发起标准 Dujiao-Next 下单采购（downstream_order_no = 不可变 shop_order.order_no）
        UpstreamOrderOutcome purchaseOutcome;
        try {
            purchaseOutcome = createUpstreamOrder(channel, creds, order.getOrderNo(), record.getUpstreamSkuId());
        } catch (DujiaoNextProtocolClient.UpstreamTimeoutException | DujiaoNextProtocolClient.UpstreamTransportException ex) {
            // 护栏：超时/网络异常严禁盲目重发 POST /orders，先查单确认是否已扣款出卡！
            log.warn("Upstream order create uncertain for orderNo={}: {}; querying upstream order before failing",
                    order.getOrderNo(), ex.getMessage());
            UpstreamOrderOutcome recovered = queryUpstreamOrder(channel, creds, record.getUpstreamOrderId(), order.getOrderNo());
            if (recovered != null && recovered.found()) {
                if (recovered.succeeded() && recovered.cardCode() != null && !recovered.cardCode().isBlank()) {
                    completeDelivery(order, record, channel, recovered);
                    return;
                }
                if (recovered.pending()) {
                    failToTodo(order, record, channel, "TIMEOUT_UNCERTAIN", "UPSTREAM_FULFILL_FAILED",
                            "上游下单超时后查单显示处理中（上游单号：" + recovered.upstreamOrderId() + "），已拦截重复扣款",
                            recovered.upstreamOrderId());
                    return;
                }
            }
            failToTodo(order, record, channel, "TIMEOUT_UNCERTAIN", "UPSTREAM_FULFILL_FAILED",
                    "上游下单超时且查单暂未确认结果，已拦截重复扣款并转待办，请核实上游后再处置", null);
            return;
        }

        if (purchaseOutcome.succeeded() && purchaseOutcome.cardCode() != null && !purchaseOutcome.cardCode().isBlank()) {
            completeDelivery(order, record, channel, purchaseOutcome);
            return;
        }

        String attentionReason = mapAttentionReason(purchaseOutcome.failureCode());
        failToTodo(order, record, channel, purchaseOutcome.failureCode(), attentionReason,
                purchaseOutcome.failureMessage(), purchaseOutcome.upstreamOrderId());
    }

    private enum LocalAttempt { EMPTY, DELIVERED, FAILED, ABORT, RETRY_NEXT }

    private LocalAttempt tryLocalPriority(ShopOrderEntity order, UpstreamFulfillmentRecordEntity record,
            UpstreamChannelEntity channel, UpstreamChannelService.UpstreamCredentials creds) {
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, order.getSpecId()).eq(VoucherPoolEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (pool == null) return LocalAttempt.EMPTY;
        for (int attempt = 0; attempt < 10; attempt++) {
            VoucherCodeEntity voucher = requiresNewTx.execute(s -> {
                VoucherCodeEntity v = voucherCodeMapper.selectNextAvailableLeaseForUpdateSkipLocked(pool.getId());
                if (v == null) return null;
                if (voucherCodeMapper.reserve(v.getId(), order.getId(), Instant.now().plusSeconds(60)) != 1) return null;
                return v;
            });
            if (voucher == null) return LocalAttempt.EMPTY;
            String plain;
            try {
                plain = voucherInventoryService.decryptVoucherCode(voucher);
            } catch (Exception ex) {
                voucherCodeMapper.releaseReservation(voucher.getId(), order.getId());
                return localCheckFailed(order, record, channel, "LOCAL_CARD_DECRYPT_FAILED");
            }
            String stage;
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("action", "card_status");
                body.put("codes", java.util.List.of(plain));
                HttpResponse<String> response = protocolClient.redeem(channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(),
                        JSON.writeValueAsString(body));
                if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IllegalStateException("status");
                JsonNode root = UpstreamChannelService.parseJsonOrEmpty(response.body());
                if (!UpstreamChannelService.isUpstreamSuccess(root, response.statusCode())) throw new IllegalStateException("status");
                Map<String, UpstreamCardVaultService.ParsedCardStage> parsed =
                        UpstreamCardVaultService.parseCardStatusResponse(UpstreamChannelService.unwrapData(root), java.util.List.of(plain));
                UpstreamCardVaultService.ParsedCardStage parsedStage = parsed.get(plain);
                stage = parsedStage == null ? "UNKNOWN" : parsedStage.stage();
            } catch (Exception ex) {
                return localCheckFailed(order, record, channel, "LOCAL_CARD_CHECK_FAILED", voucher);
            }
            if ("UNUSED_FRESH".equals(stage) || "UNUSED_RETURNED".equals(stage)) {
                LocalAttempt delivered = deliverLocal(order, record, voucher);
                if (delivered == LocalAttempt.RETRY_NEXT) {
                    continue;
                }
                return delivered;
            }
            if ("REDEEMED_SUCCEEDED".equals(stage) || "PROCESSING".equals(stage) || "DISABLED".equals(stage)) {
                requiresNewTx.execute(s -> {
                    voucherCodeMapper.invalidateReserved(voucher.getId(), order.getId(), Instant.now());
                    InventoryLogEntity log = new InventoryLogEntity();
                    log.setPoolId(pool.getId()); log.setVoucherCodeId(voucher.getId()); log.setOrderId(order.getId());
                    log.setAction("INVALIDATE"); log.setBatchNo(voucher.getBatchNo());
                    log.setReason("hybrid pre-delivery card_status rejected"); log.setCreatedAt(Instant.now());
                    inventoryLogMapper.insert(log); return null;
                });
                ownerAlertService.sendFulfillmentAlert(order, channel.getName(), "INVALID_LOCAL_VOUCHER", "本地卡复检已拦截并自动跳过");
                continue;
            }
            return localCheckFailed(order, record, channel, "LOCAL_CARD_CHECK_FAILED", voucher);
        }
        return LocalAttempt.EMPTY;
    }

    private LocalAttempt localCheckFailed(ShopOrderEntity order, UpstreamFulfillmentRecordEntity record,
            UpstreamChannelEntity channel, String code) { return localCheckFailed(order, record, channel, code, null); }

    private LocalAttempt localCheckFailed(ShopOrderEntity order, UpstreamFulfillmentRecordEntity record,
            UpstreamChannelEntity channel, String code, VoucherCodeEntity voucher) {
        requiresNewTx.execute(s -> {
            if (voucher != null) voucherCodeMapper.releaseReservation(voucher.getId(), order.getId());
            ShopOrderEntity locked = shopOrderMapper.selectByIdForUpdate(order.getId());
            if (locked != null) { locked.setOrderStatus("PAID"); locked.setFulfillmentStatus("OUT_OF_STOCK");
                locked.setNeedsAttention(1); locked.setAttentionReason("LOCAL_CHECK_FAILED"); locked.setUpdatedAt(Instant.now()); shopOrderMapper.updateById(locked); }
            UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectById(record.getId());
            if (rec != null) { rec.setStatus("FAILED"); rec.setFailureCode(code); rec.setFailureMessage("本地卡复检失败，已安全拦截"); rec.setUpdatedAt(Instant.now()); fulfillmentRecordMapper.updateById(rec); }
            return null;
        });
        ownerAlertService.sendFulfillmentAlert(order, channel == null ? "" : channel.getName(), code, "本地卡复检失败，订单已转待办");
        return LocalAttempt.FAILED;
    }

    private LocalAttempt deliverLocal(ShopOrderEntity order, UpstreamFulfillmentRecordEntity record, VoucherCodeEntity voucher) {
        LocalAttempt result = requiresNewTx.execute(s -> {
            ShopOrderEntity locked = shopOrderMapper.selectByIdForUpdate(order.getId());
            if (locked == null || !"PAID".equals(locked.getPaymentStatus())
                    || "DELIVERED".equals(locked.getFulfillmentStatus())
                    || "CANCELLED".equals(locked.getOrderStatus()) || "REFUNDED".equals(locked.getOrderStatus())) {
                voucherCodeMapper.releaseReservation(voucher.getId(), order.getId());
                return LocalAttempt.ABORT;
            }
            if (voucherCodeMapper.markDelivered(voucher.getId(), order.getId(), Instant.now()) != 1) {
                return LocalAttempt.RETRY_NEXT;
            }
            String fromOrder = locked.getOrderStatus(), fromPay = locked.getPaymentStatus(), fromFulfill = locked.getFulfillmentStatus();
            locked.setOrderStatus("COMPLETED"); locked.setFulfillmentStatus("DELIVERED"); locked.setCompletedAt(Instant.now());
            locked.setNeedsAttention(0); locked.setAttentionReason(null); locked.setUpdatedAt(Instant.now()); shopOrderMapper.updateById(locked);
            insertStatusLog(locked, fromOrder, fromPay, fromFulfill, "HYBRID_WORKER", "local voucher delivered after card_status check");
            InventoryLogEntity log = new InventoryLogEntity(); log.setPoolId(voucher.getPoolId()); log.setVoucherCodeId(voucher.getId());
            log.setOrderId(order.getId()); log.setAction("DELIVER"); log.setBatchNo(voucher.getBatchNo()); log.setReason("hybrid local priority delivery"); log.setCreatedAt(Instant.now()); inventoryLogMapper.insert(log);
            UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectById(record.getId());
            if (rec != null) { rec.setStatus("SKIPPED_LOCAL"); rec.setSourceType("HYBRID_PENDING"); rec.setCodeCiphertext(null); rec.setUpdatedAt(Instant.now()); fulfillmentRecordMapper.updateById(rec); }
            OutboxTaskEntity email = new OutboxTaskEntity(); email.setIdempotencyKey("EMAIL:DELIVERED:" + order.getId()); email.setTaskType("SEND_EMAIL");
            email.setBusinessId(order.getOrderNo()); email.setPayloadJson("{\"orderId\":" + order.getId() + ",\"orderNo\":\"" + order.getOrderNo() + "\",\"templateCode\":\"ORDER_DELIVERED\"}");
            email.setStatus("PENDING"); email.setAttempts(0); email.setMaxAttempts(5); email.setNextRetryAt(Instant.now()); email.setLastError(""); email.setCreatedAt(Instant.now()); email.setUpdatedAt(Instant.now()); outboxTaskMapper.insert(email);
            OutboxDispatcher d = outboxDispatcherProvider.getIfAvailable(); if (d != null) d.triggerAfterCommit(email.getId());
            return LocalAttempt.DELIVERED;
        });
        return result == null ? LocalAttempt.RETRY_NEXT : result;
    }


    /** 仅信任上游实时查价结果（严禁静默回退过期缓存导致涨价熔断失效）。 */
    private BigDecimal fetchLiveUnitPriceStrict(
            UpstreamChannelEntity channel,
            UpstreamChannelService.UpstreamCredentials creds,
            String upstreamProductId,
            String upstreamSkuId) {
        if (upstreamProductId == null || upstreamProductId.isBlank()) {
            return null;
        }
        try {
            HttpResponse<String> resp = protocolClient.request(
                    channel.getBaseUrl(),
                    creds.apiKey(),
                    creds.apiSecret(),
                    "GET",
                    "/api/v1/upstream/products/" + URLEncoder.encode(upstreamProductId, StandardCharsets.UTF_8),
                    "");
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
                if (!UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode())) {
                    return null;
                }
                JsonNode data = UpstreamChannelService.unwrapData(root);
                if (data.path("product").isObject()) data = data.path("product");
                BigDecimal found = findSkuPrice(data, upstreamSkuId);
                if (found != null) {
                    updateCachedSkuPrice(channel.getId(), upstreamSkuId, found);
                    return found.setScale(2, RoundingMode.HALF_UP);
                }
            }
        } catch (Exception ex) {
            log.warn("Live price check failed for channelId={} productId={}: {}",
                    channel.getId(), upstreamProductId, ex.getMessage());
        }
        return null;
    }

    private void updateCachedSkuPrice(Long channelId, String upstreamSkuId, BigDecimal livePrice) {
        try {
            UpstreamSkuCacheEntity cached = skuCacheMapper.selectOne(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                    .eq(UpstreamSkuCacheEntity::getChannelId, channelId)
                    .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, upstreamSkuId)
                    .last("LIMIT 1"));
            if (cached != null) {
                cached.setUpstreamPrice(livePrice.setScale(2, RoundingMode.HALF_UP));
                cached.setSyncedAt(Instant.now());
                skuCacheMapper.updateById(cached);
            }
        } catch (Exception ignored) {
            // 缓存刷新失败不影响主流程
        }
    }

    private BigDecimal findSkuPrice(JsonNode productData, String targetSkuId) {
        if (productData == null || productData.isMissingNode()) {
            return null;
        }
        JsonNode skus = productData.path("skus");
        if (skus != null && skus.isArray()) {
            for (JsonNode sku : skus) {
                String sid = firstNonBlank(sku.path("id").asText(""), sku.path("sku_id").asText(""));
                if (targetSkuId != null && targetSkuId.equals(sid)) {
                    BigDecimal p = UpstreamChannelService.extractDecimal(
                            sku, "price", "price_amount", "cost_price", "reseller_price", "unit_price");
                    if (p != null) {
                        return p;
                    }
                }
            }
        }
        return UpstreamChannelService.extractDecimal(productData, "price", "price_amount", "cost_price", "reseller_price", "unit_price");
    }

    private UpstreamOrderOutcome createUpstreamOrder(
            UpstreamChannelEntity channel,
            UpstreamChannelService.UpstreamCredentials creds,
            String downstreamOrderNo,
            String skuId) {
        Map<String, Object> bodyMap = new LinkedHashMap<>();
        bodyMap.put("sku_id", skuId != null && skuId.matches("\\d+") ? Long.valueOf(skuId) : skuId);
        bodyMap.put("quantity", 1);
        bodyMap.put("downstream_order_no", downstreamOrderNo);
        bodyMap.put("delivery_mode",
                (channel.getDeliveryMode() == null || channel.getDeliveryMode().isBlank())
                        ? "code_only"
                        : channel.getDeliveryMode());
        String rawBody;
        try {
            rawBody = JSON.writeValueAsString(bodyMap);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize upstream order payload");
        }

        HttpResponse<String> resp = protocolClient.request(
                channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), "POST", "/api/v1/upstream/orders", rawBody);
        int status = resp.statusCode();
        JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
        JsonNode data = UpstreamChannelService.unwrapData(root);

        if (status == 402) {
            BigDecimal bal = UpstreamChannelService.extractDecimal(data, "balance", "available_balance", "current_balance");
            if (bal != null) {
                updateChannelBalance(channel, bal);
            }
            return new UpstreamOrderOutcome(
                    false, false, false, "", "", null, bal, "",
                    "INSUFFICIENT_BALANCE",
                    firstNonBlank(UpstreamChannelService.extractText(root, "message", "msg", "error"),
                            "上游渠道余额不足（HTTP 402）"));
        }
        if (status == 403) {
            return new UpstreamOrderOutcome(
                    false, false, false, "", "", null, null, "",
                    "IP_FORBIDDEN",
                    firstNonBlank(UpstreamChannelService.extractText(root, "message", "msg", "error"),
                            "上游拒绝访问或 IP 未在白名单（HTTP 403）"));
        }
        if (status >= 500) {
            throw new DujiaoNextProtocolClient.UpstreamTransportException("upstream HTTP " + status);
        }
        if (status < 200 || status >= 300 || !UpstreamChannelService.isUpstreamSuccess(root, status)) {
            String msg = firstNonBlank(
                    UpstreamChannelService.extractText(root, "message", "msg", "error"),
                    "上游下单失败（HTTP " + status + "）");
            String code = msg.toLowerCase().contains("balance") || msg.contains("余额")
                    ? "INSUFFICIENT_BALANCE"
                    : "UPSTREAM_ERROR";
            return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", code, msg);
        }

        return parseOrderData(data);
    }

    private UpstreamOrderOutcome queryUpstreamOrder(
            UpstreamChannelEntity channel,
            UpstreamChannelService.UpstreamCredentials creds,
            String upstreamOrderId,
            String downstreamOrderNo) {
        String path;
        if (upstreamOrderId != null && !upstreamOrderId.isBlank()) {
            path = "/api/v1/upstream/orders/" + URLEncoder.encode(upstreamOrderId.trim(), StandardCharsets.UTF_8);
        } else {
            path = "/api/v1/upstream/orders?downstream_order_no="
                    + URLEncoder.encode(downstreamOrderNo.trim(), StandardCharsets.UTF_8);
        }
        try {
            HttpResponse<String> resp = protocolClient.request(
                    channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), "GET", path, "");
            if ((resp.statusCode() == 404 || resp.statusCode() == 405) && (upstreamOrderId == null || upstreamOrderId.isBlank())) {
                String body = JSON.writeValueAsString(Map.of("action", "order", "out_trade_no", downstreamOrderNo));
                HttpResponse<String> fallback = protocolClient.redeem(channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), body);
                if (fallback.statusCode() == 404) return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "");
                if (fallback.statusCode() == 400 && resp.statusCode() == 404) {
                    String fbMsg = UpstreamChannelService.extractText(
                            UpstreamChannelService.parseJsonOrEmpty(fallback.body()), "error", "error_code", "message").toLowerCase();
                    if (fbMsg.contains("unknown action") || fbMsg.contains("unsupported") || fbMsg.contains("not_found")) {
                        return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "");
                    }
                }
                if (fallback.statusCode() < 200 || fallback.statusCode() >= 300) return null;
                JsonNode fallbackRoot = UpstreamChannelService.parseJsonOrEmpty(fallback.body());
                if (!UpstreamChannelService.isUpstreamSuccess(fallbackRoot, fallback.statusCode())) {
                    String err = UpstreamChannelService.extractText(fallbackRoot, "error", "error_code", "message").toLowerCase();
                    return (err.contains("not_found") || err.contains("order not found"))
                            ? new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "") : null;
                }
                JsonNode fallbackData = UpstreamChannelService.unwrapData(fallbackRoot);
                return parseOrderData(fallbackData.path("order").isObject() ? fallbackData.path("order") : fallbackData);
            }
            if (resp.statusCode() == 404) {
                return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return null;
            }
            JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
            if (!UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode())) {
                return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "");
            }
            JsonNode data = UpstreamChannelService.unwrapData(root);
            JsonNode orderNode = data;
            if (data.isArray()) {
                orderNode = data.isEmpty() ? null : data.get(0);
            } else if (data.path("items").isArray()) {
                orderNode = data.path("items").isEmpty() ? null : data.path("items").get(0);
            } else if (data.path("orders").isArray()) {
                orderNode = data.path("orders").isEmpty() ? null : data.path("orders").get(0);
            }
            if (orderNode == null || orderNode.isMissingNode() || orderNode.isNull()) {
                return new UpstreamOrderOutcome(false, false, false, "", "", null, null, "", "", "");
            }
            return parseOrderData(orderNode.path("order").isObject() ? orderNode.path("order") : orderNode);
        } catch (Exception ex) {
            log.warn("Upstream order query failed for downstreamOrderNo={}: {}", downstreamOrderNo, ex.getMessage());
            return null;
        }
    }

    private UpstreamOrderOutcome parseOrderData(JsonNode data) {
        if (data != null && data.path("order").isObject()) data = data.path("order");
        String upOrderId = firstNonBlank(
                UpstreamChannelService.extractText(data, "upstream_order_id", "order_id", "id", "order_no"));
        String status = UpstreamChannelService.extractText(data, "status", "order_status", "fulfillment_status").toLowerCase();
        String cardCode = extractCardCode(data);
        BigDecimal cost = UpstreamChannelService.extractDecimal(data, "cost_price", "total_amount", "amount", "unit_price", "price", "price_amount");
        BigDecimal remainingBalance = UpstreamChannelService.extractDecimal(data, "remaining_balance", "balance", "wallet_balance");
        String redeemUrl = UpstreamChannelService.extractText(data, "redeem_url", "whitelabel_url", "fulfillment_url");

        boolean failed = status.contains("fail") || status.contains("cancel") || status.contains("refund");
        boolean succeeded = !cardCode.isBlank()
                && !failed;
        boolean pending = !succeeded && !failed && (status.contains("pend") || status.contains("proc") || !upOrderId.isBlank());
        boolean found = !upOrderId.isBlank() || !cardCode.isBlank() || !status.isBlank();

        return new UpstreamOrderOutcome(
                found,
                succeeded,
                pending,
                upOrderId,
                cardCode,
                cost,
                remainingBalance,
                redeemUrl,
                failed ? "UPSTREAM_ERROR" : (succeeded ? "" : "UPSTREAM_NO_CODE"),
                failed ? firstNonBlank(UpstreamChannelService.extractText(data, "failure_reason", "message"), "上游订单失败")
                        : (succeeded ? "" : "上游暂未返回卡密"));
    }

    private static String extractCardCode(JsonNode data) {
        if (data == null || data.isMissingNode() || data.isNull()) {
            return "";
        }
        String direct = UpstreamChannelService.extractText(data, "card_code", "code", "cdk", "voucher_code");
        if (!direct.isBlank()) {
            return cleanCardPayload(direct);
        }
        for (String arrKey : new String[] {"cards", "card_codes", "codes", "items"}) {
            JsonNode arr = data.path(arrKey);
            if (arr.isArray() && !arr.isEmpty()) {
                JsonNode first = arr.get(0);
                if (first.isTextual() && !first.asText("").isBlank()) {
                    return cleanCardPayload(first.asText(""));
                }
                String nested = UpstreamChannelService.extractText(first, "code", "card_code", "cdk", "payload", "content");
                if (!nested.isBlank()) {
                    return cleanCardPayload(nested);
                }
            }
        }
        JsonNode fulfillment = data.path("fulfillment");
        if (!fulfillment.isMissingNode() && !fulfillment.isNull()) {
            String nested = UpstreamChannelService.extractText(fulfillment, "payload", "code", "card_code", "content");
            if (!nested.isBlank()) {
                return cleanCardPayload(nested);
            }
        }
        return cleanCardPayload(UpstreamChannelService.extractText(data, "payload", "content"));
    }

    private static String cleanCardPayload(String text) {
        if (text == null) return "";
        int marker = text.indexOf("卡密：");
        int markerLen = 3;
        if (marker < 0) { marker = text.indexOf("卡密:"); markerLen = 3; }
        if (marker >= 0) {
            String value = text.substring(marker + markerLen).trim();
            int p1 = value.indexOf('｜');
            int p2 = value.indexOf('|');
            int end = value.length();
            if (p1 >= 0) end = Math.min(end, p1);
            if (p2 >= 0) end = Math.min(end, p2);
            return value.substring(0, end).trim();
        }
        for (String line : text.split("\\R")) {
            if (!line.trim().isBlank()) return line.trim();
        }
        return "";
    }

    private void completeDelivery(
            ShopOrderEntity orderSnapshot,
            UpstreamFulfillmentRecordEntity recordSnapshot,
            UpstreamChannelEntity channel,
            UpstreamOrderOutcome outcome) {
        String plainCode = outcome.cardCode().trim();
        byte[] cipher = aesGcmCryptoService.encrypt(plainCode);
        String codeHash = hmacBlindIndexService.hashNormalizedCode(plainCode);
        String codeMask = UpstreamChannelService.maskCode(plainCode);

        // P0-3 并发退款防护：若期间订单已退款/退款中/已取消，绝不覆写订单或发卡给买家，但仍留存已扣款卡密并告警店主
        record DeliveryTxResult(Long emailTaskId, ShopOrderEntity refundedConflictOrder) {}

        DeliveryTxResult txResult = requiresNewTx.execute(status -> {
            ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(orderSnapshot.getId());
            if (order == null || "DELIVERED".equals(order.getFulfillmentStatus())) {
                return new DeliveryTxResult(null, null);
            }
            UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectById(recordSnapshot.getId());
            Instant now = Instant.now();
            if (rec != null) {
                rec.setUpstreamOrderId(outcome.upstreamOrderId() == null ? "" : outcome.upstreamOrderId());
                rec.setStatus("SUCCEEDED");
                rec.setSourceType("UPSTREAM_API");
                if (outcome.actualCostPrice() != null) {
                    rec.setActualCostPrice(outcome.actualCostPrice().setScale(2, RoundingMode.HALF_UP));
                }
                rec.setCodeCiphertext(cipher);
                rec.setKeyVersion((int) aesGcmCryptoService.keyVersion());
                rec.setCodeHash(codeHash);
                rec.setCodeMask(codeMask);
                rec.setRedeemUrlOverride(outcome.redeemUrlOverride() == null ? "" : outcome.redeemUrlOverride());
                rec.setFailureCode("");
                rec.setFailureMessage("");
                rec.setSucceededAt(now);
                rec.setUpdatedAt(now);
                fulfillmentRecordMapper.updateById(rec);
            }

            if (!"PAID".equals(order.getPaymentStatus())
                    || "REFUNDING".equals(order.getOrderStatus())
                    || "REFUNDED".equals(order.getOrderStatus())
                    || "CANCELLED".equals(order.getOrderStatus())) {
                order.setNeedsAttention(1);
                order.setAttentionReason("UPSTREAM_FULFILL_FAILED");
                order.setUpdatedAt(now);
                shopOrderMapper.updateById(order);
                insertStatusLog(order, order.getOrderStatus(), order.getPaymentStatus(), order.getFulfillmentStatus(),
                        "UPSTREAM_WORKER",
                        "Upstream card arrived after refund/cancel; code preserved encrypted without delivering to buyer");
                return new DeliveryTxResult(null, order);
            }

            String fromOrder = order.getOrderStatus();
            String fromPay = order.getPaymentStatus();
            String fromFulfill = order.getFulfillmentStatus();
            order.setOrderStatus("COMPLETED");
            order.setFulfillmentStatus("DELIVERED");
            order.setCompletedAt(now);
            order.setNeedsAttention(0);
            order.setAttentionReason(null);
            if ("EXTERNAL_WHITELABEL".equals(channel.getRedeemMode())
                    && outcome.redeemUrlOverride() != null && !outcome.redeemUrlOverride().isBlank()) {
                order.setRedeemUrlSnapshot(outcome.redeemUrlOverride().trim());
            }
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);
            shopOrderMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ShopOrderEntity>()
                            .eq(ShopOrderEntity::getId, order.getId())
                            .set(ShopOrderEntity::getAttentionReason, null));

            insertStatusLog(order, fromOrder, fromPay, fromFulfill, "UPSTREAM_WORKER",
                    "Upstream API card fulfilled: upstreamOrderId=" + outcome.upstreamOrderId());

            OutboxTaskEntity emailTask = new OutboxTaskEntity();
            emailTask.setIdempotencyKey("EMAIL:DELIVERED:" + order.getId());
            emailTask.setTaskType("SEND_EMAIL");
            emailTask.setBusinessId(order.getOrderNo());
            Map<String, Object> emailPayload = new LinkedHashMap<>();
            emailPayload.put("orderId", order.getId());
            emailPayload.put("orderNo", order.getOrderNo());
            emailPayload.put("templateCode", "ORDER_DELIVERED");
            try {
                emailTask.setPayloadJson(JSON.writeValueAsString(emailPayload));
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to serialize email payload", ex);
            }
            emailTask.setStatus("PENDING");
            emailTask.setAttempts(0);
            emailTask.setMaxAttempts(5);
            emailTask.setNextRetryAt(now);
            emailTask.setLastError("");
            emailTask.setCreatedAt(now);
            emailTask.setUpdatedAt(now);
            outboxTaskMapper.insert(emailTask);
            return new DeliveryTxResult(emailTask.getId(), null);
        });

        if (txResult != null && txResult.refundedConflictOrder() != null) {
            ownerAlertService.sendFulfillmentAlert(
                    txResult.refundedConflictOrder(),
                    channel == null ? "" : channel.getName(),
                    "REFUND_CONFLICT",
                    "订单在异步拉卡途中已进入退款/取消状态，已扣款卡密已加密留存未下发给买家，请尽快人工核对资产");
        }

        Long emailTaskId = txResult == null ? null : txResult.emailTaskId();
        if (emailTaskId != null) {
            OutboxDispatcher dispatcher = outboxDispatcherProvider.getIfAvailable();
            if (dispatcher != null) {
                dispatcher.triggerAfterCommit(emailTaskId);
            }
        }

        if (outcome.remainingBalance() != null) {
            updateChannelBalance(channel, outcome.remainingBalance());
            ownerAlertService.sendLowBalanceAlertIfDue(channel, outcome.remainingBalance());
        }
    }

    private void failToTodo(
            ShopOrderEntity orderSnapshot,
            UpstreamFulfillmentRecordEntity recordSnapshot,
            UpstreamChannelEntity channel,
            String failureCode,
            String attentionReason,
            String failureMessage,
            String upstreamOrderIdToPersist) {
        String safeCode = (failureCode == null || failureCode.isBlank()) ? "UPSTREAM_ERROR" : failureCode;
        String safeReason = (attentionReason == null || attentionReason.isBlank()) ? "UPSTREAM_FULFILL_FAILED" : attentionReason;
        String safeMsg = failureMessage == null ? "上游自动发卡失败" : (failureMessage.length() > 500 ? failureMessage.substring(0, 500) : failureMessage);

        ShopOrderEntity updatedOrder = requiresNewTx.execute(status -> {
            ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(orderSnapshot.getId());
            if (order == null || "DELIVERED".equals(order.getFulfillmentStatus())) {
                return null;
            }
            UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectById(recordSnapshot.getId());
            Instant now = Instant.now();
            if (rec != null) {
                if (upstreamOrderIdToPersist != null && !upstreamOrderIdToPersist.isBlank()) {
                    rec.setUpstreamOrderId(upstreamOrderIdToPersist.trim());
                }
                rec.setStatus(("TIMEOUT_UNCERTAIN".equals(safeCode) || "UPSTREAM_PROCESSING".equals(safeCode))
                        ? "QUERYING"
                        : "FAILED");
                rec.setFailureCode(safeCode);
                rec.setFailureMessage(safeMsg);
                rec.setUpdatedAt(now);
                fulfillmentRecordMapper.updateById(rec);
            }

            // P0-3 并发退款防护：已退款/退款中/已取消订单严禁覆写回 PAID
            if (!"PAID".equals(order.getPaymentStatus())
                    || "REFUNDING".equals(order.getOrderStatus())
                    || "REFUNDED".equals(order.getOrderStatus())
                    || "CANCELLED".equals(order.getOrderStatus())) {
                return null;
            }

            String fromOrder = order.getOrderStatus();
            String fromPay = order.getPaymentStatus();
            String fromFulfill = order.getFulfillmentStatus();
            order.setOrderStatus("PAID");
            order.setFulfillmentStatus("OUT_OF_STOCK");
            order.setNeedsAttention(1);
            order.setAttentionReason(safeReason);
            order.setUpdatedAt(now);
            shopOrderMapper.updateById(order);

            insertStatusLog(order, fromOrder, fromPay, fromFulfill, "UPSTREAM_WORKER",
                    "Upstream fulfill fallback to todo [" + safeCode + "]: " + safeMsg);
            return order;
        });

        if (updatedOrder != null) {
            ownerAlertService.sendFulfillmentAlert(
                    updatedOrder,
                    channel == null ? "" : channel.getName(),
                    safeCode,
                    safeMsg);
        }
    }

    private void updateChannelBalance(UpstreamChannelEntity channel, BigDecimal balance) {
        if (channel == null || channel.getId() == null || balance == null) {
            return;
        }
        try {
            // P2-1 局部更新，避免 HTTP 前加载的旧实体整行覆写管理员新改配置
            channelMapper.update(
                    null,
                    new LambdaUpdateWrapper<UpstreamChannelEntity>()
                            .eq(UpstreamChannelEntity::getId, channel.getId())
                            .set(UpstreamChannelEntity::getLastBalance, balance.setScale(2, RoundingMode.HALF_UP))
                            .set(UpstreamChannelEntity::getUpdatedAt, Instant.now()));
        } catch (Exception ignored) {
            // non-critical
        }
    }

    private void insertStatusLog(
            ShopOrderEntity order,
            String fromOrderStatus,
            String fromPaymentStatus,
            String fromFulfillmentStatus,
            String source,
            String reason) {
        OrderStatusLogEntity logRow = new OrderStatusLogEntity();
        logRow.setOrderId(order.getId());
        logRow.setFromOrderStatus(fromOrderStatus);
        logRow.setToOrderStatus(order.getOrderStatus());
        logRow.setFromPaymentStatus(fromPaymentStatus);
        logRow.setToPaymentStatus(order.getPaymentStatus());
        logRow.setFromFulfillmentStatus(fromFulfillmentStatus);
        logRow.setToFulfillmentStatus(order.getFulfillmentStatus());
        logRow.setSource(source);
        logRow.setReason(reason.length() > 250 ? reason.substring(0, 250) : reason);
        logRow.setTraceId(TraceIdFilter.currentTraceId());
        logRow.setCreatedAt(Instant.now());
        orderStatusLogMapper.insert(logRow);
    }

    private static String mapAttentionReason(String failureCode) {
        if ("INSUFFICIENT_BALANCE".equals(failureCode)) {
            return "UPSTREAM_INSUFFICIENT_BALANCE";
        }
        if ("IP_FORBIDDEN".equals(failureCode)) {
            return "UPSTREAM_IP_FORBIDDEN";
        }
        if ("PRICE_EXCEEDED".equals(failureCode)) {
            return "UPSTREAM_PRICE_EXCEEDED";
        }
        return "UPSTREAM_FULFILL_FAILED";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String fmt(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
