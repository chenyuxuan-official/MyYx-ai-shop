package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

    private static final Set<String> VALID_CATEGORY_STATUS = Set.of("ACTIVE", "OFFLINE");
    private static final Set<String> VALID_PRODUCT_STATUS = Set.of("DRAFT", "ON_SALE", "OFFLINE");
    private static final Set<String> VALID_FULFILLMENT_TYPES = Set.of("VOUCHER", "MANUAL");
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

    public record SpecFulfillmentBindingVO(
            String methodId,
            String methodName,
            String methodType,
            String defaultPriceDelta,
            String priceDeltaOverride,
            String manualStockMode,
            int manualStockQty,
            boolean active,
            int sortOrder) {}

    public record SpecFulfillmentBindingCommand(
            String methodId,
            BigDecimal priceDeltaOverride,
            String manualStockMode,
            Integer manualStockQty,
            Boolean active,
            Integer sortOrder) {}

    public record SpecSummaryVO(
            String id,
            String brandId,
            String name,
            String description,
            String price,
            String costPrice,
            String upstreamCode,
            boolean mustReadAck,
            String redeemUrl,
            String demoVideoUrl,
            String status,
            int sortOrder,
            Instant createdAt,
            Instant updatedAt) {}

    public record SpecDetailVO(
            String id,
            String brandId,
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
            int sortOrder,
            List<SpecFulfillmentBindingVO> fulfillmentMethods,
            List<String> paymentMethodIds,
            Instant createdAt,
            Instant updatedAt) {}

    public record SpecCommand(
            String brandId,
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
            Integer sortOrder) {}

    private final CategoryMapper categoryMapper;
    private final ProductBrandMapper productBrandMapper;
    private final ProductSpecMapper productSpecMapper;
    private final FulfillmentMethodMapper fulfillmentMethodMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final PaymentMethodMapper paymentMethodMapper;
    private final SpecPaymentMethodMapper specPaymentMethodMapper;
    private final VoucherPoolMapper voucherPoolMapper;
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
            AdminAuditService auditService) {
        this.categoryMapper = categoryMapper;
        this.productBrandMapper = productBrandMapper;
        this.productSpecMapper = productSpecMapper;
        this.fulfillmentMethodMapper = fulfillmentMethodMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.paymentMethodMapper = paymentMethodMapper;
        this.specPaymentMethodMapper = specPaymentMethodMapper;
        this.voucherPoolMapper = voucherPoolMapper;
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
        auditService.record(adminId, "CATEGORY_CREATE", "CATEGORY", String.valueOf(e.getId()), Map.of("name", e.getName()), ip);
        return toAdminCategoryVO(e);
    }

    @Transactional
    public AdminCategoryVO updateCategory(Long id, CategoryCommand cmd, Long adminId, String ip) {
        CategoryEntity e = categoryMapper.selectById(id);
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
        auditService.record(adminId, "CATEGORY_UPDATE", "CATEGORY", String.valueOf(id), Map.of("name", e.getName(), "status", e.getStatus()), ip);
        return toAdminCategoryVO(e);
    }

    @Transactional
    public void deleteCategory(Long id, Long adminId, String ip) {
        CategoryEntity e = categoryMapper.selectById(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "分类不存在");
        }
        e.setStatus("OFFLINE");
        e.setUpdatedAt(Instant.now());
        categoryMapper.updateById(e);
        auditService.record(adminId, "CATEGORY_OFFLINE", "CATEGORY", String.valueOf(id), Map.of("name", e.getName()), ip);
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
        e.setStatus("OFFLINE");
        e.setUpdatedAt(Instant.now());
        productBrandMapper.updateById(e);
        auditService.record(adminId, "BRAND_OFFLINE", "PRODUCT_BRAND", String.valueOf(id), Map.of("name", e.getName()), ip);
    }

    // ==================== Spec ====================

    public List<SpecSummaryVO> listSpecs(String brandId) {
        LambdaQueryWrapper<ProductSpecEntity> query = new LambdaQueryWrapper<ProductSpecEntity>()
                .orderByAsc(ProductSpecEntity::getSortOrder)
                .orderByAsc(ProductSpecEntity::getId);
        if (brandId != null && !brandId.isBlank()) {
            query.eq(ProductSpecEntity::getBrandId, parseId(brandId, "brandId"));
        }
        return productSpecMapper.selectList(query).stream().map(this::toSpecSummaryVO).toList();
    }

    public SpecDetailVO getSpecDetail(Long id) {
        ProductSpecEntity spec = productSpecMapper.selectById(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        List<SpecFulfillmentMethodEntity> bindings = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, id)
                        .orderByAsc(SpecFulfillmentMethodEntity::getSortOrder)
                        .orderByAsc(SpecFulfillmentMethodEntity::getMethodId));
        Map<Long, FulfillmentMethodEntity> methodMap = fulfillmentMethodMapper.selectList(null).stream()
                .collect(Collectors.toMap(FulfillmentMethodEntity::getId, Function.identity()));

        List<SpecFulfillmentBindingVO> fmList = bindings.stream().map(b -> {
            FulfillmentMethodEntity fm = methodMap.get(b.getMethodId());
            return new SpecFulfillmentBindingVO(
                    String.valueOf(b.getMethodId()),
                    fm == null ? "" : fm.getName(),
                    fm == null ? "" : fm.getType(),
                    fm == null ? "0.00" : formatMoney(fm.getPriceDelta()),
                    b.getPriceDeltaOverride() == null ? null : formatMoney(b.getPriceDeltaOverride()),
                    b.getManualStockMode(),
                    b.getManualStockQty() == null ? 0 : b.getManualStockQty(),
                    b.getIsActive() != null && b.getIsActive() == 1,
                    b.getSortOrder() == null ? 0 : b.getSortOrder());
        }).toList();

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
                spec.getSortOrder() == null ? 0 : spec.getSortOrder(),
                fmList,
                pmIds,
                spec.getCreatedAt(),
                spec.getUpdatedAt());
    }

    @Transactional
    public SpecDetailVO createSpec(SpecCommand cmd, Long adminId, String ip) {
        if (cmd == null || cmd.name() == null || cmd.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "规格名称不能为空");
        }
        if (cmd.price() == null || cmd.price().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "规格售价必须大于 0");
        }
        Long brandId = parseId(cmd.brandId(), "brandId");
        if (productBrandMapper.selectById(brandId) == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "关联品牌不存在");
        }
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
        auditService.record(adminId, "SPEC_CREATE", "PRODUCT_SPEC", String.valueOf(e.getId()), Map.of("name", e.getName(), "price", formatMoney(e.getPrice())), ip);
        return getSpecDetail(e.getId());
    }

    @Transactional
    public SpecDetailVO updateSpec(Long id, SpecCommand cmd, Long adminId, String ip) {
        ProductSpecEntity e = productSpecMapper.selectById(id);
        if (e == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        if (cmd.brandId() != null && !cmd.brandId().isBlank()) {
            Long brandId = parseId(cmd.brandId(), "brandId");
            if (productBrandMapper.selectById(brandId) == null) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "关联品牌不存在");
            }
            e.setBrandId(brandId);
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
        auditService.record(adminId, "SPEC_UPDATE", "PRODUCT_SPEC", String.valueOf(id), Map.of("name", e.getName(), "price", formatMoney(e.getPrice())), ip);
        return getSpecDetail(id);
    }

    @Transactional
    public SpecDetailVO publishSpec(Long id, Long adminId, String ip) {
        ProductSpecEntity spec = productSpecMapper.selectById(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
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

    @Transactional
    public SpecDetailVO offlineSpec(Long id, Long adminId, String ip) {
        ProductSpecEntity spec = productSpecMapper.selectById(id);
        if (spec == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        spec.setStatus("OFFLINE");
        spec.setUpdatedAt(Instant.now());
        productSpecMapper.updateById(spec);
        auditService.record(adminId, "SPEC_OFFLINE", "PRODUCT_SPEC", String.valueOf(id), Map.of("status", "OFFLINE"), ip);
        return getSpecDetail(id);
    }

    @Transactional
    public SpecDetailVO updateSpecFulfillmentMethods(
            Long specId, List<SpecFulfillmentBindingCommand> bindings, Long adminId, String ip) {
        if (productSpecMapper.selectById(specId) == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
        specFulfillmentMethodMapper.delete(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                .eq(SpecFulfillmentMethodEntity::getSpecId, specId));
        if (bindings != null) {
            for (SpecFulfillmentBindingCommand cmd : bindings) {
                Long methodId = parseId(cmd.methodId(), "methodId");
                if (fulfillmentMethodMapper.selectById(methodId) == null) {
                    throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "发货方式不存在: " + methodId);
                }
                SpecFulfillmentMethodEntity row = new SpecFulfillmentMethodEntity();
                row.setSpecId(specId);
                row.setMethodId(methodId);
                row.setPriceDeltaOverride(cmd.priceDeltaOverride() == null
                        ? null
                        : cmd.priceDeltaOverride().setScale(2, RoundingMode.HALF_UP));
                row.setManualStockMode(normalizeEnum(
                        cmd.manualStockMode(), VALID_MANUAL_STOCK_MODES, "UNLIMITED", "人工额度模式非法"));
                row.setManualStockQty(cmd.manualStockQty() == null ? 0 : Math.max(0, cmd.manualStockQty()));
                row.setIsActive(Boolean.FALSE.equals(cmd.active()) ? 0 : 1);
                row.setSortOrder(cmd.sortOrder() == null ? 0 : cmd.sortOrder());
                specFulfillmentMethodMapper.insert(row);
            }
        }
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
        if (productSpecMapper.selectById(specId) == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品规格不存在");
        }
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

    private SpecSummaryVO toSpecSummaryVO(ProductSpecEntity e) {
        return new SpecSummaryVO(
                String.valueOf(e.getId()),
                String.valueOf(e.getBrandId()),
                e.getName(),
                nullToEmpty(e.getDescription()),
                formatMoney(e.getPrice()),
                formatMoney(e.getCostPrice()),
                nullToEmpty(e.getUpstreamCode()),
                e.getMustReadAck() != null && e.getMustReadAck() == 1,
                nullToEmpty(e.getRedeemUrl()),
                nullToEmpty(e.getDemoVideoUrl()),
                e.getStatus(),
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getCreatedAt(),
                e.getUpdatedAt());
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
