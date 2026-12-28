package cn.mayouye.shop.core.catalog;

import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 顾客端商品目录服务（真实 MyBatis-Plus MySQL 8 查询，严禁暴露卡密底数与成本价）。
 */
@Service
public class CatalogService {

    private final CategoryMapper categoryMapper;
    private final ProductBrandMapper productBrandMapper;
    private final ProductSpecMapper productSpecMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;

    public CatalogService(
            CategoryMapper categoryMapper,
            ProductBrandMapper productBrandMapper,
            ProductSpecMapper productSpecMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper) {
        this.categoryMapper = categoryMapper;
        this.productBrandMapper = productBrandMapper;
        this.productSpecMapper = productSpecMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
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
            List<ProductSpecEntity> specs = productSpecMapper.selectList(new LambdaQueryWrapper<ProductSpecEntity>()
                    .eq(ProductSpecEntity::getBrandId, brand.getId())
                    .eq(ProductSpecEntity::getStatus, "ON_SALE")
                    .orderByAsc(ProductSpecEntity::getSortOrder, ProductSpecEntity::getId));
            if (specs.isEmpty()) {
                continue;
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
                            s.getPrice().setScale(2, RoundingMode.HALF_UP).toPlainString(),
                            resolveSpecStockStatus(s.getId()),
                            s.getStatus()))
                    .toList();

            result.add(new ProductBrandVO(
                    String.valueOf(brand.getId()),
                    String.valueOf(brand.getCategoryId()),
                    brand.getName(),
                    brand.getSubtitle() == null ? "" : brand.getSubtitle(),
                    brand.getDescription() == null ? "" : brand.getDescription(),
                    brand.getLogoUrl() == null ? "" : brand.getLogoUrl(),
                    brand.getCoverUrl() == null ? "" : brand.getCoverUrl(),
                    Integer.valueOf(1).equals(brand.getIsFeatured()),
                    minPrice.setScale(2, RoundingMode.HALF_UP).toPlainString(),
                    "CNY",
                    specVos));
        }
        return result;
    }

    private String resolveSpecStockStatus(Long specId) {
        VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                .eq(VoucherPoolEntity::getSpecId, specId)
                .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (pool == null) {
            return "OUT_OF_STOCK";
        }
        long available = voucherCodeMapper.countAvailableByPoolId(pool.getId());
        if (available <= 0) {
            return "OUT_OF_STOCK";
        }
        int threshold = pool.getLowStockThreshold() == null ? 5 : pool.getLowStockThreshold();
        return available <= threshold ? "LOW_STOCK" : "IN_STOCK";
    }
}
