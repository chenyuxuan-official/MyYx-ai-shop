package cn.mayouye.shop.core.upstream;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuditService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamSkuCacheEntity;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamSkuCacheMapper;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 上游 API 渠道管理、连通性测试、余额查询与 SKU 同步服务（通用 Dujiao-Next 协议）。
 */
@Service
public class UpstreamChannelService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> VALID_REDEEM_MODES = Set.of("IN_SITE_PROXY", "EXTERNAL_WHITELABEL");
    private static final Set<String> VALID_DELIVERY_MODES = Set.of("code_only", "whitelabel_link");

    public record UpstreamCredentials(String apiKey, String apiSecret) {}

    public record UpstreamChannelVO(
            String id,
            String name,
            String protocolType,
            String baseUrl,
            String apiKeyMasked,
            boolean apiSecretConfigured,
            String redeemMode,
            String externalRedeemUrl,
            String deliveryMode,
            String lowBalanceThreshold,
            String lastBalance,
            String balanceCurrency,
            boolean isLowBalance,
            String lastPingStatus,
            Integer lastPingLatencyMs,
            String lastPingError,
            Instant lastPingAt,
            Instant lastSyncedAt,
            int syncedSkuCount,
            boolean active,
            Instant createdAt,
            Instant updatedAt) {}

    public record UpstreamChannelDashboardVO(
            String totalBalance,
            int activeChannelCount,
            int syncedSkuCount,
            int todayFulfilledCount,
            double todaySuccessRate,
            List<UpstreamChannelVO> channels) {}

    public record UpstreamChannelCommand(
            String name,
            String protocolType,
            String baseUrl,
            String apiKey,
            String apiSecret,
            String redeemMode,
            String externalRedeemUrl,
            String deliveryMode,
            BigDecimal lowBalanceThreshold,
            Boolean active) {}

    public record UpstreamPingResultVO(
            String channelId,
            boolean ok,
            Integer latencyMs,
            String balance,
            String currency,
            boolean isLowBalance,
            String message,
            Instant checkedAt) {}

    public record UpstreamSyncResultVO(
            String channelId,
            int syncedCount,
            int availableCount,
            int disabledCount,
            Instant syncedAt) {}

    public record UpstreamSkuVO(
            String id,
            String channelId,
            String upstreamProductId,
            String upstreamSkuId,
            String categoryName,
            String productName,
            String skuName,
            String upstreamPrice,
            String currency,
            String stockStatus,
            Integer stockQty,
            boolean available,
            Instant syncedAt) {}

    private final UpstreamChannelMapper channelMapper;
    private final UpstreamSkuCacheMapper skuCacheMapper;
    private final UpstreamFulfillmentRecordMapper fulfillmentRecordMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final DujiaoNextProtocolClient protocolClient;
    private final OwnerAlertService ownerAlertService;
    private final AdminAuditService auditService;

    public UpstreamChannelService(
            UpstreamChannelMapper channelMapper,
            UpstreamSkuCacheMapper skuCacheMapper,
            UpstreamFulfillmentRecordMapper fulfillmentRecordMapper,
            SpecFulfillmentMethodMapper specFulfillmentMethodMapper,
            AesGcmCryptoService aesGcmCryptoService,
            DujiaoNextProtocolClient protocolClient,
            OwnerAlertService ownerAlertService,
            AdminAuditService auditService) {
        this.channelMapper = channelMapper;
        this.skuCacheMapper = skuCacheMapper;
        this.fulfillmentRecordMapper = fulfillmentRecordMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.protocolClient = protocolClient;
        this.ownerAlertService = ownerAlertService;
        this.auditService = auditService;
    }

    public UpstreamChannelDashboardVO getDashboard() {
        List<UpstreamChannelEntity> channels = channelMapper.selectList(
                new LambdaQueryWrapper<UpstreamChannelEntity>().orderByAsc(UpstreamChannelEntity::getId));
        List<UpstreamSkuCacheEntity> allSkus = skuCacheMapper.selectList(null);
        Map<Long, Integer> availSkuCountByChannel = new HashMap<>();
        int totalAvailSkus = 0;
        for (UpstreamSkuCacheEntity sku : allSkus) {
            if (Integer.valueOf(1).equals(sku.getIsAvailable())) {
                availSkuCountByChannel.merge(sku.getChannelId(), 1, Integer::sum);
                totalAvailSkus++;
            }
        }

        BigDecimal totalBalance = BigDecimal.ZERO;
        int activeCount = 0;
        List<UpstreamChannelVO> vos = new ArrayList<>(channels.size());
        for (UpstreamChannelEntity ch : channels) {
            if (Integer.valueOf(1).equals(ch.getIsActive())) {
                activeCount++;
                if (ch.getLastBalance() != null) {
                    totalBalance = totalBalance.add(ch.getLastBalance());
                }
            }
            vos.add(toChannelVO(ch, availSkuCountByChannel.getOrDefault(ch.getId(), 0)));
        }

        Instant todayStart = LocalDate.now(SHANGHAI_ZONE).atStartOfDay(SHANGHAI_ZONE).toInstant();
        List<UpstreamFulfillmentRecordEntity> todayRecords = fulfillmentRecordMapper.selectList(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .ge(UpstreamFulfillmentRecordEntity::getCreatedAt, todayStart));
        int todaySuccess = 0;
        int todayFinished = 0;
        for (UpstreamFulfillmentRecordEntity rec : todayRecords) {
            if ("SUCCEEDED".equals(rec.getStatus())) {
                todaySuccess++;
                todayFinished++;
            } else if ("FAILED".equals(rec.getStatus())) {
                todayFinished++;
            }
        }
        double successRate = todayFinished == 0
                ? 100.0
                : BigDecimal.valueOf(todaySuccess * 100.0 / todayFinished)
                        .setScale(1, RoundingMode.HALF_UP)
                        .doubleValue();

        return new UpstreamChannelDashboardVO(
                formatMoney(totalBalance),
                activeCount,
                totalAvailSkus,
                todaySuccess,
                successRate,
                vos);
    }

    @Transactional
    public UpstreamChannelVO createChannel(UpstreamChannelCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "渠道名称不能为空");
        }
        if (cmd.baseUrl() == null || cmd.baseUrl().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "接口地址不能为空");
        }
        if (cmd.apiKey() == null || cmd.apiKey().isBlank() || cmd.apiSecret() == null || cmd.apiSecret().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "API Key 与 API Secret 不能为空");
        }
        String normalizedBaseUrl = normalizeAndValidateBaseUrl(cmd.baseUrl());
        String redeemMode = normalizeRedeemMode(cmd.redeemMode(), "IN_SITE_PROXY");
        String deliveryMode = normalizeDeliveryMode(cmd.deliveryMode(), "code_only");
        String externalRedeemUrl = normalizeOptionalHttpUrl(cmd.externalRedeemUrl(), "默认白标兑换网址");
        if ("EXTERNAL_WHITELABEL".equals(redeemMode) && externalRedeemUrl.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "外部白标模式必须填写默认白标兑换网址");
        }

        Instant now = Instant.now();
        UpstreamChannelEntity entity = new UpstreamChannelEntity();
        entity.setName(cmd.name().trim());
        entity.setProtocolType(
                (cmd.protocolType() == null || cmd.protocolType().isBlank())
                        ? "DUJIAO_NEXT"
                        : cmd.protocolType().trim().toUpperCase());
        entity.setBaseUrl(normalizedBaseUrl);
        entity.setApiKeyCiphertext(encryptString(cmd.apiKey().trim()));
        entity.setApiSecretCiphertext(encryptString(cmd.apiSecret().trim()));
        entity.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        entity.setApiKeyMasked(maskSecret(cmd.apiKey().trim()));
        entity.setRedeemMode(redeemMode);
        entity.setExternalRedeemUrl(externalRedeemUrl);
        entity.setDeliveryMode(deliveryMode);
        entity.setLowBalanceThreshold(normalizeThreshold(cmd.lowBalanceThreshold(), new BigDecimal("100.00")));
        entity.setBalanceCurrency("CNY");
        entity.setLastPingStatus("UNKNOWN");
        entity.setLastPingError("");
        entity.setIsActive(Boolean.FALSE.equals(cmd.active()) ? 0 : 1);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        channelMapper.insert(entity);

        auditService.record(
                adminId,
                "UPSTREAM_CHANNEL_CREATE",
                "UPSTREAM_CHANNEL",
                String.valueOf(entity.getId()),
                Map.of("name", entity.getName(), "redeemMode", entity.getRedeemMode()),
                ip);
        return toChannelVO(entity, 0);
    }

    @Transactional
    public UpstreamChannelVO updateChannel(Long id, UpstreamChannelCommand cmd, Long adminId, String ip) {
        UpstreamChannelEntity entity = requireChannel(id);
        if (cmd == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "请求体不能为空");
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            entity.setName(cmd.name().trim());
        }
        if (cmd.protocolType() != null && !cmd.protocolType().isBlank()) {
            entity.setProtocolType(cmd.protocolType().trim().toUpperCase());
        }
        if (cmd.baseUrl() != null && !cmd.baseUrl().isBlank()) {
            entity.setBaseUrl(normalizeAndValidateBaseUrl(cmd.baseUrl()));
        }
        if (cmd.apiKey() != null && !cmd.apiKey().isBlank()) {
            entity.setApiKeyCiphertext(encryptString(cmd.apiKey().trim()));
            entity.setApiKeyMasked(maskSecret(cmd.apiKey().trim()));
            entity.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        }
        if (cmd.apiSecret() != null && !cmd.apiSecret().isBlank()) {
            entity.setApiSecretCiphertext(encryptString(cmd.apiSecret().trim()));
            entity.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        }
        if (cmd.redeemMode() != null && !cmd.redeemMode().isBlank()) {
            entity.setRedeemMode(normalizeRedeemMode(cmd.redeemMode(), entity.getRedeemMode()));
        }
        if (cmd.externalRedeemUrl() != null) {
            entity.setExternalRedeemUrl(normalizeOptionalHttpUrl(cmd.externalRedeemUrl(), "默认白标兑换网址"));
        }
        if ("EXTERNAL_WHITELABEL".equals(entity.getRedeemMode())
                && (entity.getExternalRedeemUrl() == null || entity.getExternalRedeemUrl().isBlank())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "外部白标模式必须填写默认白标兑换网址");
        }
        if (cmd.deliveryMode() != null && !cmd.deliveryMode().isBlank()) {
            entity.setDeliveryMode(normalizeDeliveryMode(cmd.deliveryMode(), entity.getDeliveryMode()));
        }
        if (cmd.lowBalanceThreshold() != null) {
            entity.setLowBalanceThreshold(normalizeThreshold(cmd.lowBalanceThreshold(), entity.getLowBalanceThreshold()));
        }
        if (cmd.active() != null) {
            entity.setIsActive(cmd.active() ? 1 : 0);
        }
        entity.setUpdatedAt(Instant.now());
        channelMapper.updateById(entity);

        auditService.record(
                adminId,
                "UPSTREAM_CHANNEL_UPDATE",
                "UPSTREAM_CHANNEL",
                String.valueOf(entity.getId()),
                Map.of("name", entity.getName(), "active", Integer.valueOf(1).equals(entity.getIsActive())),
                ip);
        return toChannelVO(entity, countAvailableSkus(entity.getId()));
    }

    @Transactional
    public void deleteChannel(Long id, Long adminId, String ip) {
        UpstreamChannelEntity entity = requireChannel(id);
        Long boundSpecs = specFulfillmentMethodMapper.selectCount(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getUpstreamChannelId, id));
        if (boundSpecs != null && boundSpecs > 0) {
            throw new BusinessException(
                    ErrorCode.INVALID_ORDER_STATE,
                    "仍有 " + boundSpecs + " 个商品规格绑定该上游渠道，请先在商品管理中解除绑定后再删除");
        }
        skuCacheMapper.delete(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, id));
        channelMapper.deleteById(id);
        auditService.record(
                adminId,
                "UPSTREAM_CHANNEL_DELETE",
                "UPSTREAM_CHANNEL",
                String.valueOf(id),
                Map.of("name", entity.getName()),
                ip);
    }

    public UpstreamPingResultVO pingChannel(Long id, Long adminId, String ip) {
        UpstreamChannelEntity channel = requireChannel(id);
        UpstreamCredentials creds = decryptCredentials(channel);
        long startNs = System.nanoTime();
        Instant now = Instant.now();
        boolean ok = false;
        BigDecimal balance = channel.getLastBalance();
        String currency = safeCurrency(channel.getBalanceCurrency());
        String message;
        int latencyMs;
        try {
            HttpResponse<String> resp = protocolClient.request(
                    channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), "POST", "/api/v1/upstream/ping", "{}");
            latencyMs = (int) Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonNode root = parseJsonOrEmpty(resp.body());
                JsonNode data = unwrapData(root);
                BigDecimal parsedBalance = extractDecimal(data, "balance", "available_balance", "wallet_balance", "credit");
                if (parsedBalance != null) {
                    balance = parsedBalance.setScale(2, RoundingMode.HALF_UP);
                }
                String parsedCurrency = extractText(data, "currency", "balance_currency");
                if (!parsedCurrency.isBlank()) {
                    currency = parsedCurrency.toUpperCase();
                }
                ok = isUpstreamSuccess(root, resp.statusCode());
                message = ok
                        ? "连接正常，上游余额与协议签名校验通过"
                        : firstNonBlank(extractText(root, "message", "msg", "error"), "上游返回异常状态");
            } else {
                message = "上游 HTTP " + resp.statusCode();
            }
        } catch (Exception ex) {
            latencyMs = (int) Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            message = sanitizeError(ex.getMessage());
        }

        channel.setLastPingStatus(ok ? "OK" : "FAIL");
        channel.setLastPingLatencyMs(latencyMs);
        channel.setLastPingError(ok ? "" : truncate(message, 250));
        channel.setLastPingAt(now);
        if (balance != null) {
            channel.setLastBalance(balance);
        }
        channel.setBalanceCurrency(currency);
        channel.setUpdatedAt(now);
        channelMapper.updateById(channel);

        boolean isLow = balance != null
                && channel.getLowBalanceThreshold() != null
                && balance.compareTo(channel.getLowBalanceThreshold()) <= 0;
        if (ok && isLow) {
            ownerAlertService.sendLowBalanceAlertIfDue(channel, balance);
        }

        if (adminId != null) {
            auditService.record(
                    adminId,
                    "UPSTREAM_CHANNEL_PING",
                    "UPSTREAM_CHANNEL",
                    String.valueOf(id),
                    Map.of("ok", ok, "latencyMs", latencyMs),
                    ip);
        }
        return new UpstreamPingResultVO(
                String.valueOf(channel.getId()),
                ok,
                latencyMs,
                balance == null ? null : formatMoney(balance),
                currency,
                isLow,
                message,
                now);
    }

    public UpstreamSyncResultVO syncChannelSkus(Long id, Long adminId, String ip) {
        UpstreamChannelEntity channel = requireChannel(id);
        UpstreamCredentials creds = decryptCredentials(channel);

        Map<String, String> categoryMap = fetchCategoryNames(channel, creds);
        List<ParsedSku> fetched = new ArrayList<>();
        int page = 1;
        int maxPages = 20;
        while (page <= maxPages) {
            HttpResponse<String> resp = protocolClient.request(
                    channel.getBaseUrl(),
                    creds.apiKey(),
                    creds.apiSecret(),
                    "GET",
                    "/api/v1/upstream/products?page=" + page + "&page_size=50",
                    "");
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new BusinessException(
                        ErrorCode.FULFILLMENT_FAILED, "同步上游商品失败（HTTP " + resp.statusCode() + "）");
            }
            JsonNode root = parseJsonOrEmpty(resp.body());
            JsonNode data = unwrapData(root);
            JsonNode items = findProductsArray(data);
            if (items == null || !items.isArray() || items.isEmpty()) {
                break;
            }
            for (JsonNode prod : items) {
                extractSkusFromProduct(prod, categoryMap, fetched);
            }
            int total = data.path("total").asInt(0);
            int pageSize = data.path("page_size").asInt(50);
            if (items.size() < pageSize || (total > 0 && page * pageSize >= total)) {
                break;
            }
            page++;
        }

        Instant now = Instant.now();
        Map<String, UpstreamSkuCacheEntity> existingBySkuId = new HashMap<>();
        for (UpstreamSkuCacheEntity row : skuCacheMapper.selectList(
                new LambdaQueryWrapper<UpstreamSkuCacheEntity>().eq(UpstreamSkuCacheEntity::getChannelId, id))) {
            existingBySkuId.put(row.getUpstreamSkuId(), row);
        }

        Set<String> seenSkuIds = new HashSet<>();
        int availableCount = 0;
        for (ParsedSku parsed : fetched) {
            if (!seenSkuIds.add(parsed.skuId())) {
                continue;
            }
            UpstreamSkuCacheEntity row = existingBySkuId.get(parsed.skuId());
            boolean isNew = (row == null);
            if (isNew) {
                row = new UpstreamSkuCacheEntity();
                row.setChannelId(id);
                row.setUpstreamSkuId(parsed.skuId());
            }
            row.setUpstreamProductId(parsed.productId());
            row.setCategoryName(truncate(parsed.categoryName(), 120));
            row.setProductName(truncate(parsed.productName(), 250));
            row.setSkuName(truncate(parsed.skuName(), 250));
            row.setUpstreamPrice(parsed.price().setScale(2, RoundingMode.HALF_UP));
            row.setCurrency(parsed.currency());
            row.setStockStatus(parsed.stockStatus());
            row.setStockQty(parsed.stockQty());
            row.setIsAvailable(parsed.available() ? 1 : 0);
            row.setRawMetaJson(parsed.rawMetaJson());
            row.setSyncedAt(now);
            if (isNew) {
                skuCacheMapper.insert(row);
            } else {
                skuCacheMapper.updateById(row);
            }
            if (parsed.available()) {
                availableCount++;
            }
        }

        int disabledCount = 0;
        for (UpstreamSkuCacheEntity old : existingBySkuId.values()) {
            if (!seenSkuIds.contains(old.getUpstreamSkuId())) {
                old.setIsAvailable(0);
                old.setStockStatus("OUT_OF_STOCK");
                old.setSyncedAt(now);
                skuCacheMapper.updateById(old);
                disabledCount++;
            }
        }

        channel.setLastSyncedAt(now);
        channel.setUpdatedAt(now);
        channelMapper.updateById(channel);

        auditService.record(
                adminId,
                "UPSTREAM_CHANNEL_SYNC_SKUS",
                "UPSTREAM_CHANNEL",
                String.valueOf(id),
                Map.of("syncedCount", seenSkuIds.size(), "availableCount", availableCount, "disabledCount", disabledCount),
                ip);

        return new UpstreamSyncResultVO(
                String.valueOf(id),
                seenSkuIds.size(),
                availableCount,
                disabledCount,
                now);
    }

    public List<UpstreamSkuVO> listChannelSkus(Long channelId, String keyword, Boolean availableOnly) {
        requireChannel(channelId);
        LambdaQueryWrapper<UpstreamSkuCacheEntity> q = new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, channelId)
                .orderByDesc(UpstreamSkuCacheEntity::getIsAvailable)
                .orderByAsc(UpstreamSkuCacheEntity::getProductName)
                .orderByAsc(UpstreamSkuCacheEntity::getId);
        if (Boolean.TRUE.equals(availableOnly)) {
            q.eq(UpstreamSkuCacheEntity::getIsAvailable, 1);
        }
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        return skuCacheMapper.selectList(q).stream()
                .filter(s -> kw.isEmpty()
                        || (s.getProductName() != null && s.getProductName().toLowerCase().contains(kw))
                        || (s.getSkuName() != null && s.getSkuName().toLowerCase().contains(kw))
                        || (s.getUpstreamSkuId() != null && s.getUpstreamSkuId().toLowerCase().contains(kw))
                        || (s.getCategoryName() != null && s.getCategoryName().toLowerCase().contains(kw)))
                .map(s -> new UpstreamSkuVO(
                        String.valueOf(s.getId()),
                        String.valueOf(s.getChannelId()),
                        s.getUpstreamProductId(),
                        s.getUpstreamSkuId(),
                        s.getCategoryName() == null ? "" : s.getCategoryName(),
                        s.getProductName() == null ? "" : s.getProductName(),
                        s.getSkuName() == null ? "" : s.getSkuName(),
                        formatMoney(s.getUpstreamPrice()),
                        safeCurrency(s.getCurrency()),
                        s.getStockStatus() == null ? "IN_STOCK" : s.getStockStatus(),
                        s.getStockQty(),
                        Integer.valueOf(1).equals(s.getIsAvailable()),
                        s.getSyncedAt()))
                .toList();
    }

    public UpstreamChannelEntity requireChannel(Long id) {
        if (id == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "上游渠道 ID 不能为空");
        }
        UpstreamChannelEntity entity = channelMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "上游渠道不存在");
        }
        return entity;
    }

    public UpstreamCredentials decryptCredentials(UpstreamChannelEntity channel) {
        String apiKey = decryptString(channel.getApiKeyCiphertext());
        String apiSecret = decryptString(channel.getApiSecretCiphertext());
        return new UpstreamCredentials(apiKey, apiSecret);
    }

    public String decryptFulfillmentCode(UpstreamFulfillmentRecordEntity record) {
        if (record == null || record.getCodeCiphertext() == null || record.getCodeCiphertext().length == 0) {
            throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "未找到已分配卡密");
        }
        return aesGcmCryptoService.decrypt(record.getCodeCiphertext());
    }

    public static String maskCode(String code) {
        if (code == null || code.isBlank()) {
            return "";
        }
        String trimmed = code.trim();
        if (trimmed.length() <= 6) {
            return "***";
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    private Map<String, String> fetchCategoryNames(UpstreamChannelEntity channel, UpstreamCredentials creds) {
        Map<String, String> map = new HashMap<>();
        try {
            HttpResponse<String> resp = protocolClient.request(
                    channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), "GET", "/api/v1/upstream/categories", "");
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonNode data = unwrapData(parseJsonOrEmpty(resp.body()));
                JsonNode arr = data.isArray() ? data : (data.path("items").isArray() ? data.path("items")
                        : (data.path("categories").isArray() ? data.path("categories") : data.path("list")));
                if (arr != null && arr.isArray()) {
                    for (JsonNode c : arr) {
                        String cid = firstNonBlank(c.path("id").asText(""), c.path("category_id").asText(""));
                        String cname = extractLocalizedText(c, "name", "title");
                        if (!cid.isBlank() && !cname.isBlank()) {
                            map.put(cid, cname);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // categories 是展示辅助信息，失败不阻塞商品同步
        }
        return map;
    }

    private record ParsedSku(
            String productId,
            String skuId,
            String categoryName,
            String productName,
            String skuName,
            BigDecimal price,
            String currency,
            String stockStatus,
            Integer stockQty,
            boolean available,
            String rawMetaJson) {}

    private void extractSkusFromProduct(JsonNode prod, Map<String, String> categoryMap, List<ParsedSku> out) {
        String prodId = firstNonBlank(prod.path("id").asText(""), prod.path("product_id").asText(""));
        String prodName = firstNonBlank(extractLocalizedText(prod, "name", "title"), "SKU-" + prodId);
        String catId = prod.path("category_id").asText("");
        String catName = firstNonBlank(
                extractLocalizedText(prod, "category_name"),
                extractLocalizedText(prod.path("category"), "name"),
                categoryMap.getOrDefault(catId, ""));
        String currency = firstNonBlank(prod.path("currency").asText(""), "CNY").toUpperCase();
        boolean prodActive = !prod.has("is_active") || prod.path("is_active").asBoolean(true);
        if (prod.has("status") && "offline".equalsIgnoreCase(prod.path("status").asText(""))) {
            prodActive = false;
        }

        JsonNode skus = prod.path("skus");
        if (skus != null && skus.isArray() && !skus.isEmpty()) {
            for (JsonNode sku : skus) {
                String skuId = firstNonBlank(sku.path("id").asText(""), sku.path("sku_id").asText(""));
                if (skuId.isBlank()) {
                    continue;
                }
                String skuName = firstNonBlank(extractLocalizedText(sku, "name", "title"), prodName);
                BigDecimal price = firstNonNullDecimal(
                        extractDecimal(sku, "price", "price_amount", "cost_price", "reseller_price", "unit_price"),
                        extractDecimal(prod, "price", "price_amount", "cost_price", "reseller_price"));
                Integer stockQty = extractInt(sku, "stock", "stock_qty", "stock_quantity", "available_stock", "inventory");
                Integer normalizedStockQty = stockQty != null && stockQty < 0 ? null : stockQty;
                String stockStatusRaw = extractText(sku, "stock_status").toLowerCase();
                boolean skuActive = prodActive
                        && (!sku.has("is_active") || sku.path("is_active").asBoolean(true))
                        && (!sku.has("in_stock") || sku.path("in_stock").asBoolean(true));
                boolean explicitOut = "out_of_stock".equals(stockStatusRaw) || "sold_out".equals(stockStatusRaw);
                boolean lowStock = "low_stock".equals(stockStatusRaw);
                boolean hasStock = !explicitOut && (normalizedStockQty == null || normalizedStockQty > 0) && skuActive;
                String stockStatus = !hasStock ? "OUT_OF_STOCK" : (lowStock || (normalizedStockQty != null && normalizedStockQty <= 5) ? "LOW_STOCK" : "IN_STOCK");
                out.add(new ParsedSku(
                        prodId,
                        skuId,
                        catName,
                        prodName,
                        skuName,
                        price == null ? BigDecimal.ZERO : price,
                        firstNonBlank(sku.path("currency").asText(""), currency).toUpperCase(),
                        stockStatus,
                        normalizedStockQty,
                        hasStock,
                        buildSafeMetaJson(prodId, skuId, catName)));
            }
        } else if (!prodId.isBlank()) {
            BigDecimal price = extractDecimal(prod, "price", "price_amount", "cost_price", "reseller_price", "unit_price");
            Integer stockQty = extractInt(prod, "stock", "stock_qty", "stock_quantity", "available_stock", "inventory");
            Integer normalizedStockQty = stockQty != null && stockQty < 0 ? null : stockQty;
            String stockStatusRaw = extractText(prod, "stock_status").toLowerCase();
            boolean explicitOut = "out_of_stock".equals(stockStatusRaw) || "sold_out".equals(stockStatusRaw);
            boolean lowStock = "low_stock".equals(stockStatusRaw);
            boolean hasStock = !explicitOut && (normalizedStockQty == null || normalizedStockQty > 0) && prodActive;
            String stockStatus = !hasStock ? "OUT_OF_STOCK" : (lowStock || (normalizedStockQty != null && normalizedStockQty <= 5) ? "LOW_STOCK" : "IN_STOCK");
            out.add(new ParsedSku(
                    prodId,
                    prodId,
                    catName,
                    prodName,
                    prodName,
                    price == null ? BigDecimal.ZERO : price,
                    currency,
                    stockStatus,
                    normalizedStockQty,
                    hasStock,
                    buildSafeMetaJson(prodId, prodId, catName)));
        }
    }

    private String buildSafeMetaJson(String productId, String skuId, String categoryName) {
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("productId", productId);
            m.put("skuId", skuId);
            m.put("categoryName", categoryName);
            return JSON.writeValueAsString(m);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private UpstreamChannelVO toChannelVO(UpstreamChannelEntity ch, int syncedSkus) {
        boolean isLow = ch.getLastBalance() != null
                && ch.getLowBalanceThreshold() != null
                && ch.getLastBalance().compareTo(ch.getLowBalanceThreshold()) <= 0;
        return new UpstreamChannelVO(
                String.valueOf(ch.getId()),
                ch.getName(),
                ch.getProtocolType() == null ? "DUJIAO_NEXT" : ch.getProtocolType(),
                ch.getBaseUrl(),
                ch.getApiKeyMasked() == null ? "" : ch.getApiKeyMasked(),
                ch.getApiSecretCiphertext() != null && !ch.getApiSecretCiphertext().isBlank(),
                ch.getRedeemMode() == null ? "IN_SITE_PROXY" : ch.getRedeemMode(),
                ch.getExternalRedeemUrl() == null ? "" : ch.getExternalRedeemUrl(),
                ch.getDeliveryMode() == null ? "code_only" : ch.getDeliveryMode(),
                formatMoney(ch.getLowBalanceThreshold()),
                ch.getLastBalance() == null ? null : formatMoney(ch.getLastBalance()),
                safeCurrency(ch.getBalanceCurrency()),
                isLow,
                ch.getLastPingStatus() == null ? "UNKNOWN" : ch.getLastPingStatus(),
                ch.getLastPingLatencyMs(),
                ch.getLastPingError() == null ? "" : ch.getLastPingError(),
                ch.getLastPingAt(),
                ch.getLastSyncedAt(),
                syncedSkus,
                Integer.valueOf(1).equals(ch.getIsActive()),
                ch.getCreatedAt(),
                ch.getUpdatedAt());
    }

    private int countAvailableSkus(Long channelId) {
        Long cnt = skuCacheMapper.selectCount(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, channelId)
                .eq(UpstreamSkuCacheEntity::getIsAvailable, 1));
        return cnt == null ? 0 : cnt.intValue();
    }

    private String normalizeAndValidateBaseUrl(String raw) {
        String trimmed = raw.trim().replaceAll("/+$", "");
        try {
            DujiaoNextProtocolClient.validateBaseUrl(trimmed, protocolClient.isAllowPrivateNetwork());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "接口地址不合法：" + ex.getMessage());
        }
        return trimmed;
    }

    private String normalizeOptionalHttpUrl(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, label + "必须以 http:// 或 https:// 开头");
        }
        return trimmed;
    }

    private static String normalizeRedeemMode(String raw, String fallback) {
        String val = (raw == null || raw.isBlank()) ? fallback : raw.trim().toUpperCase();
        if (!VALID_REDEEM_MODES.contains(val)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "核销模式仅支持 IN_SITE_PROXY 或 EXTERNAL_WHITELABEL");
        }
        return val;
    }

    private static String normalizeDeliveryMode(String raw, String fallback) {
        String val = (raw == null || raw.isBlank()) ? fallback : raw.trim().toLowerCase();
        if (!VALID_DELIVERY_MODES.contains(val)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "发卡模式仅支持 code_only 或 whitelabel_link");
        }
        return val;
    }

    private static BigDecimal normalizeThreshold(BigDecimal raw, BigDecimal fallback) {
        BigDecimal v = raw == null ? (fallback == null ? new BigDecimal("100.00") : fallback) : raw;
        if (v.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "低余额告警线不能小于 0");
        }
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private String encryptString(String plaintext) {
        return Base64.getEncoder().encodeToString(aesGcmCryptoService.encrypt(plaintext));
    }

    private String decryptString(String ciphertextBase64) {
        if (ciphertextBase64 == null || ciphertextBase64.isBlank()) {
            return "";
        }
        return aesGcmCryptoService.decrypt(Base64.getDecoder().decode(ciphertextBase64));
    }

    public static String maskSecret(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String t = raw.trim();
        if (t.length() <= 6) {
            return "***";
        }
        return t.substring(0, 3) + "****" + t.substring(t.length() - 4);
    }

    public static JsonNode parseJsonOrEmpty(String body) {
        if (body == null || body.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(body);
        } catch (Exception ex) {
            return JSON.createObjectNode();
        }
    }

    public static JsonNode unwrapData(JsonNode root) {
        if (root == null || root.isMissingNode()) {
            return JSON.createObjectNode();
        }
        if (root.has("data") && !root.path("data").isNull() && !root.path("data").isMissingNode()) {
            return root.path("data");
        }
        return root;
    }

    public static boolean isUpstreamSuccess(JsonNode root, int httpStatus) {
        if (httpStatus < 200 || httpStatus >= 300) {
            return false;
        }
        if (root.has("ok") && root.path("ok").isBoolean()) {
            return root.path("ok").asBoolean();
        }
        if (root.has("success") && root.path("success").isBoolean()) {
            return root.path("success").asBoolean();
        }
        if (root.has("status_code") && root.path("status_code").isInt()) {
            int sc = root.path("status_code").asInt();
            return sc == 0 || sc == 200;
        }
        if (root.has("code") && root.path("code").isInt()) {
            int c = root.path("code").asInt();
            return c == 0 || c == 200 || c == 1;
        }
        return true;
    }

    public static JsonNode findProductsArray(JsonNode data) {
        if (data == null || data.isMissingNode()) {
            return null;
        }
        if (data.isArray()) {
            return data;
        }
        for (String key : List.of("items", "products", "list", "records")) {
            if (data.path(key).isArray()) {
                return data.path(key);
            }
        }
        return null;
    }

    public static BigDecimal extractDecimal(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (!v.isMissingNode() && !v.isNull()) {
                if (v.isNumber()) {
                    return v.decimalValue();
                }
                String txt = v.asText("").trim();
                if (!txt.isEmpty()) {
                    try {
                        return new BigDecimal(txt);
                    } catch (NumberFormatException ignored) {
                        // continue
                    }
                }
            }
        }
        return null;
    }

    private static BigDecimal firstNonNullDecimal(BigDecimal a, BigDecimal b) {
        return a != null ? a : b;
    }

    private static Integer extractInt(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (!v.isMissingNode() && !v.isNull()) {
                if (v.isInt() || v.isLong()) {
                    return v.asInt();
                }
                String txt = v.asText("").trim();
                if (!txt.isEmpty()) {
                    try {
                        return Integer.parseInt(txt);
                    } catch (NumberFormatException ignored) {
                        // continue
                    }
                }
            }
        }
        return null;
    }

    public static String extractText(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (!v.isMissingNode() && !v.isNull()) {
                String t = v.asText("").trim();
                if (!t.isEmpty()) {
                    return t;
                }
            }
        }
        return "";
    }

    public static String extractLocalizedText(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        for (String key : keys) {
            JsonNode value = node.path(key);
            if (value.isTextual() || value.isNumber() || value.isBoolean()) {
                String text = value.asText("").trim();
                if (!text.isBlank()) return text;
            } else if (value.isObject()) {
                for (String locale : List.of("zh-CN", "zh_CN", "zh", "en-US", "en_US", "en")) {
                    String text = value.path(locale).asText("").trim();
                    if (!text.isBlank()) return text;
                }
                var it = value.fields();
                while (it.hasNext()) {
                    String text = it.next().getValue().asText("").trim();
                    if (!text.isBlank()) return text;
                }
            }
        }
        return "";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String formatMoney(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String safeCurrency(String c) {
        return (c == null || c.isBlank()) ? "CNY" : c;
    }

    private static String sanitizeError(String msg) {
        if (msg == null || msg.isBlank()) {
            return "上游通道连接失败";
        }
        return truncate(msg.replaceAll("[\\r\\n]+", " "), 240);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
