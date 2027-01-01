package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.upstream.UpstreamChannelService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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

@Tag(name = "Admin Upstream Channels", description = "管理端上游 API 自动发卡渠道配置、测速查余额与 SKU 同步")
@Validated
@RestController
@RequestMapping("/api/admin/upstream-channels")
public class AdminUpstreamChannelController {

    private final UpstreamChannelService service;

    public AdminUpstreamChannelController(UpstreamChannelService service) {
        this.service = service;
    }

    public record UpstreamChannelBody(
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

    @Operation(summary = "获取上游渠道看板（余额总览、活跃渠道数、今日发卡统计与渠道卡片列表）")
    @GetMapping
    public ApiResult<UpstreamChannelService.UpstreamChannelDashboardVO> getDashboard() {
        return ApiResult.ok(service.getDashboard(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "新增上游渠道（API Key/Secret 采用 AES-256-GCM 加密存储，不回显明文）")
    @PostMapping
    public ResponseEntity<ApiResult<UpstreamChannelService.UpstreamChannelVO>> createChannel(
            @RequestBody UpstreamChannelBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = service.createChannel(
                toCommand(body), p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "更新上游渠道配置（留空 apiKey/apiSecret 保持原密文不变）")
    @PutMapping("/{id}")
    public ApiResult<UpstreamChannelService.UpstreamChannelVO> updateChannel(
            @PathVariable Long id, @RequestBody UpstreamChannelBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.updateChannel(id, toCommand(body), p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "删除上游渠道（存在商品规格绑定时禁止删除）")
    @DeleteMapping("/{id}")
    public ApiResult<Void> deleteChannel(@PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        service.deleteChannel(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "测试上游渠道连通性并刷新可用余额（低余额自动触发店主告警邮件）")
    @PostMapping("/{id}/ping")
    public ApiResult<UpstreamChannelService.UpstreamPingResultVO> pingChannel(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.pingChannel(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "一键同步上游商品分类与 SKU 价格/库存缓存")
    @PostMapping("/{id}/sync-skus")
    public ApiResult<UpstreamChannelService.UpstreamSyncResultVO> syncSkus(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.syncChannelSkus(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "查询指定上游渠道已同步的 SKU 列表")
    @GetMapping("/{id}/skus")
    public ApiResult<List<UpstreamChannelService.UpstreamSkuVO>> listSkus(
            @PathVariable Long id,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean availableOnly) {
        return ApiResult.ok(service.listChannelSkus(id, keyword, availableOnly), TraceIdFilter.currentTraceId());
    }

    private static UpstreamChannelService.UpstreamChannelCommand toCommand(UpstreamChannelBody b) {
        if (b == null) {
            return null;
        }
        return new UpstreamChannelService.UpstreamChannelCommand(
                b.name(),
                b.protocolType(),
                b.baseUrl(),
                b.apiKey(),
                b.apiSecret(),
                b.redeemMode(),
                b.externalRedeemUrl(),
                b.deliveryMode(),
                b.lowBalanceThreshold(),
                b.active());
    }
}
