package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.admin.AdminCatalogService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Catalog", description = "管理端分类、品牌、规格、兑换指引与发货/支付方式管理（API v0.3 §6.2）")
@Validated
@RestController
@RequestMapping("/api/admin")
public class AdminCatalogController {

    private final AdminCatalogService catalogService;

    public AdminCatalogController(AdminCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    public record CategoryBody(@NotBlank String name, String iconUrl, Integer sortOrder, String status) {}

    public record BrandBody(
            @NotBlank String categoryId,
            @NotBlank String name,
            String subtitle,
            String description,
            String logoUrl,
            String coverUrl,
            Boolean featured,
            Integer sortOrder,
            String status) {}

    public record SpecBody(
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
            List<AdminCatalogService.InlineFulfillmentCommand> fulfillmentMethods) {}

    public record FulfillmentMethodBody(
            String name,
            String type,
            String description,
            BigDecimal priceDelta,
            String requiredFieldsJson,
            Boolean active,
            Integer sortOrder) {}

    public record SpecFulfillmentBindItem(
            @NotBlank String methodId,
            BigDecimal priceDeltaOverride,
            String manualStockMode,
            Integer manualStockQty,
            Boolean active,
            Integer sortOrder,
            Boolean allowBackorder) {}

    public record SpecFulfillmentBindBody(List<@Valid SpecFulfillmentBindItem> items) {}

    public record SpecPaymentBindBody(List<String> paymentMethodIds) {}

    // ==================== Categories ====================

    @Operation(summary = "获取全部分类列表")
    @GetMapping("/categories")
    public ApiResult<List<AdminCatalogService.AdminCategoryVO>> listCategories() {
        return ApiResult.ok(catalogService.listCategories(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "新建分类")
    @PostMapping("/categories")
    public ResponseEntity<ApiResult<AdminCatalogService.AdminCategoryVO>> createCategory(
            @Valid @RequestBody CategoryBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = catalogService.createCategory(
                new AdminCatalogService.CategoryCommand(body.name(), body.iconUrl(), body.sortOrder(), body.status()),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "更新分类")
    @PutMapping("/categories/{id}")
    public ApiResult<AdminCatalogService.AdminCategoryVO> updateCategory(
            @PathVariable Long id, @RequestBody CategoryBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.updateCategory(
                        id,
                        new AdminCatalogService.CategoryCommand(body.name(), body.iconUrl(), body.sortOrder(), body.status()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "删除分类（空分类彻底物理删除，有商品或归档商品自动停用下线）")
    @DeleteMapping("/categories/{id}")
    public ApiResult<AdminCatalogService.CategoryDeleteResultVO> deleteCategory(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.deleteCategory(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Brands ====================

    @Operation(summary = "获取品牌列表")
    @GetMapping("/brands")
    public ApiResult<List<AdminCatalogService.BrandVO>> listBrands(
            @RequestParam(required = false) String categoryId) {
        return ApiResult.ok(catalogService.listBrands(categoryId), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "新建品牌")
    @PostMapping("/brands")
    public ResponseEntity<ApiResult<AdminCatalogService.BrandVO>> createBrand(
            @Valid @RequestBody BrandBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = catalogService.createBrand(
                new AdminCatalogService.BrandCommand(
                        body.categoryId(), body.name(), body.subtitle(), body.description(),
                        body.logoUrl(), body.coverUrl(), body.featured(), body.sortOrder(), body.status()),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "更新品牌")
    @PutMapping("/brands/{id}")
    public ApiResult<AdminCatalogService.BrandVO> updateBrand(
            @PathVariable Long id, @RequestBody BrandBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.updateBrand(
                        id,
                        new AdminCatalogService.BrandCommand(
                                body.categoryId(), body.name(), body.subtitle(), body.description(),
                                body.logoUrl(), body.coverUrl(), body.featured(), body.sortOrder(), body.status()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "下线品牌")
    @DeleteMapping("/brands/{id}")
    public ApiResult<Void> deleteBrand(@PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        catalogService.deleteBrand(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    // ==================== Specs ====================

    @Operation(summary = "获取规格列表（默认隐藏已归档商品，传 includeArchived=true 可包含归档商品）")
    @GetMapping("/specs")
    public ApiResult<List<AdminCatalogService.SpecSummaryVO>> listSpecs(
            @RequestParam(required = false) String brandId,
            @RequestParam(required = false, defaultValue = "false") boolean includeArchived) {
        return ApiResult.ok(catalogService.listSpecs(brandId, includeArchived), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "新建商品规格（含外部兑换指引）")
    @PostMapping("/specs")
    public ResponseEntity<ApiResult<AdminCatalogService.SpecDetailVO>> createSpec(
            @RequestBody SpecBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = catalogService.createSpec(toSpecCommand(body), p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "获取商品规格详情（GAP-06 嵌套返回发货方式、支付方式与兑换指引）")
    @GetMapping("/specs/{id}")
    public ApiResult<AdminCatalogService.SpecDetailVO> getSpec(@PathVariable Long id) {
        return ApiResult.ok(catalogService.getSpecDetail(id), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "更新商品规格与兑换指引")
    @PutMapping("/specs/{id}")
    public ApiResult<AdminCatalogService.SpecDetailVO> updateSpec(
            @PathVariable Long id, @RequestBody SpecBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.updateSpec(id, toSpecCommand(body), p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "上架规格（强校验发货方式、卡密池与支付方式）")
    @PostMapping("/specs/{id}/publish")
    public ApiResult<AdminCatalogService.SpecDetailVO> publishSpec(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.publishSpec(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "下架规格")
    @PostMapping("/specs/{id}/offline")
    public ApiResult<AdminCatalogService.SpecDetailVO> offlineSpec(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.offlineSpec(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分级删除商品规格（拦截未发卡密；无历史订单物理删除，有历史订单归档隐藏）")
    @DeleteMapping("/specs/{id}")
    public ApiResult<AdminCatalogService.SpecDeleteResultVO> deleteSpec(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.deleteSpec(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "配置规格关联的发货方式、加价覆盖与人工额度")
    @PutMapping("/specs/{id}/fulfillment-methods")
    public ApiResult<AdminCatalogService.SpecDetailVO> bindSpecFulfillmentMethods(
            @PathVariable Long id, @Valid @RequestBody SpecFulfillmentBindBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        List<AdminCatalogService.SpecFulfillmentBindingCommand> cmds = body.items() == null
                ? List.of()
                : body.items().stream()
                        .map(i -> new AdminCatalogService.SpecFulfillmentBindingCommand(
                                i.methodId(), i.priceDeltaOverride(), i.manualStockMode(),
                                i.manualStockQty(), i.active(), i.sortOrder(), i.allowBackorder()))
                        .toList();
        return ApiResult.ok(
                catalogService.updateSpecFulfillmentMethods(id, cmds, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "配置规格允许的支付方式")
    @PutMapping("/specs/{id}/payment-methods")
    public ApiResult<AdminCatalogService.SpecDetailVO> bindSpecPaymentMethods(
            @PathVariable Long id, @RequestBody SpecPaymentBindBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.updateSpecPaymentMethods(
                        id,
                        body.paymentMethodIds(),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Fulfillment Methods ====================

    @Operation(summary = "获取全局发货方式库")
    @GetMapping("/fulfillment-methods")
    public ApiResult<List<AdminCatalogService.FulfillmentMethodVO>> listFulfillmentMethods() {
        return ApiResult.ok(catalogService.listFulfillmentMethods(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "新建全局发货方式")
    @PostMapping("/fulfillment-methods")
    public ResponseEntity<ApiResult<AdminCatalogService.FulfillmentMethodVO>> createFulfillmentMethod(
            @RequestBody FulfillmentMethodBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = catalogService.createFulfillmentMethod(
                new AdminCatalogService.FulfillmentMethodCommand(
                        body.name(), body.type(), body.description(), body.priceDelta(),
                        body.requiredFieldsJson(), body.active(), body.sortOrder()),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "更新全局发货方式")
    @PutMapping("/fulfillment-methods/{id}")
    public ApiResult<AdminCatalogService.FulfillmentMethodVO> updateFulfillmentMethod(
            @PathVariable Long id, @RequestBody FulfillmentMethodBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                catalogService.updateFulfillmentMethod(
                        id,
                        new AdminCatalogService.FulfillmentMethodCommand(
                                body.name(), body.type(), body.description(), body.priceDelta(),
                                body.requiredFieldsJson(), body.active(), body.sortOrder()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    private AdminCatalogService.SpecCommand toSpecCommand(SpecBody b) {
        return new AdminCatalogService.SpecCommand(
                b.brandId(), b.productId(), b.categoryId(), b.name(), b.description(), b.intro(), b.price(), b.costPrice(),
                b.upstreamCode(), b.mustRead(), b.mustReadAck(), b.redeemUrl(), b.redeemBtnText(),
                b.redeemGuide(), b.demoVideoUrl(), b.sortOrder(),
                b.fulfillmentMethods());
    }
}
