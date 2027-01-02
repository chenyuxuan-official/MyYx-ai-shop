package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamSkuCacheEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamSkuCacheMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端商品分类、品牌、规格（含外部兑换指引与 GAP-06 嵌套关联）、全局发货方式与上下架服务。
 */
@Service
public class AdminCatalogService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> VALID_CATEGORY_STATUS = Set.of("ACTIVE", "OFFLINE");
    private static final Set<String> VALID_PRODUCT_STATUS = Set.of("DRAFT", "ON_SALE", "OFFLINE");
    private static final Set<String> VALID_FULFILLMENT_TYPES = Set.of("VOUCHER", "UPSTREAM_API", "MANUAL");
    private static final Set<String> VALID_MANUAL_STOCK_MODES = Set.of("UNLIMITED", "LIMITED", "PAUSED");

    public record AdminCategoryVO(
            String id,
            String name,
            String iconUrl,
            int sortOrder,
            String status,
            Instant createdAt,
            Instant updatedAt) {}

    public record CategoryCommand(
            String name,
            String iconUrl,
            Integer sortOrder,
            String status) {}

    public record BrandVO(
            String id,
            String categoryId,
            String name,
            String subtitle,
            String description,
            String logoUrl,
            String coverUrl,
            boolean featured,
            int sortOrder,
            String status,
            Instant createdAt,
            Instant updatedAt) {}

    public record BrandCommand(
            String categoryId,
            String name,
            String subtitle,
            String description,
            String logoUrl,
            String coverUrl,
            Boolean featured,
            Integer sortOrder,
            String status) {}

    public record FulfillmentMethodVO(
            String id,
            String name,
            String type,
            String description,
            String priceDelta,
            String requiredFieldsJson,
            boolean active,
            int sortOrder,
            Instant createdAt,
            Instant updatedAt) {}

    public record FulfillmentMethodCommand(
            String name,
            String type,
            String description,
            BigDecimal priceDelta,
            String requiredFieldsJson,
            Boolean active,
            Integer sortOrder) {}

    public enum FulfillmentType {
        AUTO_CARD("VOUCHER"), UPSTREAM_API("UPSTREAM_API"), MANUAL_TOPUP("MANUAL");

        private final String methodType;

        FulfillmentType(String methodType) {
            this.methodType = methodType;
        }
    }

    public record SpecFulfillmentBindingVO(
            String methodId,
            String templateId,
            FulfillmentType fulfillmentType,
            String description,
            String requiredFieldsJson,
            Integer dailyLimit,
            Integer totalLimit,
            String methodName,
            String methodType,
            String defaultPriceDelta,
            String priceDeltaOverride,
            String manualStockMode,
            int manualStockQty,
            boolean active,
            int sortOrder,
            boolean allowBackorder,
            String upstreamChannelId,
            String upstreamSkuId,
            String upstreamProductId,
            String maxCostPrice,
            String upstreamSkuName,
            String upstreamCurrentPrice,
            boolean hybridEnabled) {}

    public record SpecFulfillmentBindingCommand(
            String methodId,
            BigDecimal priceDeltaOverride,
            String manualStockMode,
            Integer manualStockQty,
            Boolean active,
            Integer sortOrder,
            Boolean allowBackorder) {}

    public record SpecSummaryVO(
            String id,
            String brandId,
            String categoryId,
            List<SpecFulfillmentBindingVO> fulfillmentMethods,
            String name,
            String description,
            String price,
            String costPrice,
            String upstreamCode,
            boolean mustReadAck,
            String redeemUrl,
            String demoVideoUrl,
            String status,
            Instant archivedAt,
            int sortOrder,
            Instant createdAt,
            Instant updatedAt,
            int localAvailableVoucherCount) {}

    public record SpecDetailVO(
            String id,
            String brandId,
            String categoryId,
            String name,
            String description,
            String intro,
            String price,
            String costPrice,
            String upstreamCode,
            String mustRead,
            boolean mustReadAck,
            String redeemUrl,
            String redeemBtnText,
            String redeemGuide,
            String demoVideoUrl,
            String status,
            Instant archivedAt,
            int sortOrder,
            List<SpecFulfillmentBindingVO> fulfillmentMethods,
            List<String> paymentMethodIds,
            Instant createdAt,
            Instant updatedAt,
            int localAvailableVoucherCount) {}

    public record SpecDeleteResultVO(
            String id,
            String action,
            String message) {}

    public record CategoryDeleteResultVO(
            String id,
            String action,
            String message) {}

    public record SpecCommand(
            String brandId,
            String productId,
            String categoryId,
            String name,
            String description,
            String intro,
            BigDecimal price,
            BigDecimal costPrice,
            String upstreamCode,
            String mustRead,
            Boolean mustReadAck,
            String redeemUrl,
            String redeemBtnText,
            String redeemGuide,
            String demoVideoUrl,
            Integer sortOrder,
            List<InlineFulfillmentCommand> fulfillmentMethods) {}

    public record InlineFulfillmentCommand(
            FulfillmentType fulfillmentType,
            String templateId,
            Integer dailyLimit,
            Integer totalLimit,
            BigDecimal priceDeltaOverride,
            String description,
            String requiredFieldsJson,
            String manualStockMode,
            Integer manualStockQty,
            Boolean active,
            Integer sortOrder,
            Boolean allowBackorder,
            String upstreamChannelId,
            String upstreamSkuId,
            String upstreamProductId,
            BigDecimal maxCostPrice) {

        public InlineFulfillmentCommand(
                FulfillmentType fulfillmentType,
                String templateId,
                Integer dailyLimit,
                Integer totalLimit,
                BigDecimal priceDeltaOverride,
                String description,
                String requiredFieldsJson,
                String manualStockMode,
                Integer manualStockQty,
                Boolean active,
                Integer sortOrder,
                Boolean allowBackorder) {
            this(fulfillmentType, templateId, dailyLimit, totalLimit, priceDeltaOverride, description,
                    requiredFieldsJson, manualStockMode, manualStockQty, active, sortOrder, allowBackorder,
                    null, null, null, null);
        }
    }

    private final CategoryMapper categoryMapper;
    private final ProductBrandMapper productBrandMapper;
    private final ProductSpecMapper productSpecMapper;
    private final FulfillmentMethodMapper fulfillmentMethodMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final PaymentMethodMapper paymentMethodMapper;
    private final SpecPaymentMethodMapper specPaymentMethodMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final ShopOrderMapper shopOrderMapper;
    private final UpstreamChannelMapper upstreamChannelMapper;
    private final UpstreamSkuCacheMapper upstreamSkuCacheMapper;
    private final AdminAuditService auditService;

    public AdminCatalogService(
            CategoryMapper categoryMapper,
            ProductBrandMapper productBrandMapper,
            ProductSpecMapper productSpecMapper,
            FulfillmentMethodMapper fulfillmentMethodMapper,
            SpecFulfillmentMethodMapper specFulfillmentMethodMapper,
            PaymentMethodMapper paymentMethodMapper,
            SpecPaymentMethodMapper specPaymentMethodMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            ShopOrderMapper shopOrderMapper,
            UpstreamChannelMapper upstreamChannelMapper,
            UpstreamSkuCacheMapper upstreamSkuCacheMapper,
            AdminAuditService auditService) {
        this.categoryMapper = categoryMapper;
        this.productBrandMapper = productBrandMapper;
        this.productSpecMapper = productSpecMapper;
        this.fulfillmentMethodMapper = fulfillmentMethodMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.paymentMethodMapper = paymentMethodMapper;
        this.specPaymentMethodMapper = specPaymentMethodMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.shopOrderMapper = shopOrderMapper;
        this.upstreamChannelMapper = upstreamChannelMapper;
        this.upstreamSkuCacheMapper = upstreamSkuCacheMapper;
        this.auditService = auditService;
    }

    // ==================== Category ====================

    public List<AdminCategoryVO> listCategories() {
        return categoryMapper.selectList(new LambdaQueryWrapper<CategoryEntity>()
                        .orderByAsc(CategoryEntity::getSortOrder)
                        .orderByAsc(CategoryEntity::getId))
                .stream()
                .map(this::toAdminCategoryVO)
                .toList();
    }

    @Transactional
    public AdminCategoryVO createCategory(CategoryCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "分类名称不能为空");
        }
        String status = normalizeEnum(cmd.status(), VALID_CATEGORY_STATUS, "ACTIVE", "分类状态非法");
        Instant now = Instant.now();
        CategoryEntity e = new CategoryEntity();
        e.setName(cmd.name().trim());
        e.setIconUrl(nullToEmpty(cmd.iconUrl()));
        e.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
        e.setStatus(status);
        e.setCreatedAt(now);
        e.setUpdatedAt(now);
        categoryMapper.insert(e);
        ensureDefaultBrand(e);
        auditService.record(adminId, "CATEGORY_CREATE", "CATEGORY", String.valueOf(e.getId()), Map.of("name", e.getName()), ip);
        return toAdminCategoryVO(e);
    }

    @Transactional
    public AdminCategoryVO updateCategory(Long id, CategoryCommand cmd, Long adminId, String ip) {
        CategoryEntity e = lockCategory(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "分类不存在");
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            e.setName(cmd.name().trim());
        }
        if (cmd.iconUrl() != null) {
            e.setIconUrl(cmd.iconUrl().trim());
        }
        if (cmd.sortOrder() != null) {
            e.setSortOrder(cmd.sortOrder());
        }
        if (cmd.status() != null && !cmd.status().isBlank()) {
            e.setStatus(normalizeEnum(cmd.status(), VALID_CATEGORY_STATUS, e.getStatus(), "分类状态非法"));
        }
        e.setUpdatedAt(Instant.now());
        categoryMapper.updateById(e);
        ensureDefaultBrand(e);
        auditService.record(adminId, "CATEGORY_UPDATE", "CATEGORY", String.valueOf(id), Map.of("name", e.getName(), "status", e.getStatus()), ip);
        return toAdminCategoryVO(e);
    }

    @Transactional
    public CategoryDeleteResultVO deleteCategory(Long id, Long adminId, String ip) {
        CategoryEntity e = lockCategory(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "分类不存在");
        }
        List<ProductBrandEntity> brands = productBrandMapper.selectList(
                new LambdaQueryWrapper<ProductBrandEntity>()
                        .eq(ProductBrandEntity::getCategoryId, id)
                        .last("FOR UPDATE"));
        List<Long> brandIds = brands.stream().map(ProductBrandEntity::getId).toList();
        long totalSpecs = 0L;
        long activeSpecs = 0L;
        if (!brandIds.isEmpty()) {
            Long totalCnt = productSpecMapper.selectCount(new LambdaQueryWrapper<ProductSpecEntity>()
                    .in(ProductSpecEntity::getBrandId, brandIds));
            totalSpecs = totalCnt == null ? 0L : totalCnt;
            if (totalSpecs > 0) {
                Long activeCnt = productSpecMapper.selectCount(new LambdaQueryWrapper<ProductSpecEntity>()
                        .in(ProductSpecEntity::getBrandId, brandIds)
                        .ne(ProductSpecEntity::getStatus, "ARCHIVED"));
                activeSpecs = activeCnt == null ? 0L : activeCnt;
            }
        }
        if (totalSpecs == 0L) {
            if (!brandIds.isEmpty()) {
                productBrandMapper.delete(new LambdaQueryWrapper<ProductBrandEntity>()
                        .eq(ProductBrandEntity::getCategoryId, id));
            }
            categoryMapper.deleteById(id);
            auditService.record(
                    adminId,
                    "CATEGORY_DELETE",
                    "CATEGORY",
                    String.valueOf(id),
                    Map.of("name", e.getName(), "action", "DELETED"),
                    ip);
            return new CategoryDeleteResultVO(String.valueOf(id), "DELETED", "空分类已彻底删除");
        }

        Instant now = Instant.now();
        e.setStatus("OFFLINE");
        e.setUpdatedAt(now);
        categoryMapper.updateById(e);
        ensureDefaultBrand(e);
        for (ProductBrandEntity brand : brands) {
            if (!Integer.valueOf(1).equals(brand.getCategoryDefault()) && !"OFFLINE".equals(brand.getStatus())) {
                brand.setStatus("OFFLINE");
                brand.setUpdatedAt(now);
                productBrandMapper.updateById(brand);
            }
        }
        String message = activeSpecs > 0
                ? "该分类下仍有未删除商品，已自动停用下线"
                : "该分类下存在已归档历史商品记录，已自动停用下线（不影响历史对账）";
        auditService.record(
                adminId,
                "CATEGORY_OFFLINE",
                "CATEGORY",
                String.valueOf(id),
                Map.of("name", e.getName(), "action", "OFFLINED", "totalSpecs", totalSpecs, "activeSpecs", activeSpecs),
                ip);
        return new CategoryDeleteResultVO(String.valueOf(id), "OFFLINED", message);
    }

    // ==================== Brand ====================

    public List<BrandVO> listBrands(String categoryId) {
        LambdaQueryWrapper<ProductBrandEntity> query = new LambdaQueryWrapper<ProductBrandEntity>()
                .orderByAsc(ProductBrandEntity::getSortOrder)
                .orderByAsc(ProductBrandEntity::getId);
        if (categoryId != null && !categoryId.isBlank()) {
            query.eq(ProductBrandEntity::getCategoryId, parseId(categoryId, "categoryId"));
        }
        return productBrandMapper.selectList(query).stream().map(this::toBrandVO).toList();
    }

    @Transactional
    public BrandVO createBrand(BrandCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "品牌名称不能为空");
        }
        Long categoryId = parseId(cmd.categoryId(), "categoryId");
        if (categoryMapper.selectById(categoryId) == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "关联分类不存在");
        }
        String status = normalizeEnum(cmd.status(), VALID_PRODUCT_STATUS, "DRAFT", "品牌状态非法");
        Instant now = Instant.now();
        ProductBrandEntity e = new ProductBrandEntity();
        e.setCategoryId(categoryId);
        e.setName(cmd.name().trim());
        e.setSubtitle(nullToEmpty(cmd.subtitle()));
        e.setDescription(nullToEmpty(cmd.description()));
        e.setLogoUrl(nullToEmpty(cmd.logoUrl()));
        e.setCoverUrl(nullToEmpty(cmd.coverUrl()));
        e.setIsFeatured(Boolean.TRUE.equals(cmd.featured()) ? 1 : 0);
        e.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
        e.setStatus(status);
        e.setCreatedAt(now);
        e.setUpdatedAt(now);
        productBrandMapper.insert(e);
        auditService.record(adminId, "BRAND_CREATE", "PRODUCT_BRAND", String.valueOf(e.getId()), Map.of("name", e.getName()), ip);
        return toBrandVO(e);
    }

    @Transactional
    public BrandVO updateBrand(Long id, BrandCommand cmd, Long adminId, String ip) {
        ProductBrandEntity e = productBrandMapper.selectById(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "品牌不存在");
        }
        rejectDefaultBrandEdit(e);
        if (cmd.categoryId() != null && !cmd.categoryId().isBlank()) {
            Long catId = parseId(cmd.categoryId(), "categoryId");
            if (categoryMapper.selectById(catId) == null) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "关联分类不存在");
            }
            e.setCategoryId(catId);
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            e.setName(cmd.name().trim());
        }
        if (cmd.subtitle() != null) {
            e.setSubtitle(cmd.subtitle().trim());
        }
        if (cmd.description() != null) {
            e.setDescription(cmd.description());
        }
        if (cmd.logoUrl() != null) {
            e.setLogoUrl(cmd.logoUrl().trim());
        }
        if (cmd.coverUrl() != null) {
            e.setCoverUrl(cmd.coverUrl().trim());
        }
        if (cmd.featured() != null) {
            e.setIsFeatured(cmd.featured() ? 1 : 0);
        }
        if (cmd.sortOrder() != null) {
            e.setSortOrder(cmd.sortOrder());
        }
        if (cmd.status() != null && !cmd.status().isBlank()) {
            e.setStatus(normalizeEnum(cmd.status(), VALID_PRODUCT_STATUS, e.getStatus(), "品牌状态非法"));
        }
        e.setUpdatedAt(Instant.now());
        productBrandMapper.updateById(e);
        auditService.record(adminId, "BRAND_UPDATE", "PRODUCT_BRAND", String.valueOf(id), Map.of("name", e.getName(), "status", e.getStatus()), ip);
        return toBrandVO(e);
    }

    @Transactional
    public void deleteBrand(Long id, Long adminId, String ip) {
        ProductBrandEntity e = productBrandMapper.selectById(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "品牌不存在");
        }
        rejectDefaultBrandEdit(e);
        e.setStatus("OFFLINE");
        e.setUpdatedAt(Instant.now());
        productBrandMapper.updateById(e);
        auditService.record(adminId, "BRAND_OFFLINE", "PRODUCT_BRAND", String.valueOf(id), Map.of("name", e.getName()), ip);
    }

    // ==================== Spec ====================

    public List<SpecSummaryVO> listSpecs(String brandId) {
        return listSpecs(brandId, false);
    }

    public List<SpecSummaryVO> listSpecs(String brandId, boolean includeArchived) {
        LambdaQueryWrapper<ProductSpecEntity> query = new LambdaQueryWrapper<ProductSpecEntity>()
                .orderByAsc(ProductSpecEntity::getSortOrder)
                .orderByAsc(ProductSpecEntity::getId);
        if (brandId != null && !brandId.isBlank()) {
            query.eq(ProductSpecEntity::getBrandId, parseId(brandId, "brandId"));
        }
        if (!includeArchived) {
            query.ne(ProductSpecEntity::getStatus, "ARCHIVED");
        }
        var specs = productSpecMapper.selectList(query);
        if (specs.isEmpty()) return List.of();
        var categories = productBrandMapper.selectList(new LambdaQueryWrapper<ProductBrandEntity>()
                        .in(ProductBrandEntity::getId, specs.stream().map(ProductSpecEntity::getBrandId).distinct().toList()))
                .stream().collect(Collectors.toMap(ProductBrandEntity::getId, ProductBrandEntity::getCategoryId));
        var specIds = specs.stream().map(ProductSpecEntity::getId).toList();
        var methods = bindingsBySpec(specIds);
        var localStockCounts = localAvailableVoucherCounts(specIds);
        return specs.stream().map(e -> toSpecSummaryVO(e, categories.get(e.getBrandId()),
                methods.getOrDefault(e.getId(), List.of()),
                localStockCounts.getOrDefault(e.getId(), 0))).toList();
    }

    public SpecDetailVO getSpecDetail(Long id) {
        ProductSpecEntity spec = productSpecMapper.selectById(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        var fmList = bindingsBySpec(List.of(id)).getOrDefault(id, List.of());
        int localAvailCount = localAvailableVoucherCounts(List.of(id)).getOrDefault(id, 0);
        List<String> pmIds = specPaymentMethodMapper.selectList(
                        new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                                .eq(SpecPaymentMethodEntity::getSpecId, id)
                                .eq(SpecPaymentMethodEntity::getIsActive, 1)
                                .orderByAsc(SpecPaymentMethodEntity::getSortOrder))
                .stream()
                .map(p -> String.valueOf(p.getPaymentMethodId()))
                .toList();

        return new SpecDetailVO(
                String.valueOf(spec.getId()),
                String.valueOf(spec.getBrandId()),
                categoryIdForBrand(spec.getBrandId()),
                spec.getName(),
                spec.getDescription(),
                spec.getIntro(),
                formatMoney(spec.getPrice()),
                formatMoney(spec.getCostPrice()),
                spec.getUpstreamCode(),
                spec.getMustRead(),
                spec.getMustReadAck() != null && spec.getMustReadAck() == 1,
                spec.getRedeemUrl(),
                spec.getRedeemBtnText(),
                spec.getRedeemGuide(),
                nullToEmpty(spec.getDemoVideoUrl()),
                spec.getStatus(),
                spec.getArchivedAt(),
                spec.getSortOrder() == null ? 0 : spec.getSortOrder(),
                fmList,
                pmIds,
                spec.getCreatedAt(),
                spec.getUpdatedAt(),
                localAvailCount);
    }

    private Map<Long, List<SpecFulfillmentBindingVO>> bindingsBySpec(List<Long> ids) {
        List<SpecFulfillmentMethodEntity> bindings = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .in(SpecFulfillmentMethodEntity::getSpecId, ids)
                        .orderByAsc(SpecFulfillmentMethodEntity::getSortOrder)
                        .orderByAsc(SpecFulfillmentMethodEntity::getMethodId));
        if (bindings.isEmpty()) return Map.of();
        Map<Long, FulfillmentMethodEntity> methodMap = fulfillmentMethodMapper.selectList(
                        new LambdaQueryWrapper<FulfillmentMethodEntity>().in(FulfillmentMethodEntity::getId,
                                bindings.stream().map(SpecFulfillmentMethodEntity::getMethodId).distinct().toList())).stream()
                .collect(Collectors.toMap(FulfillmentMethodEntity::getId, Function.identity()));

        return bindings.stream().collect(Collectors.groupingBy(SpecFulfillmentMethodEntity::getSpecId,
                Collectors.mapping(b -> toBinding(b, methodMap.get(b.getMethodId())), Collectors.toList())));
    }

    private SpecFulfillmentBindingVO toBinding(SpecFulfillmentMethodEntity b, FulfillmentMethodEntity fm) {
        FulfillmentType ft = "VOUCHER".equals(fm.getType())
                ? FulfillmentType.AUTO_CARD
                : ("UPSTREAM_API".equals(fm.getType()) ? FulfillmentType.UPSTREAM_API : FulfillmentType.MANUAL_TOPUP);
        String upSkuName = null;
        String upCurPrice = null;
        if (b.getUpstreamChannelId() != null && present(b.getUpstreamSkuId())) {
            UpstreamSkuCacheEntity cached = upstreamSkuCacheMapper.selectOne(
                    new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                            .eq(UpstreamSkuCacheEntity::getChannelId, b.getUpstreamChannelId())
                            .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, b.getUpstreamSkuId())
                            .last("LIMIT 1"));
            if (cached != null) {
                upSkuName = present(cached.getSkuName()) ? cached.getSkuName() : cached.getProductName();
                upCurPrice = cached.getUpstreamPrice() == null ? null : formatMoney(cached.getUpstreamPrice());
            }
        }
        return new SpecFulfillmentBindingVO(
                String.valueOf(b.getMethodId()),
                String.valueOf(b.getMethodId()),
                ft,
                b.descriptionFor(fm), b.fieldsFor(fm), b.getDailyLimit(), b.getTotalLimit(),
                fm.getName(), fm.getType(), formatMoney(fm.getPriceDelta()),
                b.getPriceDeltaOverride() == null ? null : formatMoney(b.getPriceDeltaOverride()),
                b.getManualStockMode(),
                b.getManualStockQty() == null ? 0 : b.getManualStockQty(),
                b.getIsActive() != null && b.getIsActive() == 1,
                b.getSortOrder() == null ? 0 : b.getSortOrder(),
                Integer.valueOf(1).equals(b.getAllowBackorder()),
                b.getUpstreamChannelId() == null ? null : String.valueOf(b.getUpstreamChannelId()),
                b.getUpstreamSkuId(),
                b.getUpstreamProductId(),
                b.getMaxCostPrice() == null ? null : formatMoney(b.getMaxCostPrice()),
                upSkuName,
                upCurPrice,
                "VOUCHER".equals(fm.getType()) && b.getUpstreamChannelId() != null && present(b.getUpstreamSkuId()));
    }

    @Transactional
    public SpecDetailVO createSpec(SpecCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "规格名称不能为空");
        }
        if (cmd.price() == null || cmd.price().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "规格售价必须大于 0");
        }
        Long brandId = resolveBrandId(cmd);
        validateExternalHttpUrl(cmd.redeemUrl(), "外部兑换链接");
        validateExternalHttpUrl(cmd.demoVideoUrl(), "演示视频链接");
        Instant now = Instant.now();
        ProductSpecEntity e = new ProductSpecEntity();
        e.setBrandId(brandId);
        e.setName(cmd.name().trim());
        e.setDescription(nullToEmpty(cmd.description()));
        e.setIntro(nullToEmpty(cmd.intro()));
        e.setPrice(cmd.price().setScale(2, RoundingMode.HALF_UP));
        e.setCostPrice(cmd.costPrice() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : cmd.costPrice().setScale(2, RoundingMode.HALF_UP));
        e.setUpstreamCode(nullToEmpty(cmd.upstreamCode()));
        e.setMustRead(nullToEmpty(cmd.mustRead()));
        e.setMustReadAck(Boolean.TRUE.equals(cmd.mustReadAck()) ? 1 : 0);
        e.setRedeemUrl(nullToEmpty(cmd.redeemUrl()));
        e.setRedeemBtnText(nullToEmpty(cmd.redeemBtnText()));
        e.setRedeemGuide(nullToEmpty(cmd.redeemGuide()));
        e.setDemoVideoUrl(nullToEmpty(cmd.demoVideoUrl()));
        e.setStatus("DRAFT");
        e.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
        e.setCreatedAt(now);
        e.setUpdatedAt(now);
        productSpecMapper.insert(e);
        applyInlineFulfillment(e.getId(), cmd.fulfillmentMethods());
        ensureInlineAutoCardPool(e, cmd.fulfillmentMethods());
        auditService.record(adminId, "SPEC_CREATE", "PRODUCT_SPEC", String.valueOf(e.getId()), Map.of("name", e.getName(), "price", formatMoney(e.getPrice())), ip);
        return getSpecDetail(e.getId());
    }

    @Transactional
    public SpecDetailVO updateSpec(Long id, SpecCommand cmd, Long adminId, String ip) {
        Long resolvedBrandId = (present(cmd.brandId()) || present(cmd.productId()) || present(cmd.categoryId()))
                ? resolveBrandId(cmd)
                : null;
        ProductSpecEntity e = lockSpec(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        rejectArchivedSpec(e);
        if (resolvedBrandId != null) {
            e.setBrandId(resolvedBrandId);
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            e.setName(cmd.name().trim());
        }
        if (cmd.description() != null) {
            e.setDescription(cmd.description());
        }
        if (cmd.intro() != null) {
            e.setIntro(cmd.intro());
        }
        if (cmd.price() != null) {
            if (cmd.price().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "规格售价必须大于 0");
            }
            e.setPrice(cmd.price().setScale(2, RoundingMode.HALF_UP));
        }
        if (cmd.costPrice() != null) {
            e.setCostPrice(cmd.costPrice().setScale(2, RoundingMode.HALF_UP));
        }
        if (cmd.upstreamCode() != null) {
            e.setUpstreamCode(cmd.upstreamCode().trim());
        }
        if (cmd.mustRead() != null) {
            e.setMustRead(cmd.mustRead());
        }
        if (cmd.mustReadAck() != null) {
            e.setMustReadAck(cmd.mustReadAck() ? 1 : 0);
        }
        if (cmd.redeemUrl() != null) {
            validateExternalHttpUrl(cmd.redeemUrl(), "外部兑换链接");
            e.setRedeemUrl(cmd.redeemUrl().trim());
        }
        if (cmd.redeemBtnText() != null) {
            e.setRedeemBtnText(cmd.redeemBtnText().trim());
        }
        if (cmd.redeemGuide() != null) {
            e.setRedeemGuide(cmd.redeemGuide());
        }
        if (cmd.demoVideoUrl() != null) {
            validateExternalHttpUrl(cmd.demoVideoUrl(), "演示视频链接");
            e.setDemoVideoUrl(cmd.demoVideoUrl().trim());
        }
        if (cmd.sortOrder() != null) {
            e.setSortOrder(cmd.sortOrder());
        }
        e.setUpdatedAt(Instant.now());
        productSpecMapper.updateById(e);
        applyInlineFulfillment(id, cmd.fulfillmentMethods());
        ensureInlineAutoCardPool(e, cmd.fulfillmentMethods());
        if (cmd.fulfillmentMethods() != null && "ON_SALE".equals(e.getStatus())) {
            validatePublishedFulfillment(id);
        }
        auditService.record(adminId, "SPEC_UPDATE", "PRODUCT_SPEC", String.valueOf(id), Map.of("name", e.getName(), "price", formatMoney(e.getPrice())), ip);
        return getSpecDetail(id);
    }

    @Transactional
    public SpecDetailVO publishSpec(Long id, Long adminId, String ip) {
        ProductSpecEntity spec = lockSpec(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        rejectArchivedSpec(spec);
        validatePublishedFulfillment(id);
        List<SpecPaymentMethodEntity> activePayments = specPaymentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                        .eq(SpecPaymentMethodEntity::getSpecId, id)
                        .eq(SpecPaymentMethodEntity::getIsActive, 1));
        int validPaymentCount = 0;
        for (SpecPaymentMethodEntity spm : activePayments) {
            PaymentMethodEntity pm = paymentMethodMapper.selectById(spm.getPaymentMethodId());
            if (pm != null && pm.getIsActive() != null && pm.getIsActive() == 1) {
                validPaymentCount++;
            }
        }
        if (validPaymentCount == 0) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "上架前请至少绑定 1 种已启用的支付方式");
        }

        spec.setStatus("ON_SALE");
        spec.setUpdatedAt(Instant.now());
        productSpecMapper.updateById(spec);
        auditService.record(adminId, "SPEC_PUBLISH", "PRODUCT_SPEC", String.valueOf(id), Map.of("status", "ON_SALE"), ip);
        return getSpecDetail(id);
    }

    private void validatePublishedFulfillment(Long id) {
        List<SpecFulfillmentMethodEntity> activeBindings = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, id)
                        .eq(SpecFulfillmentMethodEntity::getIsActive, 1));
        int validFulfillmentCount = 0;
        boolean hasVoucherMethod = false;
        for (SpecFulfillmentMethodEntity b : activeBindings) {
            FulfillmentMethodEntity fm = fulfillmentMethodMapper.selectById(b.getMethodId());
            if (fm != null && fm.getIsActive() != null && fm.getIsActive() == 1) {
                validFulfillmentCount++;
                if ("VOUCHER".equals(fm.getType())) {
                    hasVoucherMethod = true;
                } else if ("UPSTREAM_API".equals(fm.getType())) {
                    if (b.getUpstreamChannelId() == null || !present(b.getUpstreamSkuId())) {
                        throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "上游 API 自动发卡规格上架前必须绑定上游渠道与商品 SKU");
                    }
                    UpstreamChannelEntity ch = upstreamChannelMapper.selectById(b.getUpstreamChannelId());
                    if (ch == null || !Integer.valueOf(1).equals(ch.getIsActive())) {
                        throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "绑定的上游渠道不存在或已停用");
                    }
                }
            }
        }
        if (validFulfillmentCount == 0) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "上架前请至少绑定 1 种有效发货方式");
        }
        if (hasVoucherMethod) {
            VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                    .eq(VoucherPoolEntity::getSpecId, id)
                    .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                    .last("LIMIT 1"));
            if (pool == null) {
                throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "自动发卡规格上架前必须绑定启用的卡密库存池");
            }
        }
    }

    @Transactional
    public SpecDetailVO offlineSpec(Long id, Long adminId, String ip) {
        ProductSpecEntity spec = lockSpec(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        rejectArchivedSpec(spec);
        spec.setStatus("OFFLINE");
        spec.setUpdatedAt(Instant.now());
        productSpecMapper.updateById(spec);
        auditService.record(adminId, "SPEC_OFFLINE", "PRODUCT_SPEC", String.valueOf(id), Map.of("status", "OFFLINE"), ip);
        return getSpecDetail(id);
    }

    @Transactional
    public SpecDeleteResultVO deleteSpec(Long id, Long adminId, String ip) {
        ProductSpecEntity spec = lockSpec(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        List<VoucherPoolEntity> pools = voucherPoolMapper.selectList(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, id)
                .last("FOR UPDATE"));
        specFulfillmentMethodMapper.selectList(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                .eq(SpecFulfillmentMethodEntity::getSpecId, id)
                .last("FOR UPDATE"));

        if ("ARCHIVED".equals(spec.getStatus())) {
            pausePools(pools, Instant.now());
            return new SpecDeleteResultVO(String.valueOf(id), "ARCHIVED", "该商品已处于归档隐藏状态");
        }

        long blockingCodes = 0L;
        for (VoucherPoolEntity pool : pools) {
            Long cnt = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                    .eq(VoucherCodeEntity::getPoolId, pool.getId())
                    .notIn(VoucherCodeEntity::getStatus, List.of("DELIVERED", "INVALID")));
            blockingCodes += (cnt == null ? 0L : cnt);
        }
        if (blockingCodes > 0L) {
            throw new BusinessException(
                    ErrorCode.INVALID_ORDER_STATE,
                    "该商品卡密池仍有 " + blockingCodes + " 条未发放/锁定卡密，请先前往卡密管理作废清空后再删除");
        }

        Long orderCount = shopOrderMapper.selectCount(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getSpecId, id));
        long deliveredCodes = 0L;
        for (VoucherPoolEntity pool : pools) {
            Long cnt = voucherCodeMapper.selectCount(new LambdaQueryWrapper<VoucherCodeEntity>()
                    .eq(VoucherCodeEntity::getPoolId, pool.getId())
                    .and(w -> w.eq(VoucherCodeEntity::getStatus, "DELIVERED")
                            .or()
                            .isNotNull(VoucherCodeEntity::getOrderId)));
            deliveredCodes += (cnt == null ? 0L : cnt);
        }
        boolean hasHistoricalOrders = (orderCount != null && orderCount > 0L) || deliveredCodes > 0L;

        if (!hasHistoricalOrders) {
            for (VoucherPoolEntity pool : pools) {
                voucherCodeMapper.delete(new LambdaQueryWrapper<VoucherCodeEntity>()
                        .eq(VoucherCodeEntity::getPoolId, pool.getId())
                        .eq(VoucherCodeEntity::getStatus, "INVALID")
                        .isNull(VoucherCodeEntity::getOrderId));
                voucherPoolMapper.deleteById(pool.getId());
            }
            specFulfillmentMethodMapper.delete(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                    .eq(SpecFulfillmentMethodEntity::getSpecId, id));
            specPaymentMethodMapper.delete(new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                    .eq(SpecPaymentMethodEntity::getSpecId, id));
            productSpecMapper.deleteById(id);
            auditService.record(
                    adminId,
                    "SPEC_DELETE",
                    "PRODUCT_SPEC",
                    String.valueOf(id),
                    Map.of("action", "DELETED", "name", spec.getName(), "brandId", String.valueOf(spec.getBrandId())),
                    ip);
            return new SpecDeleteResultVO(String.valueOf(id), "DELETED", "商品已彻底删除");
        }

        Instant now = Instant.now();
        spec.setStatus("ARCHIVED");
        spec.setArchivedAt(now);
        spec.setUpdatedAt(now);
        productSpecMapper.updateById(spec);
        pausePools(pools, now);
        auditService.record(
                adminId,
                "SPEC_ARCHIVE",
                "PRODUCT_SPEC",
                String.valueOf(id),
                Map.of("action", "ARCHIVED", "name", spec.getName(), "orderCount", orderCount == null ? 0L : orderCount),
                ip);
        return new SpecDeleteResultVO(
                String.valueOf(id),
                "ARCHIVED",
                "该商品存在历史订单，已自动归档隐藏（不影响历史订单与对账）");
    }

    @Transactional
    public SpecDetailVO updateSpecFulfillmentMethods(
            Long specId, List<SpecFulfillmentBindingCommand> bindings, Long adminId, String ip) {
        ProductSpecEntity spec = lockSpec(specId);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        rejectArchivedSpec(spec);
        // The original binding endpoint knows nothing about per-SKU forms, descriptions or quotas.
        var existing = specFulfillmentMethodMapper.selectList(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, specId).last("FOR UPDATE"))
                .stream().collect(Collectors.toMap(SpecFulfillmentMethodEntity::getMethodId, Function.identity()));
        applyInlineFulfillment(specId, bindings == null ? List.of() : bindings.stream().map(b -> {
            var previous = existing.getOrDefault(parseId(b.methodId(), "methodId"), new SpecFulfillmentMethodEntity());
            return new InlineFulfillmentCommand(null, b.methodId(), previous.getDailyLimit(), previous.getTotalLimit(),
                    b.priceDeltaOverride(), previous.getDescriptionOverride(), previous.getFieldsOverride(),
                    b.manualStockMode(), b.manualStockQty(), b.active(), b.sortOrder(),
                    b.allowBackorder() == null ? Integer.valueOf(1).equals(previous.getAllowBackorder()) : b.allowBackorder(),
                    previous.getUpstreamChannelId() == null ? null : String.valueOf(previous.getUpstreamChannelId()),
                    previous.getUpstreamSkuId(),
                    previous.getUpstreamProductId(),
                    previous.getMaxCostPrice());
        }).toList());
        auditService.record(
                adminId,
                "SPEC_FULFILLMENT_BIND",
                "PRODUCT_SPEC",
                String.valueOf(specId),
                Map.of("count", bindings == null ? 0 : bindings.size()),
                ip);
        return getSpecDetail(specId);
    }

    @Transactional
    public SpecDetailVO updateSpecPaymentMethods(
            Long specId, List<String> paymentMethodIds, Long adminId, String ip) {
        ProductSpecEntity spec = lockSpec(specId);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        rejectArchivedSpec(spec);
        specPaymentMethodMapper.delete(new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                .eq(SpecPaymentMethodEntity::getSpecId, specId));
        int sort = 10;
        if (paymentMethodIds != null) {
            for (String pmIdStr : paymentMethodIds) {
                Long pmId = parseId(pmIdStr, "paymentMethodId");
                if (paymentMethodMapper.selectById(pmId) == null) {
                    throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "支付方式不存在: " + pmId);
                }
                SpecPaymentMethodEntity row = new SpecPaymentMethodEntity();
                row.setSpecId(specId);
                row.setPaymentMethodId(pmId);
                row.setIsActive(1);
                row.setSortOrder(sort);
                sort += 10;
                specPaymentMethodMapper.insert(row);
            }
        }
        auditService.record(
                adminId,
                "SPEC_PAYMENT_BIND",
                "PRODUCT_SPEC",
                String.valueOf(specId),
                Map.of("paymentMethodIds", paymentMethodIds == null ? List.of() : paymentMethodIds),
                ip);
        return getSpecDetail(specId);
    }

    // ==================== FulfillmentMethod ====================

    public List<FulfillmentMethodVO> listFulfillmentMethods() {
        return fulfillmentMethodMapper.selectList(new LambdaQueryWrapper<FulfillmentMethodEntity>()
                        .orderByAsc(FulfillmentMethodEntity::getSortOrder)
                        .orderByAsc(FulfillmentMethodEntity::getId))
                .stream()
                .map(this::toFulfillmentMethodVO)
                .toList();
    }

    @Transactional
    public FulfillmentMethodVO createFulfillmentMethod(
            FulfillmentMethodCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "发货方式名称不能为空");
        }
        String type = normalizeEnum(cmd.type(), VALID_FULFILLMENT_TYPES, null, "发货方式类型仅支持 VOUCHER 或 MANUAL");
        Instant now = Instant.now();
        FulfillmentMethodEntity e = new FulfillmentMethodEntity();
        e.setName(cmd.name().trim());
        e.setType(type);
        e.setDescription(nullToEmpty(cmd.description()));
        e.setPriceDelta(cmd.priceDelta() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : cmd.priceDelta().setScale(2, RoundingMode.HALF_UP));
        e.setRequiredFieldsJson(normalizeJsonArray(cmd.requiredFieldsJson()));
        e.setIsActive(Boolean.FALSE.equals(cmd.active()) ? 0 : 1);
        e.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
        e.setCreatedAt(now);
        e.setUpdatedAt(now);
        fulfillmentMethodMapper.insert(e);
        auditService.record(adminId, "FULFILLMENT_METHOD_CREATE", "FULFILLMENT_METHOD", String.valueOf(e.getId()), Map.of("name", e.getName(), "type", type), ip);
        return toFulfillmentMethodVO(e);
    }

    @Transactional
    public FulfillmentMethodVO updateFulfillmentMethod(
            Long id, FulfillmentMethodCommand cmd, Long adminId, String ip) {
        FulfillmentMethodEntity e = fulfillmentMethodMapper.selectById(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "发货方式不存在");
        }
        if (e.getBuiltinCode() != null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "内置发货方式请在规格中配置");
        }
        if (cmd.name() != null && !cmd.name().isBlank()) {
            e.setName(cmd.name().trim());
        }
        if (cmd.type() != null && !cmd.type().isBlank()) {
            e.setType(normalizeEnum(cmd.type(), VALID_FULFILLMENT_TYPES, e.getType(), "发货方式类型非法"));
        }
        if (cmd.description() != null) {
            e.setDescription(cmd.description());
        }
        if (cmd.priceDelta() != null) {
            e.setPriceDelta(cmd.priceDelta().setScale(2, RoundingMode.HALF_UP));
        }
        if (cmd.requiredFieldsJson() != null) {
            e.setRequiredFieldsJson(normalizeJsonArray(cmd.requiredFieldsJson()));
        }
        if (cmd.active() != null) {
            e.setIsActive(cmd.active() ? 1 : 0);
        }
        if (cmd.sortOrder() != null) {
            e.setSortOrder(cmd.sortOrder());
        }
        e.setUpdatedAt(Instant.now());
        fulfillmentMethodMapper.updateById(e);
        auditService.record(adminId, "FULFILLMENT_METHOD_UPDATE", "FULFILLMENT_METHOD", String.valueOf(id), Map.of("name", e.getName(), "active", e.getIsActive() == 1), ip);
        return toFulfillmentMethodVO(e);
    }

    // ==================== Helpers ====================

    private void validateExternalHttpUrl(String url, String fieldLabel) {
        if (url == null || url.isBlank()) {
            return;
        }
        String trimmed = url.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, fieldLabel + "仅支持 http:// 或 https:// 协议");
        }
    }

    private AdminCategoryVO toAdminCategoryVO(CategoryEntity e) {
        return new AdminCategoryVO(
                String.valueOf(e.getId()),
                e.getName(),
                nullToEmpty(e.getIconUrl()),
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getStatus(),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }

    private BrandVO toBrandVO(ProductBrandEntity e) {
        return new BrandVO(
                String.valueOf(e.getId()),
                String.valueOf(e.getCategoryId()),
                e.getName(),
                nullToEmpty(e.getSubtitle()),
                nullToEmpty(e.getDescription()),
                nullToEmpty(e.getLogoUrl()),
                nullToEmpty(e.getCoverUrl()),
                e.getIsFeatured() != null && e.getIsFeatured() == 1,
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getStatus(),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }

    private SpecSummaryVO toSpecSummaryVO(
            ProductSpecEntity e, Long categoryId, List<SpecFulfillmentBindingVO> methods, int localAvailableVoucherCount) {
        return new SpecSummaryVO(
                String.valueOf(e.getId()),
                String.valueOf(e.getBrandId()),
                String.valueOf(categoryId), methods,
                e.getName(),
                nullToEmpty(e.getDescription()),
                formatMoney(e.getPrice()),
                formatMoney(e.getCostPrice()),
                nullToEmpty(e.getUpstreamCode()),
                e.getMustReadAck() != null && e.getMustReadAck() == 1,
                nullToEmpty(e.getRedeemUrl()),
                nullToEmpty(e.getDemoVideoUrl()),
                e.getStatus(),
                e.getArchivedAt(),
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getCreatedAt(),
                e.getUpdatedAt(),
                localAvailableVoucherCount);
    }

    private Map<Long, Integer> localAvailableVoucherCounts(List<Long> specIds) {
        if (specIds == null || specIds.isEmpty()) {
            return Map.of();
        }
        List<VoucherPoolEntity> pools = voucherPoolMapper.selectList(
                new LambdaQueryWrapper<VoucherPoolEntity>().in(VoucherPoolEntity::getSpecId, specIds));
        Map<Long, Integer> counts = new java.util.HashMap<>();
        for (VoucherPoolEntity pool : pools) {
            long avail = voucherCodeMapper.countAvailableByPoolId(pool.getId());
            counts.merge(pool.getSpecId(), (int) avail, Integer::sum);
        }
        return counts;
    }

    private static void rejectArchivedSpec(ProductSpecEntity spec) {
        if ("ARCHIVED".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "已归档商品不允许编辑、修改配置或上下架");
        }
    }

    private void pausePools(List<VoucherPoolEntity> pools, Instant now) {
        for (VoucherPoolEntity pool : pools) {
            if (!"PAUSED".equals(pool.getStatus())) {
                pool.setStatus("PAUSED");
                pool.setUpdatedAt(now);
                voucherPoolMapper.updateById(pool);
            }
        }
    }

    private String categoryIdForBrand(Long brandId) {
        ProductBrandEntity brand = productBrandMapper.selectById(brandId);
        return brand == null || brand.getCategoryId() == null ? null : String.valueOf(brand.getCategoryId());
    }

    private ProductSpecEntity lockSpec(Long id) {
        return productSpecMapper.selectOne(new LambdaQueryWrapper<ProductSpecEntity>()
                .eq(ProductSpecEntity::getId, id)
                .last("FOR UPDATE"));
    }

    private CategoryEntity lockCategory(Long id) {
        return categoryMapper.selectOne(new LambdaQueryWrapper<CategoryEntity>()
                .eq(CategoryEntity::getId, id).last("FOR UPDATE"));
    }

    private static void rejectDefaultBrandEdit(ProductBrandEntity brand) {
        if (Integer.valueOf(1).equals(brand.getCategoryDefault())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "默认商品组由分类维护");
        }
    }

    // Caller owns the category row lock (or just inserted the category).
    private ProductBrandEntity ensureDefaultBrand(CategoryEntity category) {
        ProductBrandEntity brand = productBrandMapper.selectOne(new LambdaQueryWrapper<ProductBrandEntity>()
                .eq(ProductBrandEntity::getCategoryId, category.getId())
                .eq(ProductBrandEntity::getCategoryDefault, 1).last("FOR UPDATE"));
        String status = "ACTIVE".equals(category.getStatus()) ? "ON_SALE" : "OFFLINE";
        if (brand != null && Objects.equals(category.getName(), brand.getName())
                && Objects.equals(category.getIconUrl(), brand.getLogoUrl())
                && Objects.equals(category.getSortOrder(), brand.getSortOrder())
                && status.equals(brand.getStatus())) {
            return brand;
        }
        if (brand == null) {
            brand = new ProductBrandEntity();
            brand.setCategoryId(category.getId());
            brand.setCategoryDefault(1);
            brand.setDescription("");
            brand.setCreatedAt(Instant.now());
        }
        brand.setName(category.getName());
        brand.setLogoUrl(category.getIconUrl());
        brand.setSortOrder(category.getSortOrder());
        brand.setStatus(status);
        brand.setUpdatedAt(Instant.now());
        if (brand.getId() == null) productBrandMapper.insert(brand);
        else productBrandMapper.updateById(brand);
        return brand;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private Long resolveBrandId(SpecCommand cmd) {
        if (present(cmd.brandId()) || present(cmd.productId())) {
            Long id = present(cmd.brandId()) ? parseId(cmd.brandId(), "brandId") : parseId(cmd.productId(), "productId");
            ProductBrandEntity brand = productBrandMapper.selectById(id);
            if (brand == null || (present(cmd.productId()) && !id.equals(parseId(cmd.productId(), "productId")))
                    || (present(cmd.categoryId()) && !brand.getCategoryId().equals(parseId(cmd.categoryId(), "categoryId")))) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "商品组不存在或分类不匹配");
            }
            return id;
        }
        CategoryEntity category = lockCategory(parseId(cmd.categoryId(), "categoryId"));
        if (category == null) throw new BusinessException(ErrorCode.INVALID_PARAM, "关联分类不存在");
        return ensureDefaultBrand(category).getId();
    }

    private FulfillmentMethodEntity resolveMethod(InlineFulfillmentCommand item) {
        FulfillmentType type = item.fulfillmentType();
        if (type == null && !present(item.templateId())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "请选择发货方式");
        }
        var method = present(item.templateId())
                ? fulfillmentMethodMapper.selectById(parseId(item.templateId(), "templateId"))
                : fulfillmentMethodMapper.selectOne(new LambdaQueryWrapper<FulfillmentMethodEntity>()
                        .eq(FulfillmentMethodEntity::getBuiltinCode, type.name()));
        if (method == null) throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "发货方式不存在");
        if (type != null && !type.methodType.equals(method.getType())) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "模板和发货类型不匹配");
        }
        return method;
    }

    private void applyInlineFulfillment(Long specId, List<InlineFulfillmentCommand> items) {
        if (items == null) return;
        Set<Long> seen = new HashSet<>();
        specFulfillmentMethodMapper.delete(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                .eq(SpecFulfillmentMethodEntity::getSpecId, specId));
        for (var cmd : items) {
            if (cmd == null) throw new BusinessException(ErrorCode.INVALID_PARAM, "发货配置不能为空");
            var method = resolveMethod(cmd);
            if (!seen.add(method.getId())) throw new BusinessException(ErrorCode.INVALID_PARAM, "发货方式重复");
            if ((cmd.dailyLimit() != null && cmd.dailyLimit() < 0)
                    || (cmd.totalLimit() != null && cmd.totalLimit() < 0)
                    || (!"MANUAL".equals(method.getType()) && (cmd.dailyLimit() != null || cmd.totalLimit() != null))) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "人工额度非法");
            }
            if (cmd.description() != null && cmd.description().length() > 500) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "发货说明超过 500 字");
            }
            Long upChannelId = null;
            String upSkuId = null;
            String upProductId = null;
            BigDecimal maxCostPrice = null;
            if ("UPSTREAM_API".equals(method.getType()) || "VOUCHER".equals(method.getType())) {
                boolean hasChannel = present(cmd.upstreamChannelId());
                boolean hasSku = present(cmd.upstreamSkuId());
                if (hasChannel != hasSku) {
                    throw new BusinessException(ErrorCode.INVALID_PARAM, "上游渠道与 SKU 必须成对配置");
                }
                if (present(cmd.upstreamChannelId())) {
                    upChannelId = parseId(cmd.upstreamChannelId(), "upstreamChannelId");
                    if (upstreamChannelMapper.selectById(upChannelId) == null) {
                        throw new BusinessException(ErrorCode.INVALID_PARAM, "绑定的上游渠道不存在");
                    }
                }
                upSkuId = present(cmd.upstreamSkuId()) ? cmd.upstreamSkuId().trim() : null;
                upProductId = present(cmd.upstreamProductId()) ? cmd.upstreamProductId().trim() : null;
                if (upChannelId != null && upSkuId != null && upProductId == null) {
                    UpstreamSkuCacheEntity cached = upstreamSkuCacheMapper.selectOne(
                            new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                                    .eq(UpstreamSkuCacheEntity::getChannelId, upChannelId)
                                    .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, upSkuId)
                                    .last("LIMIT 1"));
                    if (cached != null) {
                        upProductId = cached.getUpstreamProductId();
                    }
                }
                if (cmd.maxCostPrice() != null) {
                    if (cmd.maxCostPrice().compareTo(BigDecimal.ZERO) <= 0) {
                        throw new BusinessException(ErrorCode.INVALID_PARAM, "最高允许进货价必须大于 0");
                    }
                    maxCostPrice = cmd.maxCostPrice().setScale(2, RoundingMode.HALF_UP);
                }
            }
            var row = new SpecFulfillmentMethodEntity();
            row.setSpecId(specId);
            row.setMethodId(method.getId());
            row.setDescriptionOverride(cmd.description());
            row.setFieldsOverride(cmd.requiredFieldsJson() == null ? null : validateFields(cmd.requiredFieldsJson()));
            row.setDailyLimit(cmd.dailyLimit());
            row.setTotalLimit(cmd.totalLimit());
            boolean hybrid = "VOUCHER".equals(method.getType()) && upChannelId != null && present(upSkuId);
            row.setAllowBackorder("VOUCHER".equals(method.getType()) && !hybrid && Boolean.TRUE.equals(cmd.allowBackorder()) ? 1 : 0);
            row.setUpstreamChannelId(upChannelId);
            row.setUpstreamSkuId(upSkuId);
            row.setUpstreamProductId(upProductId);
            row.setMaxCostPrice(maxCostPrice);
            row.setPriceDeltaOverride(cmd.priceDeltaOverride() == null ? null
                    : cmd.priceDeltaOverride().setScale(2, RoundingMode.HALF_UP));
            row.setManualStockMode(normalizeEnum(cmd.manualStockMode(), VALID_MANUAL_STOCK_MODES, "UNLIMITED", "人工额度模式非法"));
            row.setManualStockQty(cmd.manualStockQty() == null ? 0 : Math.max(0, cmd.manualStockQty()));
            row.setIsActive(Boolean.FALSE.equals(cmd.active()) ? 0 : 1);
            row.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
            specFulfillmentMethodMapper.insert(row);
            if (hybrid) {
                VoucherPoolEntity existingPool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                        .eq(VoucherPoolEntity::getSpecId, specId).last("LIMIT 1"));
                if (existingPool == null) {
                    ProductSpecEntity specEntity = productSpecMapper.selectById(specId);
                    Instant now = Instant.now();
                    VoucherPoolEntity pool = new VoucherPoolEntity();
                    pool.setSpecId(specId);
                    pool.setName((specEntity == null ? "商品" : specEntity.getName()) + " 卡密池");
                    pool.setLowStockThreshold(5);
                    pool.setStatus("ACTIVE");
                    pool.setCreatedAt(now);
                    pool.setUpdatedAt(now);
                    voucherPoolMapper.insert(pool);
                }
            }
        }
    }

    private void ensureInlineAutoCardPool(ProductSpecEntity spec, List<InlineFulfillmentCommand> items) {
        if (items == null || items.stream().noneMatch(item -> item != null
                && item.active() != Boolean.FALSE
                && (item.fulfillmentType() == FulfillmentType.AUTO_CARD
                    || (present(item.templateId()) && isVoucherTemplate(item.templateId()))))) {
            return;
        }
        VoucherPoolEntity existing = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, spec.getId()).last("LIMIT 1 FOR UPDATE"));
        if (existing != null) return;
        VoucherPoolEntity pool = new VoucherPoolEntity();
        pool.setSpecId(spec.getId());
        pool.setName(spec.getName() + " 卡密池");
        pool.setLowStockThreshold(5);
        pool.setStatus("ACTIVE");
        pool.setCreatedAt(Instant.now());
        pool.setUpdatedAt(pool.getCreatedAt());
        voucherPoolMapper.insert(pool);
    }

    private boolean isVoucherTemplate(String templateId) {
        try {
            FulfillmentMethodEntity method = fulfillmentMethodMapper.selectById(parseId(templateId, "templateId"));
            return method != null && "VOUCHER".equals(method.getType());
        } catch (BusinessException ex) {
            return false;
        }
    }

    private static String validateFields(String raw) {
        String json = normalizeJsonArray(raw);
        try {
            var fields = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(json);
            Set<String> keys = new HashSet<>();
            for (var field : fields) {
                String key = field.path("key").textValue();
                if (!present(key) || !key.equals(key.trim()) || !keys.add(key)
                        || (field.has("secret") && !field.get("secret").isBoolean())
                        || (field.has("required") && !field.get("required").isBoolean())) {
                    throw new BusinessException(ErrorCode.INVALID_PARAM, "表单字段名或布尔标记非法");
                }
            }
            return json;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "表单 JSON 非法");
        }
    }

    private FulfillmentMethodVO toFulfillmentMethodVO(FulfillmentMethodEntity e) {
        return new FulfillmentMethodVO(
                String.valueOf(e.getId()),
                e.getName(),
                e.getType(),
                nullToEmpty(e.getDescription()),
                formatMoney(e.getPriceDelta()),
                e.getRequiredFieldsJson() == null ? "[]" : e.getRequiredFieldsJson(),
                e.getIsActive() != null && e.getIsActive() == 1,
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getCreatedAt(),
                e.getUpdatedAt());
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

    private static String normalizeEnum(String raw, Set<String> allowed, String fallback, String errMsg) {
        if (raw == null || raw.isBlank()) {
            if (fallback != null) {
                return fallback;
            }
            throw new BusinessException(ErrorCode.INVALID_PARAM, errMsg);
        }
        String upper = raw.trim().toUpperCase();
        if (!allowed.contains(upper)) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, errMsg);
        }
        return upper;
    }

    private static String normalizeJsonArray(String raw) {
        if (raw == null || raw.isBlank()) {
            return "[]";
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "requiredFieldsJson 必须为 JSON 数组");
        }
        return trimmed;
    }

    private static String formatMoney(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
