package cn.mayouye.shop.core.catalog;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamSkuCacheEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamSkuCacheMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 顾客端商品目录服务（真实 MyBatis-Plus MySQL 8 查询，严禁暴露卡密底数、成本价、上游编码与渠道密钥）。
 */
@Service
public class CatalogService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final CategoryMapper categoryMapper;
    private final ProductBrandMapper productBrandMapper;
    private final ProductSpecMapper productSpecMapper;
    private final FulfillmentMethodMapper fulfillmentMethodMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final PaymentMethodMapper paymentMethodMapper;
    private final SpecPaymentMethodMapper specPaymentMethodMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final UpstreamChannelMapper upstreamChannelMapper;
    private final UpstreamSkuCacheMapper upstreamSkuCacheMapper;

    public CatalogService(
            CategoryMapper categoryMapper,
            ProductBrandMapper productBrandMapper,
            ProductSpecMapper productSpecMapper,
            FulfillmentMethodMapper fulfillmentMethodMapper,
            SpecFulfillmentMethodMapper specFulfillmentMethodMapper,
            PaymentMethodMapper paymentMethodMapper,
            SpecPaymentMethodMapper specPaymentMethodMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            UpstreamChannelMapper upstreamChannelMapper,
            UpstreamSkuCacheMapper upstreamSkuCacheMapper) {
        this.categoryMapper = categoryMapper;
        this.productBrandMapper = productBrandMapper;
        this.productSpecMapper = productSpecMapper;
        this.fulfillmentMethodMapper = fulfillmentMethodMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.paymentMethodMapper = paymentMethodMapper;
        this.specPaymentMethodMapper = specPaymentMethodMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.upstreamChannelMapper = upstreamChannelMapper;
        this.upstreamSkuCacheMapper = upstreamSkuCacheMapper;
    }

    public List<CategoryVO> listActiveCategories() {
        List<CategoryEntity> entities = categoryMapper.selectList(new LambdaQueryWrapper<CategoryEntity>()
                .eq(CategoryEntity::getStatus, "ACTIVE")
                .orderByAsc(CategoryEntity::getSortOrder, CategoryEntity::getId));
        return entities.stream()
                .map(c -> new CategoryVO(
                        String.valueOf(c.getId()),
                        c.getName(),
                        c.getIconUrl() == null ? "" : c.getIconUrl(),
                        c.getSortOrder() == null ? 0 : c.getSortOrder(),
                        c.getStatus()))
                .toList();
    }

    public List<ProductBrandVO> listOnSaleProducts(String categoryId, Boolean featured) {
        LambdaQueryWrapper<ProductBrandEntity> wrapper = new LambdaQueryWrapper<ProductBrandEntity>()
                .eq(ProductBrandEntity::getStatus, "ON_SALE")
                .orderByAsc(ProductBrandEntity::getSortOrder, ProductBrandEntity::getId);
        if (categoryId != null && !categoryId.isBlank()) {
            try {
                wrapper.eq(ProductBrandEntity::getCategoryId, Long.parseLong(categoryId.trim()));
            } catch (NumberFormatException ex) {
                return List.of();
            }
        }
        if (featured != null) {
            wrapper.eq(ProductBrandEntity::getIsFeatured, featured ? 1 : 0);
        }

        List<ProductBrandEntity> brands = productBrandMapper.selectList(wrapper);
        List<ProductBrandVO> result = new ArrayList<>();
        for (ProductBrandEntity brand : brands) {
            ProductBrandVO vo = toOnSaleBrandVO(brand);
            if (vo != null) {
                result.add(vo);
            }
        }
        return result;
    }

    public ProductBrandVO getOnSaleBrand(String brandId) {
        long id = parsePositiveId(brandId, "brandId");
        ProductBrandEntity brand = productBrandMapper.selectById(id);
        if (brand == null || !"ON_SALE".equals(brand.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        CategoryEntity category = categoryMapper.selectById(brand.getCategoryId());
        if (category == null || !"ACTIVE".equals(category.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        ProductBrandVO vo = toOnSaleBrandVO(brand);
        if (vo == null) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        return vo;
    }

    public SpecOptionsVO getSpecOptions(String specId) {
        long id = parsePositiveId(specId, "specId");
        ProductSpecEntity spec = productSpecMapper.selectById(id);
        if (spec == null || !"ON_SALE".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        ProductBrandEntity brand = productBrandMapper.selectById(spec.getBrandId());
        if (brand == null || !"ON_SALE".equals(brand.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        CategoryEntity category = categoryMapper.selectById(brand.getCategoryId());
        if (category == null || !"ACTIVE".equals(category.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }

        List<SpecFulfillmentMethodEntity> sfmList = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, id)
                        .eq(SpecFulfillmentMethodEntity::getIsActive, 1)
                        .orderByAsc(SpecFulfillmentMethodEntity::getSortOrder));

        List<SpecOptionsVO.FulfillmentOptionVO> fulfillmentOptions = new ArrayList<>();
        for (SpecFulfillmentMethodEntity sfm : sfmList) {
            FulfillmentMethodEntity fm = fulfillmentMethodMapper.selectById(sfm.getMethodId());
            if (fm == null || !Integer.valueOf(1).equals(fm.getIsActive())) {
                continue;
            }
            BigDecimal delta = sfm.getPriceDeltaOverride() != null
                    ? sfm.getPriceDeltaOverride()
                    : (fm.getPriceDelta() == null ? BigDecimal.ZERO : fm.getPriceDelta());
            BigDecimal effectivePrice = spec.getPrice().add(delta);

            String stockStatus;
            boolean available;
            Integer manualRemaining = null;
            if ("VOUCHER".equals(fm.getType())) {
                stockStatus = resolveVoucherStockStatus(spec.getId(), sfm);
                if (isHybrid(sfm)) {
                    String upstream = resolveUpstreamStockStatus(sfm);
                    if ("OUT_OF_STOCK".equals(stockStatus) || "BACKORDER".equals(stockStatus)) {
                        stockStatus = upstream;
                    } else if ("IN_STOCK".equals(upstream)) {
                        stockStatus = "IN_STOCK";
                    }
                    available = !"OUT_OF_STOCK".equals(stockStatus)
                            || localAvailable(spec.getId()) > 0;
                } else {
                    available = !"OUT_OF_STOCK".equals(stockStatus);
                }
            } else if ("UPSTREAM_API".equals(fm.getType())) {
                stockStatus = resolveUpstreamStockStatus(sfm);
                available = !"OUT_OF_STOCK".equals(stockStatus);
            } else {
                manualRemaining = specFulfillmentMethodMapper.remaining(sfm);
                if (manualRemaining != null) {
                    int qty = manualRemaining;
                    available = qty > 0;
                    stockStatus = qty <= 0 ? "OUT_OF_STOCK" : (qty <= 5 ? "LOW_STOCK" : "IN_STOCK");
                } else {
                    available = true;
                    stockStatus = "IN_STOCK";
                }
            }

            fulfillmentOptions.add(new SpecOptionsVO.FulfillmentOptionVO(
                    String.valueOf(fm.getId()),
                    fm.getName(),
                    fm.getType(),
                    sfm.descriptionFor(fm),
                    formatMoney(delta),
                    formatMoney(effectivePrice),
                    available,
                    stockStatus,
                    manualRemaining,
                    "VOUCHER".equals(fm.getType()) && Integer.valueOf(1).equals(sfm.getAllowBackorder()),
                    parseRequiredFields(sfm.fieldsFor(fm))));
        }

        List<SpecPaymentMethodEntity> spmList = specPaymentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                        .eq(SpecPaymentMethodEntity::getSpecId, id)
                        .eq(SpecPaymentMethodEntity::getIsActive, 1)
                        .orderByAsc(SpecPaymentMethodEntity::getSortOrder));

        List<SpecOptionsVO.PaymentOptionVO> paymentOptions = new ArrayList<>();
        for (SpecPaymentMethodEntity spm : spmList) {
            PaymentMethodEntity pm = paymentMethodMapper.selectById(spm.getPaymentMethodId());
            if (pm == null || !Integer.valueOf(1).equals(pm.getIsActive())) {
                continue;
            }
            paymentOptions.add(new SpecOptionsVO.PaymentOptionVO(
                    String.valueOf(pm.getId()),
                    pm.getName(),
                    pm.getChannelType(),
                    pm.getSubChannel() == null ? "" : pm.getSubChannel(),
                    pm.getDescription() == null ? "" : pm.getDescription(),
                    null));
        }

        return new SpecOptionsVO(
                String.valueOf(spec.getId()),
                String.valueOf(brand.getId()),
                brand.getName() == null ? "" : brand.getName(),
                spec.getName() == null ? "" : spec.getName(),
                spec.getDescription() == null ? "" : spec.getDescription(),
                spec.getIntro() == null ? "" : spec.getIntro(),
                spec.getDemoVideoUrl() == null ? "" : spec.getDemoVideoUrl(),
                formatMoney(spec.getPrice()),
                Integer.valueOf(1).equals(spec.getMustReadAck()),
                spec.getMustRead() == null ? "" : spec.getMustRead(),
                fulfillmentOptions,
                paymentOptions);
    }

    private ProductBrandVO toOnSaleBrandVO(ProductBrandEntity brand) {
        CategoryEntity category = categoryMapper.selectById(brand.getCategoryId());
        if (category == null || !"ACTIVE".equals(category.getStatus())) {
            return null;
        }
        List<ProductSpecEntity> specs = productSpecMapper.selectList(new LambdaQueryWrapper<ProductSpecEntity>()
                .eq(ProductSpecEntity::getBrandId, brand.getId())
                .eq(ProductSpecEntity::getStatus, "ON_SALE")
                .orderByAsc(ProductSpecEntity::getSortOrder, ProductSpecEntity::getId));
        if (specs.isEmpty()) {
            return null;
        }
        BigDecimal minPrice = specs.stream()
                .map(ProductSpecEntity::getPrice)
                .min(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);

        List<ProductBrandVO.ProductSpecSummaryVO> specVos = specs.stream()
                .map(s -> new ProductBrandVO.ProductSpecSummaryVO(
                        String.valueOf(s.getId()),
                        s.getName(),
                        s.getDescription() == null ? "" : s.getDescription(),
                        s.getIntro() == null ? "" : s.getIntro(),
                        formatMoney(s.getPrice()),
                        resolveSpecStockStatus(s.getId()),
                        s.getStatus(),
                        s.getDemoVideoUrl() == null ? "" : s.getDemoVideoUrl(),
                        resolveActiveFulfillmentTypes(s.getId())))
                .toList();

        return new ProductBrandVO(
                String.valueOf(brand.getId()),
                String.valueOf(brand.getCategoryId()),
                brand.getName(),
                brand.getSubtitle() == null ? "" : brand.getSubtitle(),
                brand.getDescription() == null ? "" : brand.getDescription(),
                brand.getLogoUrl() == null ? "" : brand.getLogoUrl(),
                brand.getCoverUrl() == null ? "" : brand.getCoverUrl(),
                Integer.valueOf(1).equals(brand.getIsFeatured()),
                formatMoney(minPrice),
                "CNY",
                specVos);
    }

    private List<String> resolveActiveFulfillmentTypes(Long specId) {
        List<SpecFulfillmentMethodEntity> bindings = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                        .eq(SpecFulfillmentMethodEntity::getIsActive, 1)
                        .orderByAsc(SpecFulfillmentMethodEntity::getSortOrder));
        List<String> types = new ArrayList<>();
        for (SpecFulfillmentMethodEntity b : bindings) {
            FulfillmentMethodEntity fm = fulfillmentMethodMapper.selectById(b.getMethodId());
            if (fm != null && Integer.valueOf(1).equals(fm.getIsActive()) && fm.getType() != null) {
                if (!types.contains(fm.getType())) {
                    types.add(fm.getType());
                }
            }
        }
        return types;
    }

    private String resolveSpecStockStatus(Long specId) {
        List<SpecFulfillmentMethodEntity> bindings = specFulfillmentMethodMapper.selectList(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                        .eq(SpecFulfillmentMethodEntity::getIsActive, 1));
        String best = "OUT_OF_STOCK";
        for (SpecFulfillmentMethodEntity b : bindings) {
            FulfillmentMethodEntity fm = fulfillmentMethodMapper.selectById(b.getMethodId());
            if (fm == null || !Integer.valueOf(1).equals(fm.getIsActive())) continue;
            String status = "OUT_OF_STOCK";
            if ("VOUCHER".equals(fm.getType())) {
                status = resolveVoucherStockStatus(specId, b);
                if (isHybrid(b)) {
                    String upstream = resolveUpstreamStockStatus(b);
                    if ("OUT_OF_STOCK".equals(status) || "BACKORDER".equals(status)) status = upstream;
                    if (localAvailable(specId) > 0) status = "IN_STOCK".equals(status) ? status : "LOW_STOCK";
                }
            } else if ("UPSTREAM_API".equals(fm.getType())) {
                status = resolveUpstreamStockStatus(b);
            } else if ("MANUAL".equals(fm.getType())) {
                Integer qty = specFulfillmentMethodMapper.remaining(b);
                status = qty == null ? "IN_STOCK" : (qty > 0 ? (qty <= 5 ? "LOW_STOCK" : "IN_STOCK") : "OUT_OF_STOCK");
            }
            if (stockRank(status) > stockRank(best)) best = status;
        }
        return best;
    }

    private static int stockRank(String status) {
        return switch (status) {
            case "IN_STOCK" -> 4;
            case "LOW_STOCK" -> 3;
            case "BACKORDER" -> 2;
            default -> 1;
        };
    }

    private String resolveVoucherStockStatus(Long specId, SpecFulfillmentMethodEntity binding) {
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, specId)
                .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (pool == null) {
            return "OUT_OF_STOCK";
        }
        long available = voucherCodeMapper.countAvailableByPoolId(pool.getId());
        if (available <= 0) {
            return Integer.valueOf(1).equals(binding.getAllowBackorder()) ? "BACKORDER" : "OUT_OF_STOCK";
        }
        int threshold = pool.getLowStockThreshold() == null ? 5 : pool.getLowStockThreshold();
        return available <= threshold ? "LOW_STOCK" : "IN_STOCK";
    }

    private boolean isHybrid(SpecFulfillmentMethodEntity binding) {
        return binding != null && binding.getUpstreamChannelId() != null
                && binding.getUpstreamSkuId() != null && !binding.getUpstreamSkuId().isBlank();
    }

    private long localAvailable(Long specId) {
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, specId)
                .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        return pool == null ? 0L : voucherCodeMapper.countAvailableByPoolId(pool.getId());
    }

    private String resolveUpstreamStockStatus(SpecFulfillmentMethodEntity binding) {
        if (binding == null || binding.getUpstreamChannelId() == null
                || binding.getUpstreamSkuId() == null || binding.getUpstreamSkuId().isBlank()) {
            return "OUT_OF_STOCK";
        }
        UpstreamChannelEntity channel = upstreamChannelMapper.selectById(binding.getUpstreamChannelId());
        if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) {
            return "OUT_OF_STOCK";
        }
        UpstreamSkuCacheEntity sku = upstreamSkuCacheMapper.selectOne(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, binding.getUpstreamChannelId())
                .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, binding.getUpstreamSkuId())
                .last("LIMIT 1"));
        if (sku == null || !Integer.valueOf(1).equals(sku.getIsAvailable())
                || "OUT_OF_STOCK".equalsIgnoreCase(sku.getStockStatus())) {
            return "OUT_OF_STOCK";
        }
        return "LOW_STOCK".equalsIgnoreCase(sku.getStockStatus()) ? "LOW_STOCK" : "IN_STOCK";
    }

    private List<SpecOptionsVO.RequiredFieldVO> parseRequiredFields(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(json);
            if (!root.isArray()) {
                return List.of();
            }
            List<SpecOptionsVO.RequiredFieldVO> fields = new ArrayList<>();
            for (JsonNode item : root) {
                fields.add(new SpecOptionsVO.RequiredFieldVO(
                        item.path("key").asText(""),
                        item.path("label").asText(""),
                        item.path("required").asBoolean(false),
                        item.path("secret").asBoolean(false),
                        item.path("placeholder").asText("")));
            }
            return fields;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static long parsePositiveId(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 不能为空");
        }
        try {
            long val = Long.parseLong(raw.trim());
            if (val <= 0) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 非法");
            }
            return val;
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 非法");
        }
    }

    private static String formatMoney(BigDecimal amount) {
        return amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
