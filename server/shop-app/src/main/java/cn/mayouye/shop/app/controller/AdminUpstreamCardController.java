package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.upstream.UpstreamCardVaultService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Upstream Cards", description = "管理端上游出卡台账、核销态同步、一键防重回收与分级 CSV 导出")
@Validated
@RestController
@RequestMapping("/api/admin/upstream-cards")
public class AdminUpstreamCardController {

    private final UpstreamCardVaultService service;

    public AdminUpstreamCardController(UpstreamCardVaultService service) {
        this.service = service;
    }

    @Operation(summary = "分页查询上游出卡台账与 KPI 汇总（默认仅返回脱敏卡密）")
    @GetMapping
    public ApiResult<UpstreamCardVaultService.UpstreamCardVaultPageVO> list(
            @RequestParam(required = false) String channelId,
            @RequestParam(required = false) String deliveryCategory,
            @RequestParam(required = false) String redeemStage,
            @RequestParam(required = false) Boolean recyclableOnly,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(
                service.list(channelId, deliveryCategory, redeemStage, recyclableOnly, keyword, from, to, page, pageSize),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "按需解密查看单条上游卡密明文（强制 no-store 与审计留痕）")
    @PostMapping("/{id}/reveal")
    public ResponseEntity<ApiResult<UpstreamCardVaultService.UpstreamCardRevealVO>> reveal(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = service.reveal(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "批量同步上游卡密核销状态（单次最多 50 条）")
    @PostMapping("/sync-status")
    public ApiResult<UpstreamCardVaultService.UpstreamCardSyncStatusResultVO> syncStatus(
            @RequestBody(required = false) UpstreamCardVaultService.CardStatusSyncRequest body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.syncStatus(body, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "一键回收未核销上游卡密至本地库存池（实时复检 + 暴露强确认 + 幂等防重）")
    @PostMapping("/{id}/recycle")
    public ApiResult<UpstreamCardVaultService.UpstreamCardRecycleResultVO> recycle(
            @PathVariable Long id,
            @RequestBody UpstreamCardVaultService.RecycleRequest body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.recycle(id, body, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分级导出上游出卡台账 CSV（脱敏对账 / 仅未交付留存明文 + 防公式注入）")
    @PostMapping(value = "/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> export(
            @RequestBody(required = false) UpstreamCardVaultService.ExportRequest body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        byte[] csvBytes = service.export(body, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "attachment; filename=\"upstream-cards.csv\"")
                .body(csvBytes);
    }
}
