package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.catalog.CatalogService;
import cn.mayouye.shop.core.catalog.CategoryVO;
import cn.mayouye.shop.core.catalog.ProductBrandVO;
import cn.mayouye.shop.core.catalog.SpecOptionsVO;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Shop Catalog", description = "顾客端商品分类、商品详情与规格下单选项（GAP-04）")
@RestController
@RequestMapping("/api")
public class CatalogController {

    private final CatalogService catalogService;

    public CatalogController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @Operation(summary = "获取上架分类列表")
    @GetMapping("/shop/categories")
    public ApiResult<List<CategoryVO>> listCategories() {
        return ApiResult.ok(catalogService.listActiveCategories(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取上架品牌与规格概要列表")
    @GetMapping({"/shop/products", "/catalog"})
    public ApiResult<List<ProductBrandVO>> listProducts(
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) Boolean featured) {
        return ApiResult.ok(
                catalogService.listOnSaleProducts(categoryId, featured),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取上架品牌详情及所属上架规格")
    @GetMapping("/shop/products/{brandId}")
    public ApiResult<ProductBrandVO> getProductBrand(@PathVariable String brandId) {
        return ApiResult.ok(
                catalogService.getOnSaleBrand(brandId),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取规格允许的发货方式与已启用支付方式（GAP-04）")
    @GetMapping("/shop/specs/{specId}/options")
    public ApiResult<SpecOptionsVO> getSpecOptions(@PathVariable String specId) {
        return ApiResult.ok(
                catalogService.getSpecOptions(specId),
                TraceIdFilter.currentTraceId());
    }
}
