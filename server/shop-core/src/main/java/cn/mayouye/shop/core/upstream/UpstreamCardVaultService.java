package cn.mayouye.shop.core.upstream;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuditService;
import cn.mayouye.shop.core.admin.AdminInventoryService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 上游出卡台账服务（集中查看、按需显密、批量同步上游 card_status、fail-closed 防重回收与分级 CSV 导出）。
 */
@Service
public class UpstreamCardVaultService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter CSV_TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(SHANGHAI_ZONE);
    private static final int MAX_SYNC_BATCH = 50;
    private static final Set<String> RECYCLABLE_STAGES = Set.of("UNUSED_FRESH", "UNUSED_RETURNED");
    private static final Set<String> BLOCKED_STAGES = Set.of("REDEEMED_SUCCEEDED", "PROCESSING", "DISABLED");

    public record UpstreamCardVaultSummaryVO(
            long totalCards,
            String totalCostAmount,
            long autoPulledCount,
            long manualRescueCount,
            long last30DaysCount,
            long safeRecyclableCount,
            String safeRecyclableAmount,
            long redeemedCount,
            long unusedCount,
            long processingCount,
            long failedReturnedCount,
            double redeemRate,
            long recycledCount,
            String recycledAmount,
            Instant lastSyncedAt) {}

    public record UpstreamCardRecordVO(
            String id,
            String orderId,
            String orderNo,
            String specId,
            String productName,
            String specName,
            String channelId,
            String channelName,
            String upstreamOrderId,
            String upstreamSkuId,
            String sourceType,
            String actualCostPrice,
            String currency,
            String codeMask,
            String deliveryCategory,
            boolean exposedToBuyer,
            String exposureNote,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            String upstreamRedeemStage,
            String upstreamRedeemEmail,
            String upstreamRedeemNote,
            Instant upstreamStageSyncedAt,
            String recycleEligibility,
            String recycleBlockReason,
            String recycledVoucherId,
            String recycledPoolId,
            String recycledPoolName,
            Instant recycledAt,
            Instant succeededAt,
            Instant createdAt) {}

    public record UpstreamCardVaultPageVO(
            UpstreamCardVaultSummaryVO summary,
            int page,
            int pageSize,
            long total,
            List<UpstreamCardRecordVO> items) {}

    public record UpstreamCardRevealVO(
            String id,
            String orderNo,
            String code,
            String codeMask,
            String redeemUrlOverride,
            boolean exposedToBuyer) {}

    public record CardStatusSyncRequest(List<String> ids, String channelId, Integer limit) {}

    public record UpstreamCardSyncStatusResultVO(
            int requestedCount,
            int syncedCount,
            int failedCount,
            Instant syncedAt,
            List<UpstreamCardRecordVO> items) {}

    public record RecycleRequest(
            String targetPoolId,
            Boolean confirmExposedRisk,
            Boolean autoFulfillBackorders) {}

    public record UpstreamCardRecycleResultVO(
            String recordId,
            String recycledVoucherId,
            String targetPoolId,
            String targetPoolName,
            Instant recycledAt,
            int autoFulfilledOrderCount,
            UpstreamCardRecordVO record) {}

    public record ExportRequest(
            String mode,
            String reason,
            String channelId,
            String deliveryCategory,
            String redeemStage,
            Boolean recyclableOnly,
            String keyword,
            Instant from,
            Instant to) {}

    private record LookupMaps(
            Map<Long, ShopOrderEntity> ordersById,
            Map<Long, UpstreamChannelEntity> channelsById,
            Map<Long, VoucherPoolEntity> poolsById) {}

    private record ParsedCardStage(String stage, String maskedEmail, String note) {}

    private final UpstreamFulfillmentRecordMapper recordMapper;
    private final ShopOrderMapper orderMapper;
    private final UpstreamChannelMapper channelMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final UpstreamChannelService channelService;
    private final DujiaoNextProtocolClient protocolClient;
    private final VoucherInventoryService voucherInventoryService;
    private final AdminInventoryService adminInventoryService;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final AdminAuditService auditService;
    private final TransactionTemplate requiresNewTx;

    public UpstreamCardVaultService(
            UpstreamFulfillmentRecordMapper recordMapper,
            ShopOrderMapper orderMapper,
            UpstreamChannelMapper channelMapper,
            VoucherPoolMapper voucherPoolMapper,
            UpstreamChannelService channelService,
            DujiaoNextProtocolClient protocolClient,
            VoucherInventoryService voucherInventoryService,
            AdminInventoryService adminInventoryService,
            AesGcmCryptoService aesGcmCryptoService,
            AdminAuditService auditService,
            PlatformTransactionManager transactionManager) {
        this.recordMapper = recordMapper;
        this.orderMapper = orderMapper;
        this.channelMapper = channelMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.channelService = channelService;
        this.protocolClient = protocolClient;
        this.voucherInventoryService = voucherInventoryService;
        this.adminInventoryService = adminInventoryService;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.auditService = auditService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public UpstreamCardVaultPageVO list(
            String channelId,
            String deliveryCategory,
            String redeemStage,
            Boolean recyclableOnly,
            String keyword,
            Instant from,
            Instant to,
            int page,
            int pageSize) {
        List<UpstreamFulfillmentRecordEntity> allRecords = loadAllCardRecords();
        LookupMaps maps = loadLookupMaps(allRecords);
        List<UpstreamCardRecordVO> allVos = allRecords.stream().map(r -> toVO(r, maps)).toList();

        UpstreamCardVaultSummaryVO summary = buildSummary(allRecords, allVos);
        List<UpstreamCardRecordVO> filtered = applyFilters(
                allVos, channelId, deliveryCategory, redeemStage, recyclableOnly, keyword, from, to);

        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, pageSize));
        int start = Math.min((safePage - 1) * safeSize, filtered.size());
        int end = Math.min(start + safeSize, filtered.size());
        List<UpstreamCardRecordVO> pageItems = filtered.subList(start, end);

        return new UpstreamCardVaultPageVO(summary, safePage, safeSize, filtered.size(), pageItems);
    }

    public UpstreamCardRevealVO reveal(Long id, Long adminId, String ip) {
        UpstreamFulfillmentRecordEntity rec = requireCardRecord(id);
        ShopOrderEntity order = rec.getOrderId() == null ? null : orderMapper.selectById(rec.getOrderId());
        boolean exposed = isExposedToBuyer(order);
        String plainCode = aesGcmCryptoService.decrypt(rec.getCodeCiphertext());

        auditService.record(
                adminId,
                "UPSTREAM_CARD_REVEAL",
                "UPSTREAM_CARD",
                String.valueOf(rec.getId()),
                Map.of(
                        "orderNo", safeStr(rec.getOrderNo()),
                        "codeMask", safeStr(rec.getCodeMask()),
                        "exposedToBuyer", exposed),
                ip);

        return new UpstreamCardRevealVO(
                String.valueOf(rec.getId()),
                safeStr(rec.getOrderNo()),
                plainCode,
                safeStr(rec.getCodeMask()),
                safeStr(rec.getRedeemUrlOverride()),
                exposed);
    }

    public UpstreamCardSyncStatusResultVO syncStatus(CardStatusSyncRequest req, Long adminId, String ip) {
        int limit = (req == null || req.limit() == null)
                ? MAX_SYNC_BATCH
                : Math.max(1, Math.min(MAX_SYNC_BATCH, req.limit()));
        Long filterChannelId = parseOptionalLong(req == null ? null : req.channelId());

        List<UpstreamFulfillmentRecordEntity> allRecords = loadAllCardRecords();
        List<UpstreamFulfillmentRecordEntity> targets = new ArrayList<>();
        if (req != null && req.ids() != null && !req.ids().isEmpty()) {
            Set<Long> wantedIds = new HashSet<>();
            for (String rawId : req.ids()) {
                Long parsed = parseOptionalLong(rawId);
                if (parsed != null) {
                    wantedIds.add(parsed);
                }
            }
            for (UpstreamFulfillmentRecordEntity rec : allRecords) {
                if (wantedIds.contains(rec.getId())) {
                    targets.add(rec);
                    if (targets.size() >= MAX_SYNC_BATCH) {
                        break;
                    }
                }
            }
        } else {
            for (UpstreamFulfillmentRecordEntity rec : allRecords) {
                if (filterChannelId != null && !filterChannelId.equals(rec.getChannelId())) {
                    continue;
                }
                if (rec.getRecycledAt() != null) {
                    continue;
                }
                String st = normalizeStage(rec.getUpstreamRedeemStage());
                if ("REDEEMED_SUCCEEDED".equals(st) || "DISABLED".equals(st)) {
                    continue;
                }
                targets.add(rec);
                if (targets.size() >= limit) {
                    break;
                }
            }
        }

        Instant now = Instant.now();
        int syncedCount = 0;
        int failedCount = 0;

        Map<Long, List<UpstreamFulfillmentRecordEntity>> byChannel = new LinkedHashMap<>();
        for (UpstreamFulfillmentRecordEntity rec : targets) {
            if (!"UPSTREAM_API".equalsIgnoreCase(rec.getSourceType()) || rec.getChannelId() == null) {
                failedCount++;
                continue;
            }
            byChannel.computeIfAbsent(rec.getChannelId(), k -> new ArrayList<>()).add(rec);
        }

        for (Map.Entry<Long, List<UpstreamFulfillmentRecordEntity>> entry : byChannel.entrySet()) {
            Long chId = entry.getKey();
            List<UpstreamFulfillmentRecordEntity> group = entry.getValue();
            UpstreamChannelEntity channel = channelMapper.selectById(chId);
            if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) {
                failedCount += group.size();
                continue;
            }
            try {
                UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);
                Map<String, UpstreamFulfillmentRecordEntity> codeToRecord = new LinkedHashMap<>();
                List<String> plainCodes = new ArrayList<>(group.size());
                for (UpstreamFulfillmentRecordEntity rec : group) {
                    String plain = aesGcmCryptoService.decrypt(rec.getCodeCiphertext()).trim();
                    plainCodes.add(plain);
                    codeToRecord.put(plain, rec);
                }

                Map<String, ParsedCardStage> stageMap = fetchCardStatusBatch(channel, creds, plainCodes);
                for (Map.Entry<String, UpstreamFulfillmentRecordEntity> item : codeToRecord.entrySet()) {
                    ParsedCardStage parsed = stageMap.get(item.getKey());
                    if (parsed == null) {
                        failedCount++;
                        continue;
                    }
                    UpstreamFulfillmentRecordEntity rec = item.getValue();
                    applyParsedStage(rec, parsed, now);
                    recordMapper.updateById(rec);
                    syncedCount++;
                }
            } catch (Exception ex) {
                failedCount += group.size();
            }
        }

        auditService.record(
                adminId,
                "UPSTREAM_CARD_SYNC_STATUS",
                "UPSTREAM_CARD",
                filterChannelId == null ? "batch" : String.valueOf(filterChannelId),
                Map.of(
                        "requestedCount", targets.size(),
                        "syncedCount", syncedCount,
                        "failedCount", failedCount),
                ip);

        LookupMaps maps = loadLookupMaps(targets);
        List<UpstreamCardRecordVO> updatedVos = targets.stream().map(r -> toVO(r, maps)).toList();
        return new UpstreamCardSyncStatusResultVO(targets.size(), syncedCount, failedCount, now, updatedVos);
    }

    public UpstreamCardRecycleResultVO recycle(Long id, RecycleRequest req, Long adminId, String ip) {
        if (req == null || req.targetPoolId() == null || req.targetPoolId().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "请选择目标本地卡密库存池");
        }
        Long targetPoolId = parseRequiredLong(req.targetPoolId(), "目标库存池 ID 格式非法");
        VoucherPoolEntity targetPool = voucherPoolMapper.selectById(targetPoolId);
        if (targetPool == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "目标本地卡密库存池不存在");
        }

        UpstreamFulfillmentRecordEntity snapshot = requireCardRecord(id);
        if (snapshot.getRecycledAt() != null || snapshot.getRecycledVoucherId() != null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "该上游卡密已回收进本地池，严禁重复回收");
        }

        String plainCode = aesGcmCryptoService.decrypt(snapshot.getCodeCiphertext()).trim();
        Instant now = Instant.now();

        // 1. 事务外执行实时上游 card_status 复检（严格 fail-closed：上游不可达、已核销、直充中、已作废一律拦截）
        if ("UPSTREAM_API".equalsIgnoreCase(snapshot.getSourceType()) && snapshot.getChannelId() != null) {
            UpstreamChannelEntity channel = channelMapper.selectById(snapshot.getChannelId());
            if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) {
                throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "对应上游渠道不存在或已停用，无法实时复检卡密核销状态，已拦截回收");
            }
            ParsedCardStage liveStage;
            try {
                UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);
                Map<String, ParsedCardStage> batch = fetchCardStatusBatch(channel, creds, List.of(plainCode));
                liveStage = batch.get(plainCode);
            } catch (Exception ex) {
                throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "回收前实时核验上游卡密状态失败，为防二次销售已用卡已自动拦截");
            }
            if (liveStage == null) {
                throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "上游未返回该卡密的核销状态，已按安全策略拦截回收");
            }
            applyParsedStage(snapshot, liveStage, now);
            recordMapper.updateById(snapshot);

            if (!RECYCLABLE_STAGES.contains(liveStage.stage())) {
                throw new BusinessException(
                        ErrorCode.INVALID_ORDER_STATE,
                        "上游实时核验显示该卡密状态为 " + stageLabel(liveStage.stage()) + "，禁止回收至本地库存池");
            }
        } else {
            String currentStage = normalizeStage(snapshot.getUpstreamRedeemStage());
            if (BLOCKED_STAGES.contains(currentStage)) {
                throw new BusinessException(
                        ErrorCode.INVALID_ORDER_STATE,
                        "该卡密当前状态为 " + stageLabel(currentStage) + "，禁止回收至本地库存池");
            }
        }

        // 2. 短事务内行锁幂等写入本地卡密池 + 锁定原记录
        record RecycleTxOutput(UpstreamFulfillmentRecordEntity record, VoucherCodeEntity voucher, boolean exposed) {}

        RecycleTxOutput txOut = requiresNewTx.execute(status -> {
            UpstreamFulfillmentRecordEntity locked = recordMapper.selectByIdForUpdate(id);
            if (locked == null || locked.getCodeCiphertext() == null) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "上游卡密记录不存在");
            }
            if (locked.getRecycledAt() != null || locked.getRecycledVoucherId() != null) {
                throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "该上游卡密已回收进本地池，严禁重复回收");
            }
            String lockedStage = normalizeStage(locked.getUpstreamRedeemStage());
            if (BLOCKED_STAGES.contains(lockedStage)) {
                throw new BusinessException(
                        ErrorCode.INVALID_ORDER_STATE,
                        "该卡密当前状态为 " + stageLabel(lockedStage) + "，禁止回收至本地库存池");
            }

            ShopOrderEntity order = locked.getOrderId() == null ? null : orderMapper.selectById(locked.getOrderId());
            boolean exposed = isExposedToBuyer(order);
            if (exposed && !Boolean.TRUE.equals(req.confirmExposedRisk())) {
                throw new BusinessException(
                        ErrorCode.INVALID_PARAM,
                        "该卡密曾向原买家显密或发送邮件，存在被抢兑风险，请勾选二次风险确认后再回收");
            }

            VoucherCodeEntity imported;
            try {
                imported = voucherInventoryService.importVoucherCode(
                        targetPool.getId(),
                        "RECYCLE-" + safeStr(locked.getOrderNo()),
                        plainCode,
                        adminId);
            } catch (DataIntegrityViolationException dup) {
                throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "该卡密已存在于本地库存池，不可重复回收");
            }

            Instant recycledAt = Instant.now();
            locked.setRecycledVoucherId(imported.getId());
            locked.setRecycledPoolId(targetPool.getId());
            locked.setRecycledAt(recycledAt);
            locked.setRecycledBy(adminId);
            locked.setUpdatedAt(recycledAt);
            recordMapper.updateById(locked);
            return new RecycleTxOutput(locked, imported, exposed);
        });

        if (txOut == null) {
            throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "回收事务执行失败");
        }

        // 3. 事务提交后按需唤醒同规格缺货待发单自动补发
        int autoFulfilled = 0;
        if (Boolean.TRUE.equals(req.autoFulfillBackorders()) && "ACTIVE".equals(targetPool.getStatus())) {
            autoFulfilled = adminInventoryService.wakeUpOutOfStockOrders(targetPool, adminId);
        }

        auditService.record(
                adminId,
                "RECYCLE_UPSTREAM_CARD",
                "UPSTREAM_CARD",
                String.valueOf(txOut.record().getId()),
                Map.of(
                        "orderNo", safeStr(txOut.record().getOrderNo()),
                        "codeMask", safeStr(txOut.record().getCodeMask()),
                        "targetPoolId", targetPool.getId(),
                        "recycledVoucherId", txOut.voucher().getId(),
                        "exposedToBuyer", txOut.exposed(),
                        "autoFulfilledOrderCount", autoFulfilled),
                ip);

        LookupMaps maps = loadLookupMaps(List.of(txOut.record()));
        UpstreamCardRecordVO vo = toVO(txOut.record(), maps);
        return new UpstreamCardRecycleResultVO(
                String.valueOf(txOut.record().getId()),
                String.valueOf(txOut.voucher().getId()),
                String.valueOf(targetPool.getId()),
                safeStr(targetPool.getName()),
                txOut.record().getRecycledAt(),
                autoFulfilled,
                vo);
    }

    public byte[] export(ExportRequest req, Long adminId, String ip) {
        String mode = (req == null || req.mode() == null || req.mode().isBlank())
                ? "MASKED_RECON"
                : req.mode().trim().toUpperCase(Locale.ROOT);
        boolean plaintext = "PLAINTEXT_UNDELIVERED".equals(mode);
        if (!plaintext && !"MASKED_RECON".equals(mode)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "导出模式仅支持 MASKED_RECON 或 PLAINTEXT_UNDELIVERED");
        }
        String reason = req == null || req.reason() == null ? "" : req.reason().trim();
        if (plaintext && reason.length() < 6) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "显密导出必须填写不少于 6 个字符的审计原因");
        }

        List<UpstreamFulfillmentRecordEntity> allRecords = loadAllCardRecords();
        Map<Long, UpstreamFulfillmentRecordEntity> recordById = new HashMap<>(allRecords.size());
        for (UpstreamFulfillmentRecordEntity r : allRecords) {
            recordById.put(r.getId(), r);
        }
        LookupMaps maps = loadLookupMaps(allRecords);
        List<UpstreamCardRecordVO> allVos = allRecords.stream().map(r -> toVO(r, maps)).toList();
        List<UpstreamCardRecordVO> filtered = applyFilters(
                allVos,
                req == null ? null : req.channelId(),
                req == null ? null : req.deliveryCategory(),
                req == null ? null : req.redeemStage(),
                req == null ? null : req.recyclableOnly(),
                req == null ? null : req.keyword(),
                req == null ? null : req.from(),
                req == null ? null : req.to());

        List<UpstreamCardRecordVO> exportRows = new ArrayList<>();
        for (UpstreamCardRecordVO vo : filtered) {
            if (plaintext) {
                // 机械硬过滤：明文导出绝对只允许「未交付留存且未暴露且未回收」的干净记录
                if (vo.exposedToBuyer() || vo.recycledAt() != null || !"UNDELIVERED_SAFE".equals(vo.deliveryCategory())) {
                    continue;
                }
            }
            exportRows.add(vo);
        }

        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append("订单号,商品规格,上游渠道,上游单号,实际进货价,卡密,交付暴露态,上游核销态,回收状态,拉卡时间\r\n");
        for (UpstreamCardRecordVO vo : exportRows) {
            String cardText = vo.codeMask();
            if (plaintext) {
                UpstreamFulfillmentRecordEntity raw = recordById.get(Long.valueOf(vo.id()));
                if (raw == null || raw.getCodeCiphertext() == null) {
                    continue;
                }
                cardText = aesGcmCryptoService.decrypt(raw.getCodeCiphertext());
            }
            String productSpec = (safeStr(vo.productName()) + " " + safeStr(vo.specName())).trim();
            String costText = vo.actualCostPrice() == null ? "" : vo.actualCostPrice() + " " + safeStr(vo.currency());
            String timeText = vo.succeededAt() != null
                    ? CSV_TIME_FMT.format(vo.succeededAt())
                    : (vo.createdAt() != null ? CSV_TIME_FMT.format(vo.createdAt()) : "");

            sb.append(csvCell(vo.orderNo())).append(',')
                    .append(csvCell(productSpec)).append(',')
                    .append(csvCell(vo.channelName())).append(',')
                    .append(csvCell(vo.upstreamOrderId())).append(',')
                    .append(csvCell(costText)).append(',')
                    .append(csvCell(cardText)).append(',')
                    .append(csvCell(vo.exposureNote())).append(',')
                    .append(csvCell(stageLabel(vo.upstreamRedeemStage()))).append(',')
                    .append(csvCell(vo.recycledAt() != null ? "已回收(" + safeStr(vo.recycledPoolName()) + ")" : "未回收")).append(',')
                    .append(csvCell(timeText))
                    .append("\r\n");
        }

        auditService.record(
                adminId,
                plaintext ? "EXPORT_UPSTREAM_PLAINTEXT" : "EXPORT_UPSTREAM_MASKED",
                "UPSTREAM_CARD",
                "export",
                Map.of(
                        "mode", mode,
                        "matchedCount", exportRows.size(),
                        "reason", plaintext ? reason : "masked-reconciliation"),
                ip);

        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private Map<String, ParsedCardStage> fetchCardStatusBatch(
            UpstreamChannelEntity channel,
            UpstreamChannelService.UpstreamCredentials creds,
            List<String> plainCodes) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "card_status");
        payload.put("codes", plainCodes);
        String body = JSON.writeValueAsString(payload);

        HttpResponse<String> resp = protocolClient.redeem(channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), body);
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("upstream card_status HTTP " + resp.statusCode());
        }
        JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
        if (!UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode())) {
            throw new IllegalStateException("upstream card_status returned non-success");
        }
        JsonNode data = UpstreamChannelService.unwrapData(root);
        return parseCardStatusResponse(data, plainCodes);
    }

    static Map<String, ParsedCardStage> parseCardStatusResponse(JsonNode data, List<String> requestedCodes) {
        Map<String, ParsedCardStage> result = new HashMap<>();
        if (data == null || data.isMissingNode() || data.isNull()) {
            return result;
        }
        JsonNode arr = null;
        if (data.isArray()) {
            arr = data;
        } else {
            for (String key : List.of("cards", "items", "results", "list", "records")) {
                if (data.path(key).isArray()) {
                    arr = data.path(key);
                    break;
                }
            }
        }
        if (arr != null && arr.isArray()) {
            for (int i = 0; i < arr.size(); i++) {
                JsonNode item = arr.get(i);
                String code = UpstreamChannelService.extractText(item, "code", "card_code", "cdk");
                if (code.isBlank() && requestedCodes.size() == 1 && arr.size() == 1) {
                    code = requestedCodes.get(0);
                }
                if (!code.isBlank()) {
                    result.put(code.trim(), extractStageFromNode(item));
                }
            }
            return result;
        }
        // 兼容按 code 为键的对象结构 {"cards": {"OC-...": {...}}}
        JsonNode objMap = data.path("cards").isObject() ? data.path("cards") : (data.isObject() ? data : null);
        if (objMap != null && objMap.isObject()) {
            for (String code : requestedCodes) {
                JsonNode entry = objMap.path(code);
                if (entry.isObject()) {
                    result.put(code, extractStageFromNode(entry));
                }
            }
            if (result.isEmpty() && requestedCodes.size() == 1
                    && (!UpstreamChannelService.extractText(objMap, "stage", "codeStatus", "code_status", "status").isBlank())) {
                result.put(requestedCodes.get(0), extractStageFromNode(objMap));
            }
        }
        return result;
    }

    private static ParsedCardStage extractStageFromNode(JsonNode item) {
        String rawStage = UpstreamChannelService.extractText(item, "stage", "cardStage", "card_stage", "codeStatus", "code_status", "status");
        String email = UpstreamChannelService.extractText(
                item, "maskedTargetEmail", "masked_target_email", "targetEmail", "target_email", "accountMasked", "email");
        String note = UpstreamChannelService.extractText(
                item, "lastFailureReason", "last_failure_reason", "failureMessage", "failure_message", "note", "reason");
        return new ParsedCardStage(normalizeStage(rawStage), truncate(email, 120), truncate(note, 250));
    }

    private static void applyParsedStage(UpstreamFulfillmentRecordEntity rec, ParsedCardStage parsed, Instant now) {
        rec.setUpstreamRedeemStage(parsed.stage());
        rec.setUpstreamRedeemEmail(parsed.maskedEmail());
        rec.setUpstreamRedeemNote(parsed.note());
        rec.setUpstreamStageSyncedAt(now);
        rec.setUpdatedAt(now);
    }

    private List<UpstreamFulfillmentRecordEntity> loadAllCardRecords() {
        List<UpstreamFulfillmentRecordEntity> raw = recordMapper.selectList(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .isNotNull(UpstreamFulfillmentRecordEntity::getCodeCiphertext)
                        .orderByDesc(UpstreamFulfillmentRecordEntity::getCreatedAt)
                        .orderByDesc(UpstreamFulfillmentRecordEntity::getId));
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(r -> r.getCodeCiphertext() != null && r.getCodeCiphertext().length > 0)
                .sorted(Comparator.comparing(
                        (UpstreamFulfillmentRecordEntity r) -> r.getCreatedAt() == null ? Instant.EPOCH : r.getCreatedAt(),
                        Comparator.reverseOrder()))
                .toList();
    }

    private LookupMaps loadLookupMaps(List<UpstreamFulfillmentRecordEntity> records) {
        Set<Long> orderIds = new HashSet<>();
        Set<Long> channelIds = new HashSet<>();
        Set<Long> poolIds = new HashSet<>();
        for (UpstreamFulfillmentRecordEntity r : records) {
            if (r.getOrderId() != null) orderIds.add(r.getOrderId());
            if (r.getChannelId() != null) channelIds.add(r.getChannelId());
            if (r.getRecycledPoolId() != null) poolIds.add(r.getRecycledPoolId());
        }

        Map<Long, ShopOrderEntity> orders = new HashMap<>();
        if (!orderIds.isEmpty()) {
            List<ShopOrderEntity> list = orderMapper.selectBatchIds(orderIds);
            if (list != null) {
                for (ShopOrderEntity o : list) {
                    orders.put(o.getId(), o);
                }
            }
        }
        Map<Long, UpstreamChannelEntity> channels = new HashMap<>();
        if (!channelIds.isEmpty()) {
            List<UpstreamChannelEntity> list = channelMapper.selectBatchIds(channelIds);
            if (list != null) {
                for (UpstreamChannelEntity c : list) {
                    channels.put(c.getId(), c);
                }
            }
        }
        Map<Long, VoucherPoolEntity> pools = new HashMap<>();
        if (!poolIds.isEmpty()) {
            List<VoucherPoolEntity> list = voucherPoolMapper.selectBatchIds(poolIds);
            if (list != null) {
                for (VoucherPoolEntity p : list) {
                    pools.put(p.getId(), p);
                }
            }
        }
        return new LookupMaps(orders, channels, pools);
    }

    private UpstreamCardRecordVO toVO(UpstreamFulfillmentRecordEntity r, LookupMaps maps) {
        ShopOrderEntity order = r.getOrderId() == null ? null : maps.ordersById().get(r.getOrderId());
        UpstreamChannelEntity channel = r.getChannelId() == null ? null : maps.channelsById().get(r.getChannelId());
        VoucherPoolEntity pool = r.getRecycledPoolId() == null ? null : maps.poolsById().get(r.getRecycledPoolId());

        boolean exposed = isExposedToBuyer(order);
        String exposureNote = resolveExposureNote(order, r);
        String deliveryCategory = r.getRecycledAt() != null
                ? "RECYCLED"
                : (!exposed ? "UNDELIVERED_SAFE" : "DELIVERED_EXPOSED");
        String stage = normalizeStage(r.getUpstreamRedeemStage());

        String recycleEligibility;
        String recycleBlockReason = "";
        if (r.getRecycledAt() != null || r.getRecycledVoucherId() != null) {
            recycleEligibility = "RECYCLED";
            recycleBlockReason = "已回收进本地库存池";
        } else if (BLOCKED_STAGES.contains(stage)) {
            recycleEligibility = "BLOCKED";
            recycleBlockReason = "上游状态为" + stageLabel(stage) + "，机械禁止回收";
        } else if (!exposed) {
            recycleEligibility = "SAFE_RECYCLABLE";
        } else {
            recycleEligibility = "CAUTION_EXPOSED";
        }

        String channelName = channel != null
                ? safeStr(channel.getName())
                : ("MANUAL_RESCUE".equalsIgnoreCase(r.getSourceType()) ? "人工救急补卡" : "未知渠道");

        return new UpstreamCardRecordVO(
                String.valueOf(r.getId()),
                r.getOrderId() == null ? "" : String.valueOf(r.getOrderId()),
                safeStr(r.getOrderNo()),
                order == null || order.getSpecId() == null ? null : String.valueOf(order.getSpecId()),
                order == null ? "" : safeStr(order.getProductNameSnapshot()),
                order == null ? "" : safeStr(order.getSpecNameSnapshot()),
                r.getChannelId() == null ? null : String.valueOf(r.getChannelId()),
                channelName,
                safeStr(r.getUpstreamOrderId()),
                safeStr(r.getUpstreamSkuId()),
                safeStr(r.getSourceType()).isBlank() ? "UPSTREAM_API" : r.getSourceType(),
                r.getActualCostPrice() == null ? null : fmtMoney(r.getActualCostPrice()),
                channel == null || safeStr(channel.getBalanceCurrency()).isBlank() ? "CNY" : channel.getBalanceCurrency(),
                safeStr(r.getCodeMask()),
                deliveryCategory,
                exposed,
                exposureNote,
                order == null ? "" : safeStr(order.getOrderStatus()),
                order == null ? "" : safeStr(order.getPaymentStatus()),
                order == null ? "" : safeStr(order.getFulfillmentStatus()),
                stage,
                safeStr(r.getUpstreamRedeemEmail()),
                safeStr(r.getUpstreamRedeemNote()),
                r.getUpstreamStageSyncedAt(),
                recycleEligibility,
                recycleBlockReason,
                r.getRecycledVoucherId() == null ? null : String.valueOf(r.getRecycledVoucherId()),
                r.getRecycledPoolId() == null ? null : String.valueOf(r.getRecycledPoolId()),
                pool == null ? "" : safeStr(pool.getName()),
                r.getRecycledAt(),
                r.getSucceededAt(),
                r.getCreatedAt());
    }

    private UpstreamCardVaultSummaryVO buildSummary(
            List<UpstreamFulfillmentRecordEntity> records, List<UpstreamCardRecordVO> vos) {
        Instant thirtyDaysAgo = Instant.now().minus(Duration.ofDays(30));
        BigDecimal totalCost = BigDecimal.ZERO;
        BigDecimal safeRecyclableAmt = BigDecimal.ZERO;
        BigDecimal recycledAmt = BigDecimal.ZERO;
        long autoCount = 0;
        long manualCount = 0;
        long last30 = 0;
        long safeRecyclable = 0;
        long redeemed = 0;
        long unused = 0;
        long processing = 0;
        long failedReturned = 0;
        long recycled = 0;
        Instant lastSynced = null;

        for (int i = 0; i < vos.size(); i++) {
            UpstreamFulfillmentRecordEntity r = records.get(i);
            UpstreamCardRecordVO vo = vos.get(i);
            BigDecimal cost = r.getActualCostPrice() == null ? BigDecimal.ZERO : r.getActualCostPrice();
            totalCost = totalCost.add(cost);

            if ("MANUAL_RESCUE".equalsIgnoreCase(vo.sourceType())) {
                manualCount++;
            } else {
                autoCount++;
            }
            if (r.getCreatedAt() != null && !r.getCreatedAt().isBefore(thirtyDaysAgo)) {
                last30++;
            }
            if ("SAFE_RECYCLABLE".equals(vo.recycleEligibility())) {
                safeRecyclable++;
                safeRecyclableAmt = safeRecyclableAmt.add(cost);
            }
            if (vo.recycledAt() != null) {
                recycled++;
                recycledAmt = recycledAmt.add(cost);
            }
            switch (vo.upstreamRedeemStage()) {
                case "REDEEMED_SUCCEEDED" -> redeemed++;
                case "UNUSED_FRESH" -> unused++;
                case "UNUSED_RETURNED" -> {
                    unused++;
                    failedReturned++;
                }
                case "PROCESSING" -> processing++;
                default -> {}
            }
            if (r.getUpstreamStageSyncedAt() != null
                    && (lastSynced == null || r.getUpstreamStageSyncedAt().isAfter(lastSynced))) {
                lastSynced = r.getUpstreamStageSyncedAt();
            }
        }

        double redeemRate = vos.isEmpty()
                ? 0.0
                : BigDecimal.valueOf(redeemed * 100.0 / vos.size())
                        .setScale(1, RoundingMode.HALF_UP)
                        .doubleValue();

        return new UpstreamCardVaultSummaryVO(
                vos.size(),
                fmtMoney(totalCost),
                autoCount,
                manualCount,
                last30,
                safeRecyclable,
                fmtMoney(safeRecyclableAmt),
                redeemed,
                unused,
                processing,
                failedReturned,
                redeemRate,
                recycled,
                fmtMoney(recycledAmt),
                lastSynced);
    }

    private List<UpstreamCardRecordVO> applyFilters(
            List<UpstreamCardRecordVO> all,
            String channelId,
            String deliveryCategory,
            String redeemStage,
            Boolean recyclableOnly,
            String keyword,
            Instant from,
            Instant to) {
        String chFilter = channelId == null ? "" : channelId.trim();
        String delivFilter = deliveryCategory == null ? "" : deliveryCategory.trim().toUpperCase(Locale.ROOT);
        String stageFilter = redeemStage == null ? "" : redeemStage.trim().toUpperCase(Locale.ROOT);
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);

        List<UpstreamCardRecordVO> out = new ArrayList<>();
        for (UpstreamCardRecordVO vo : all) {
            if (!chFilter.isEmpty() && !chFilter.equals(vo.channelId())) {
                continue;
            }
            if (!delivFilter.isEmpty() && !"ALL".equals(delivFilter) && !delivFilter.equals(vo.deliveryCategory())) {
                continue;
            }
            if (!stageFilter.isEmpty() && !"ALL".equals(stageFilter) && !stageFilter.equals(vo.upstreamRedeemStage())) {
                continue;
            }
            if (Boolean.TRUE.equals(recyclableOnly)
                    && !"SAFE_RECYCLABLE".equals(vo.recycleEligibility())
                    && !"CAUTION_EXPOSED".equals(vo.recycleEligibility())) {
                continue;
            }
            if (!kw.isEmpty()) {
                boolean matched = safeStr(vo.orderNo()).toLowerCase(Locale.ROOT).contains(kw)
                        || safeStr(vo.upstreamOrderId()).toLowerCase(Locale.ROOT).contains(kw)
                        || safeStr(vo.codeMask()).toLowerCase(Locale.ROOT).contains(kw)
                        || safeStr(vo.productName()).toLowerCase(Locale.ROOT).contains(kw)
                        || safeStr(vo.specName()).toLowerCase(Locale.ROOT).contains(kw)
                        || safeStr(vo.upstreamRedeemEmail()).toLowerCase(Locale.ROOT).contains(kw);
                if (!matched) {
                    continue;
                }
            }
            Instant ts = vo.createdAt();
            if (from != null && (ts == null || ts.isBefore(from))) {
                continue;
            }
            if (to != null && (ts == null || ts.isAfter(to))) {
                continue;
            }
            out.add(vo);
        }
        return out;
    }

    private UpstreamFulfillmentRecordEntity requireCardRecord(Long id) {
        if (id == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "上游卡密记录 ID 不能为空");
        }
        UpstreamFulfillmentRecordEntity rec = recordMapper.selectById(id);
        if (rec == null || rec.getCodeCiphertext() == null || rec.getCodeCiphertext().length == 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "上游卡密记录不存在或尚未出卡");
        }
        return rec;
    }

    static boolean isExposedToBuyer(ShopOrderEntity order) {
        if (order == null) {
            return false;
        }
        return order.getVoucherViewedAt() != null
                || order.getDeliveryEmailSentAt() != null
                || "DELIVERED".equalsIgnoreCase(order.getFulfillmentStatus());
    }

    private static String resolveExposureNote(ShopOrderEntity order, UpstreamFulfillmentRecordEntity rec) {
        if (rec.getRecycledAt() != null) {
            return "已回收进本地库存池";
        }
        if (order == null) {
            return "从未显密·未发邮·安全";
        }
        if (!isExposedToBuyer(order)) {
            if ("REFUNDED".equalsIgnoreCase(order.getOrderStatus())
                    || "REFUNDING".equalsIgnoreCase(order.getOrderStatus())
                    || "CANCELLED".equalsIgnoreCase(order.getOrderStatus())) {
                return "退款拦截留存·从未显密未发邮";
            }
            return "从未显密·未发邮·安全";
        }
        if (order.getVoucherViewedAt() != null && order.getDeliveryEmailSentAt() != null) {
            return "买家已显密且已发卡密邮件";
        }
        if (order.getVoucherViewedAt() != null) {
            return "买家已在订单页显密";
        }
        if (order.getDeliveryEmailSentAt() != null) {
            return "已发送卡密邮件至买家";
        }
        return "已交付买家订单";
    }

    static String normalizeStage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "UNKNOWN";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "unused_fresh", "unused", "fresh" -> "UNUSED_FRESH";
            case "unused_returned", "returned", "failed_returned" -> "UNUSED_RETURNED";
            case "processing", "redeeming", "pending", "awaiting_captcha" -> "PROCESSING";
            case "redeemed_succeeded", "redeemed", "used", "succeeded", "completed" -> "REDEEMED_SUCCEEDED";
            case "disabled", "void", "revoked", "expired", "invalid" -> "DISABLED";
            default -> "UNKNOWN";
        };
    }

    private static String stageLabel(String stage) {
        return switch (normalizeStage(stage)) {
            case "UNUSED_FRESH" -> "未核销可用";
            case "UNUSED_RETURNED" -> "失败已退卡可重兑";
            case "PROCESSING" -> "官网直充中";
            case "REDEEMED_SUCCEEDED" -> "已核销成功";
            case "DISABLED" -> "已作废";
            default -> "待同步";
        };
    }

    static String csvCell(String raw) {
        String s = raw == null ? "" : raw;
        if (!s.isEmpty()) {
            char first = s.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                s = "'" + s;
            }
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String fmtMoney(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static Long parseOptionalLong(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Long parseRequiredLong(String raw, String msg) {
        Long val = parseOptionalLong(raw);
        if (val == null || val <= 0L) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, msg);
        }
        return val;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
