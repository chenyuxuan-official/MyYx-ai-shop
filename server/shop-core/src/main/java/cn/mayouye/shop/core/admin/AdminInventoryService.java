package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.infra.outbox.OutboxDispatcher;
import cn.mayouye.shop.infra.persistence.entity.InventoryLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.InventoryLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端卡密库存池管理、批量加密导入去重、脱敏列表、审计显密、作废与缺货补发唤醒服务。
 */
@Service
public class AdminInventoryService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Set<String> VALID_POOL_STATUS = Set.of("ACTIVE", "PAUSED");

    public record VoucherPoolVO(
            String id,
            String specId,
            String specName,
            String name,
            int lowStockThreshold,
            String status,
            int availableCount,
            int deliveredCount,
            int invalidCount,
            boolean lowStock,
            Instant createdAt,
            Instant updatedAt) {}

    public record VoucherPoolCommand(
            String specId,
            String name,
            Integer lowStockThreshold,
            String status) {}

    public record VoucherImportResultVO(
            String batchNo,
            int successCount,
            int duplicateCount,
            List<Integer> failedLines,
            int autoFulfilledOrders,
            int remainingWaitingOrders) {}

    public record VoucherCodeItemVO(
            String id,
            String poolId,
            String batchNo,
            String codeMask,
            String status,
            String orderId,
            Instant deliveredAt,
            Instant invalidatedAt,
            Instant createdAt) {}

    public record VoucherRevealVO(
            String id,
            String poolId,
            String batchNo,
            String status,
            String code) {}

    public record InventoryLogVO(
            String id,
            String poolId,
            String voucherCodeId,
            String action,
            String orderId,
            String batchNo,
            String operatorId,
            String reason,
            Instant createdAt) {}

    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final InventoryLogMapper inventoryLogMapper;
    private final ProductSpecMapper productSpecMapper;
    private final ShopOrderMapper shopOrderMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final OutboxDispatcher outboxDispatcher;
    private final VoucherInventoryService voucherInventoryService;
    private final AdminAuditService auditService;
    private final TransactionTemplate singleOrderTx;

    public AdminInventoryService(
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            InventoryLogMapper inventoryLogMapper,
            ProductSpecMapper productSpecMapper,
            ShopOrderMapper shopOrderMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            OutboxTaskMapper outboxTaskMapper,
            OutboxDispatcher outboxDispatcher,
            VoucherInventoryService voucherInventoryService,
            AdminAuditService auditService,
            PlatformTransactionManager transactionManager) {
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.inventoryLogMapper = inventoryLogMapper;
        this.productSpecMapper = productSpecMapper;
        this.shopOrderMapper = shopOrderMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.outboxDispatcher = outboxDispatcher;
        this.voucherInventoryService = voucherInventoryService;
        this.auditService = auditService;
        this.singleOrderTx = new TransactionTemplate(transactionManager);
    }

    public List<VoucherPoolVO> listPools() {
        return listPools(false);
    }

    public List<VoucherPoolVO> listPools(boolean includeArchived) {
        List<VoucherPoolEntity> pools = voucherPoolMapper.selectList(
                new LambdaQueryWrapper<VoucherPoolEntity>().orderByDesc(VoucherPoolEntity::getId));
        if (pools.isEmpty()) {
            return List.of();
        }
        Set<Long> specIds = pools.stream()
                .map(VoucherPoolEntity::getSpecId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, ProductSpecEntity> specMap = specIds.isEmpty()
                ? Map.of()
                : productSpecMapper.selectBatchIds(specIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                ProductSpecEntity::getId,
                                java.util.function.Function.identity(),
                                (a, b) -> a));
        return pools.stream()
                .filter(pool -> {
                    if (includeArchived) {
                        return true;
                    }
                    ProductSpecEntity spec = specMap.get(pool.getSpecId());
                    return spec == null || !"ARCHIVED".equals(spec.getStatus());
                })
                .map(pool -> toPoolVO(pool, specMap.get(pool.getSpecId())))
                .toList();
    }

    @Transactional
    public VoucherPoolVO createPool(VoucherPoolCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池名称不能为空");
        }
        Long specId = parseId(cmd.specId(), "specId");
        ProductSpecEntity spec = productSpecMapper.selectOne(new LambdaQueryWrapper<ProductSpecEntity>()
                .eq(ProductSpecEntity::getId, specId)
                .last("FOR UPDATE"));
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "关联商品规格不存在");
        }
        if ("ARCHIVED".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "已归档商品不允许创建卡密库存池");
        }
        Long exists = voucherPoolMapper.selectCount(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, specId));
        if (exists != null && exists > 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "该规格已绑定卡密库存池");
        }
        String status = normalizePoolStatus(cmd.status(), "ACTIVE");
        Instant now = Instant.now();
        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(specId);
        pool.setName(cmd.name().trim());
        pool.setLowStockThreshold(cmd.lowStockThreshold() == null ? 5 : Math.max(0, cmd.lowStockThreshold()));
        pool.setStatus(status);
        pool.setCreatedAt(now);
        pool.setUpdatedAt(now);
        voucherPoolMapper.insert(pool);
        auditService.record(adminId, "VOUCHER_POOL_CREATE", "VOUCHER_POOL", String.valueOf(pool.getId()), Map.of("specId", specId, "name", pool.getName()), ip);
        return toPoolVO(pool);
    }

    @Transactional
    public VoucherPoolVO updatePool(Long id, VoucherPoolCommand cmd, Long adminId, String ip) {
        VoucherPoolEntity snapshot = voucherPoolMapper.selectById(id);
        if (snapshot == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池不存在");
        }
        ProductSpecEntity spec = productSpecMapper.selectOne(new LambdaQueryWrapper<ProductSpecEntity>()
                .eq(ProductSpecEntity::getId, snapshot.getSpecId())
                .last("FOR UPDATE"));
        if (spec != null && "ARCHIVED".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "已归档商品不允许修改卡密库存池");
        }
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getId, id)
                .last("FOR UPDATE"));
        if (pool == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池不存在");
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            pool.setName(cmd.name().trim());
        }
        if (cmd.lowStockThreshold() != null) {
            pool.setLowStockThreshold(Math.max(0, cmd.lowStockThreshold()));
        }
        if (cmd.status() != null && !cmd.status().isBlank()) {
            pool.setStatus(normalizePoolStatus(cmd.status(), pool.getStatus()));
        }
        pool.setUpdatedAt(Instant.now());
        voucherPoolMapper.updateById(pool);
        auditService.record(adminId, "VOUCHER_POOL_UPDATE", "VOUCHER_POOL", String.valueOf(id), Map.of("name", pool.getName(), "lowStockThreshold", pool.getLowStockThreshold(), "status", pool.getStatus()), ip);
        return toPoolVO(pool);
    }

    /**
     * 批量导入卡密（逐行独立写入防止单行重复回滚整批，补货后自动唤醒同规格 OUT_OF_STOCK 订单补发）。
     */
    public VoucherImportResultVO importCodes(
            Long poolId, String batchNo, String rawCodesText, Long adminId, String ip) {
        return importCodes(poolId, batchNo, rawCodesText, true, adminId, ip);
    }

    public VoucherImportResultVO importCodes(
            Long poolId, String batchNo, String rawCodesText, boolean autoFulfill, Long adminId, String ip) {
        VoucherPoolEntity pool = voucherPoolMapper.selectById(poolId);
        if (pool == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池不存在");
        }
        ProductSpecEntity spec = productSpecMapper.selectById(pool.getSpecId());
        if (spec != null && "ARCHIVED".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "已归档商品不允许导入卡密");
        }
        if (rawCodesText == null || rawCodesText.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "导入内容不能为空");
        }
        String effectiveBatch = (batchNo == null || batchNo.isBlank())
                ? "BATCH-" + Instant.now().toEpochMilli()
                : batchNo.trim();

        int success = 0;
        int duplicate = 0;
        List<Integer> failedLines = new ArrayList<>();
        String[] lines = rawCodesText.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String code = lines[i].trim();
            if (code.isEmpty()) {
                continue;
            }
            if (code.length() > 512) {
                failedLines.add(i + 1);
                continue;
            }
            try {
                voucherInventoryService.importVoucherCode(poolId, effectiveBatch, code, adminId);
                success++;
            } catch (DuplicateKeyException dupEx) {
                duplicate++;
            } catch (BusinessException bizEx) {
                throw bizEx;
            } catch (RuntimeException ex) {
                failedLines.add(i + 1);
            }
        }

        int autoFulfilled = 0;
        if (autoFulfill && success > 0 && "ACTIVE".equals(pool.getStatus())) {
            autoFulfilled = wakeUpOutOfStockOrders(pool, adminId);
        }

        int remainingWaitingOrders = countWaitingOrders(pool.getSpecId());
        auditService.record(
                adminId,
                "VOUCHER_IMPORT",
                "VOUCHER_POOL",
                String.valueOf(poolId),
                Map.of(
                        "batchNo", effectiveBatch,
                        "successCount", success,
                        "duplicateCount", duplicate,
                        "failedCount", failedLines.size(),
                        "autoFulfilledOrders", autoFulfilled,
                        "autoFulfill", autoFulfill,
                        "remainingWaitingOrders", remainingWaitingOrders),
                ip);

        return new VoucherImportResultVO(effectiveBatch, success, duplicate, failedLines, autoFulfilled, remainingWaitingOrders);
    }

    public PageData<VoucherCodeItemVO> listCodes(Long poolId, String status, int page, int pageSize) {
        if (voucherPoolMapper.selectById(poolId) == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池不存在");
        }
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<VoucherCodeEntity> countQ = new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getPoolId, poolId);
        if (status != null && !status.isBlank()) {
            countQ.eq(VoucherCodeEntity::getStatus, status.trim().toUpperCase());
        }
        Long total = voucherCodeMapper.selectCount(countQ);

        LambdaQueryWrapper<VoucherCodeEntity> listQ = new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getPoolId, poolId);
        if (status != null && !status.isBlank()) {
            listQ.eq(VoucherCodeEntity::getStatus, status.trim().toUpperCase());
        }
        listQ.orderByDesc(VoucherCodeEntity::getId).last("LIMIT " + safeSize + " OFFSET " + offset);

        List<VoucherCodeItemVO> records = voucherCodeMapper.selectList(listQ).stream()
                .map(c -> new VoucherCodeItemVO(
                        String.valueOf(c.getId()),
                        String.valueOf(c.getPoolId()),
                        c.getBatchNo(),
                        maskCode(voucherInventoryService.decryptVoucherCode(c)),
                        c.getStatus(),
                        c.getOrderId() == null ? null : String.valueOf(c.getOrderId()),
                        c.getDeliveredAt(),
                        c.getInvalidatedAt(),
                        c.getCreatedAt()))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    public VoucherRevealVO revealCode(Long codeId, Long adminId, String ip) {
        VoucherCodeEntity code = voucherCodeMapper.selectById(codeId);
        if (code == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "卡密记录不存在");
        }
        String plaintext = voucherInventoryService.decryptVoucherCode(code);
        auditService.record(
                adminId,
                "VOUCHER_REVEAL",
                "VOUCHER_CODE",
                String.valueOf(codeId),
                Map.of("poolId", String.valueOf(code.getPoolId()), "status", code.getStatus()),
                ip);
        return new VoucherRevealVO(
                String.valueOf(code.getId()),
                String.valueOf(code.getPoolId()),
                code.getBatchNo(),
                code.getStatus(),
                plaintext);
    }

    @Transactional
    public void invalidateCode(Long codeId, String reason, Long adminId, String ip) {
        VoucherCodeEntity code = voucherCodeMapper.selectById(codeId);
        if (code == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "卡密记录不存在");
        }
        if (!"AVAILABLE".equals(code.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "仅 AVAILABLE 状态卡密允许作废");
        }
        Instant now = Instant.now();
        code.setStatus("INVALID");
        code.setInvalidatedAt(now);
        voucherCodeMapper.updateById(code);

        String effectiveReason = (reason == null || reason.isBlank()) ? "admin invalidate" : reason.trim();
        InventoryLogEntity invLog = new InventoryLogEntity();
        invLog.setPoolId(code.getPoolId());
        invLog.setVoucherCodeId(code.getId());
        invLog.setAction("INVALIDATE");
        invLog.setBatchNo(code.getBatchNo());
        invLog.setOperatorId(adminId);
        invLog.setReason(effectiveReason);
        invLog.setCreatedAt(now);
        inventoryLogMapper.insert(invLog);

        auditService.record(
                adminId,
                "VOUCHER_INVALIDATE",
                "VOUCHER_CODE",
                String.valueOf(codeId),
                Map.of("poolId", String.valueOf(code.getPoolId()), "reason", effectiveReason),
                ip);
    }

    public PageData<InventoryLogVO> listInventoryLogs(String poolId, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<InventoryLogEntity> countQ = new LambdaQueryWrapper<>();
        LambdaQueryWrapper<InventoryLogEntity> listQ = new LambdaQueryWrapper<>();
        if (poolId != null && !poolId.isBlank()) {
            Long pid = parseId(poolId, "poolId");
            countQ.eq(InventoryLogEntity::getPoolId, pid);
            listQ.eq(InventoryLogEntity::getPoolId, pid);
        }
        Long total = inventoryLogMapper.selectCount(countQ);
        listQ.orderByDesc(InventoryLogEntity::getId).last("LIMIT " + safeSize + " OFFSET " + offset);

        List<InventoryLogVO> records = inventoryLogMapper.selectList(listQ).stream()
                .map(l -> new InventoryLogVO(
                        String.valueOf(l.getId()),
                        String.valueOf(l.getPoolId()),
                        l.getVoucherCodeId() == null ? null : String.valueOf(l.getVoucherCodeId()),
                        l.getAction(),
                        l.getOrderId() == null ? null : String.valueOf(l.getOrderId()),
                        l.getBatchNo(),
                        l.getOperatorId() == null ? null : String.valueOf(l.getOperatorId()),
                        l.getReason(),
                        l.getCreatedAt()))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    /** 供库存补货自动唤醒与管理员手动重试发卡复用。 */
    @Transactional
    public boolean fulfillSingleWaitingOrder(Long orderId, Long poolId, Long operatorId, String reason) {
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(orderId);
        if (order == null
                || !"PAID".equals(order.getOrderStatus())
                || !"PAID".equals(order.getPaymentStatus())
                || !"VOUCHER".equals(order.getFulfillmentType())
                || "DELIVERED".equals(order.getFulfillmentStatus())) {
            return false;
        }
        Long deliveredCount = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getOrderId, order.getId())
                .eq(VoucherCodeEntity::getStatus, "DELIVERED"));
        if (deliveredCount != null && deliveredCount > 0) return false;
        VoucherCodeEntity voucher = voucherCodeMapper.selectNextAvailableForUpdateSkipLocked(poolId);
        if (voucher == null) return false;
        Instant now = Instant.now();
        int updated = voucherCodeMapper.markDelivered(voucher.getId(), order.getId(), now);
        if (updated != 1) {
            return false;
        }

        InventoryLogEntity invLog = new InventoryLogEntity();
        invLog.setPoolId(poolId);
        invLog.setVoucherCodeId(voucher.getId());
        invLog.setAction("DELIVER");
        invLog.setOrderId(order.getId());
        invLog.setBatchNo(voucher.getBatchNo());
        invLog.setOperatorId(operatorId);
        invLog.setReason(reason);
        invLog.setCreatedAt(now);
        inventoryLogMapper.insert(invLog);

        String fromOrderStatus = order.getOrderStatus();
        String fromPayStatus = order.getPaymentStatus();
        String fromFulfillStatus = order.getFulfillmentStatus();

        order.setOrderStatus("COMPLETED");
        order.setFulfillmentStatus("DELIVERED");
        order.setCompletedAt(now);
        order.setNeedsAttention(0);
        order.setAttentionReason(null);
        order.setUpdatedAt(now);
        shopOrderMapper.updateById(order);

        OrderStatusLogEntity statusLog = new OrderStatusLogEntity();
        statusLog.setOrderId(order.getId());
        statusLog.setFromOrderStatus(fromOrderStatus);
        statusLog.setToOrderStatus(order.getOrderStatus());
        statusLog.setFromPaymentStatus(fromPayStatus);
        statusLog.setToPaymentStatus(order.getPaymentStatus());
        statusLog.setFromFulfillmentStatus(fromFulfillStatus);
        statusLog.setToFulfillmentStatus(order.getFulfillmentStatus());
        statusLog.setSource("ADMIN");
        statusLog.setOperatorId(operatorId);
        statusLog.setReason(reason);
        statusLog.setTraceId(TraceIdFilter.currentTraceId());
        statusLog.setCreatedAt(now);
        orderStatusLogMapper.insert(statusLog);

        OutboxTaskEntity task = new OutboxTaskEntity();
        task.setIdempotencyKey("EMAIL:DELIVERED:" + order.getId());
        task.setTaskType("SEND_EMAIL");
        task.setBusinessId(order.getOrderNo());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        payload.put("templateCode", "ORDER_DELIVERED");
        try {
            task.setPayloadJson(OBJECT_MAPPER.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Serialize outbox payload failed", ex);
        }
        task.setStatus("PENDING");
        task.setAttempts(0);
        task.setMaxAttempts(5);
        task.setNextRetryAt(now);
        task.setLastError("");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        try {
            outboxTaskMapper.insert(task);
            outboxDispatcher.triggerAfterCommit(task.getId());
        } catch (DataIntegrityViolationException ignored) {
            // idempotency key already queued
        }
        return true;
    }

    public int wakeUpOutOfStockOrders(VoucherPoolEntity pool, Long adminId) {
        List<ShopOrderEntity> waitingOrders = shopOrderMapper.selectList(
                new LambdaQueryWrapper<ShopOrderEntity>()
                        .eq(ShopOrderEntity::getSpecId, pool.getSpecId())
                        .eq(ShopOrderEntity::getPaymentStatus, "PAID")
                        .eq(ShopOrderEntity::getOrderStatus, "PAID")
                        .eq(ShopOrderEntity::getFulfillmentType, "VOUCHER")
                        .eq(ShopOrderEntity::getFulfillmentStatus, "OUT_OF_STOCK")
                        .orderByAsc(ShopOrderEntity::getPaidAt)
                        .orderByAsc(ShopOrderEntity::getId));
        int fulfilled = 0;
        for (ShopOrderEntity o : waitingOrders) {
            FulfillmentAttempt result = singleOrderTx.execute(status -> attemptFulfillSingle(o.getId(), pool.getId(), adminId));
            if (result == FulfillmentAttempt.DELIVERED) fulfilled++;
            else if (result == FulfillmentAttempt.NO_STOCK) break;
        }
        return fulfilled;
    }

    private enum FulfillmentAttempt { DELIVERED, ALREADY_HANDLED, NO_STOCK }

    private FulfillmentAttempt attemptFulfillSingle(Long orderId, Long poolId, Long operatorId) {
        ShopOrderEntity order = shopOrderMapper.selectByIdForUpdate(orderId);
        if (order == null || !"PAID".equals(order.getOrderStatus())
                || !"PAID".equals(order.getPaymentStatus())
                || !"VOUCHER".equals(order.getFulfillmentType())
                || "DELIVERED".equals(order.getFulfillmentStatus())) {
            return FulfillmentAttempt.ALREADY_HANDLED;
        }
        Long deliveredCount = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getOrderId, order.getId())
                .eq(VoucherCodeEntity::getStatus, "DELIVERED"));
        if (deliveredCount != null && deliveredCount > 0) return FulfillmentAttempt.ALREADY_HANDLED;
        return fulfillSingleWaitingOrder(orderId, poolId, operatorId, "auto restock wakeup")
                ? FulfillmentAttempt.DELIVERED : FulfillmentAttempt.NO_STOCK;
    }

    private int countWaitingOrders(Long specId) {
        Long count = shopOrderMapper.selectCount(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getSpecId, specId)
                .eq(ShopOrderEntity::getPaymentStatus, "PAID")
                .eq(ShopOrderEntity::getOrderStatus, "PAID")
                .eq(ShopOrderEntity::getFulfillmentType, "VOUCHER")
                .eq(ShopOrderEntity::getFulfillmentStatus, "OUT_OF_STOCK"));
        return count == null ? 0 : count.intValue();
    }

    private VoucherPoolVO toPoolVO(VoucherPoolEntity pool) {
        return toPoolVO(pool, productSpecMapper.selectById(pool.getSpecId()));
    }

    private VoucherPoolVO toPoolVO(VoucherPoolEntity pool, ProductSpecEntity spec) {
        long available = voucherCodeMapper.countAvailableByPoolId(pool.getId());
        Long delivered = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getPoolId, pool.getId())
                .eq(VoucherCodeEntity::getStatus, "DELIVERED"));
        Long invalid = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                .eq(VoucherCodeEntity::getPoolId, pool.getId())
                .eq(VoucherCodeEntity::getStatus, "INVALID"));
        int threshold = pool.getLowStockThreshold() == null ? 5 : pool.getLowStockThreshold();
        return new VoucherPoolVO(
                String.valueOf(pool.getId()),
                String.valueOf(pool.getSpecId()),
                spec == null ? "" : spec.getName(),
                pool.getName(),
                threshold,
                pool.getStatus(),
                (int) available,
                delivered == null ? 0 : delivered.intValue(),
                invalid == null ? 0 : invalid.intValue(),
                available <= threshold,
                pool.getCreatedAt(),
                pool.getUpdatedAt());
    }

    public static String maskCode(String code) {
        if (code == null || code.length() <= 4) {
            return "****";
        }
        if (code.length() <= 8) {
            return code.substring(0, 2) + "****" + code.substring(code.length() - 2);
        }
        return code.substring(0, 4) + "****" + code.substring(code.length() - 4);
    }

    private static Long parseId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, field + " 不能为空");
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, field + " 格式不正确");
        }
    }

    private static String normalizePoolStatus(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String upper = raw.trim().toUpperCase();
        if (!VALID_POOL_STATUS.contains(upper)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "库存池状态仅支持 ACTIVE 或 PAUSED");
        }
        return upper;
    }
}

