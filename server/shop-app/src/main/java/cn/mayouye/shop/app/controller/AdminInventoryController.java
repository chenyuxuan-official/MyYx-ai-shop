package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.admin.AdminInventoryService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Inventory", description = "管理端卡密库存池、批量导入去重、显密审计与作废（API v0.3 §6.3）")
@Validated
@RestController
@RequestMapping("/api/admin")
public class AdminInventoryController {

    private final AdminInventoryService inventoryService;

    public AdminInventoryController(AdminInventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    public record VoucherPoolBody(String specId, String name, Integer lowStockThreshold, String status) {}

    public record ImportCodesBody(String batchNo, @NotBlank String codesText, Boolean autoFulfill) {}

    public record InvalidateCodeBody(String reason) {}

    @Operation(summary = "获取卡密库存池列表与实时余量统计（默认隐藏已归档商品的库存池）")
    @GetMapping("/voucher-pools")
    public ApiResult<List<AdminInventoryService.VoucherPoolVO>> listPools(
            @RequestParam(required = false, defaultValue = "false") boolean includeArchived) {
        return ApiResult.ok(inventoryService.listPools(includeArchived), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "创建卡密库存池")
    @PostMapping("/voucher-pools")
    public ResponseEntity<ApiResult<AdminInventoryService.VoucherPoolVO>> createPool(
            @RequestBody VoucherPoolBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = inventoryService.createPool(
                new AdminInventoryService.VoucherPoolCommand(body.specId(), body.name(), body.lowStockThreshold(), body.status()),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "更新卡密库存池预警阈值与状态")
    @PutMapping("/voucher-pools/{id}")
    public ApiResult<AdminInventoryService.VoucherPoolVO> updatePool(
            @PathVariable Long id, @RequestBody VoucherPoolBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                inventoryService.updatePool(
                        id,
                        new AdminInventoryService.VoucherPoolCommand(body.specId(), body.name(), body.lowStockThreshold(), body.status()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "批量导入卡密（HMAC 盲索引去重，补货自动唤醒缺货订单）")
    @PostMapping("/voucher-pools/{id}/codes/import")
    public ApiResult<AdminInventoryService.VoucherImportResultVO> importCodes(
            @PathVariable Long id, @Valid @RequestBody ImportCodesBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                inventoryService.importCodes(id, body.batchNo(), body.codesText(), body.autoFulfill() == null || body.autoFulfill(), p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分页查看卡密列表（默认仅返脱敏掩码）")
    @GetMapping("/voucher-pools/{id}/codes")
    public ApiResult<PageData<AdminInventoryService.VoucherCodeItemVO>> listCodes(
            @PathVariable Long id,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(inventoryService.listCodes(id, status, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "管理员显密查看单条明文卡密（no-store + 强写审计日志）")
    @PostMapping("/voucher-codes/{id}/reveal")
    public ResponseEntity<ApiResult<AdminInventoryService.VoucherRevealVO>> revealCode(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = inventoryService.revealCode(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "作废单条可用卡密（释放 active_code_hash + 写库存与审计日志）")
    @PostMapping("/voucher-codes/{id}/invalidate")
    public ApiResult<Void> invalidateCode(
            @PathVariable Long id,
            @RequestBody(required = false) InvalidateCodeBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        inventoryService.invalidateCode(
                id,
                body == null ? null : body.reason(),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分页查询库存流水")
    @GetMapping("/inventory/logs")
    public ApiResult<PageData<AdminInventoryService.InventoryLogVO>> listInventoryLogs(
            @RequestParam(required = false) String poolId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(inventoryService.listInventoryLogs(poolId, page, pageSize), TraceIdFilter.currentTraceId());
    }
}
