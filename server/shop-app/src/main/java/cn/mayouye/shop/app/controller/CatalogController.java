package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.catalog.CatalogService;
import cn.mayouye.shop.core.catalog.CategoryVO;
import cn.mayouye.shop.core.catalog.ProductBrandVO;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Shop Catalog", description = "顾客端商品分类与商品浏览")
@RestController
@RequestMapping("/api/shop")
public class CatalogController {

    private final CatalogService catalogService;

    public CatalogController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @Operation(summary = "获取上架分类列表")
    @GetMapping("/categories")
    public ApiResult<List<CategoryVO>> listCategories() {
        return ApiResult.ok(catalogService.listActiveCategories(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取上架品牌与规格概要列表")
    @GetMapping("/products")
    public ApiResult<List<ProductBrandVO>> listProducts(
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) Boolean featured) {
        return ApiResult.ok(
                catalogService.listOnSaleProducts(categoryId, featured),
                TraceIdFilter.currentTraceId());
    }
}
