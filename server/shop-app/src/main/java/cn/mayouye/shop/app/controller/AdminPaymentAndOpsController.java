package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.admin.AdminAuditService;
import cn.mayouye.shop.core.admin.AdminPaymentAndOpsService;
import cn.mayouye.shop.core.site.SiteConfigVO;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Admin Payments & Ops", description = "管理端支付配置、查单、退款风控、文件、站点配置、统计与运维（API v0.3 §6.5 & §6.6）")
@Validated
@RestController
@RequestMapping("/api/admin")
public class AdminPaymentAndOpsController {

    private final AdminPaymentAndOpsService service;
    private final AdminAuditService auditService;

    public AdminPaymentAndOpsController(
            AdminPaymentAndOpsService service,
            AdminAuditService auditService) {
        this.service = service;
        this.auditService = auditService;
    }

    public record PaymentMethodUpdateBody(String name, String description, Boolean active, Integer sortOrder) {}

    public record GatewayConfigBody(
            String gatewayBaseUrl,
            String pid,
            String key,
            String cid,
            String checkoutMode,
            Boolean originalRefundEnabled) {}

    public record ManualQrConfigBody(String qrFileKey, String receiverName, String instructions) {}

    public record CreateRefundBody(
            @NotBlank String reason,
            String refundMode,
            boolean highRiskAcknowledged) {}

    public record ConfirmRefundBody(String note) {}

    public record UpdateSiteConfigBody(
            String siteName,
            String announcement,
            String supportTg,
            String supportWechat,
            String supportEmail,
            String supportHours,
            List<String> upcomingBrands,
            String ownerAlertEmail) {}

    // ==================== Payment Methods ====================

    @Operation(summary = "获取支付方式列表（含脱敏网关配置与人工收款码备用开关状态）")
    @GetMapping("/payment-methods")
    public ApiResult<List<AdminPaymentAndOpsService.PaymentMethodAdminVO>> listPaymentMethods() {
        return ApiResult.ok(service.listPaymentMethods(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "更新支付方式启用开关与排序（可随时启停人工收款码备用通道）")
    @PutMapping("/payment-methods/{id}")
    public ApiResult<AdminPaymentAndOpsService.PaymentMethodAdminVO> updatePaymentMethod(
            @PathVariable Long id, @RequestBody PaymentMethodUpdateBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.updatePaymentMethod(
                        id,
                        new AdminPaymentAndOpsService.PaymentMethodUpdateCommand(
                                body.name(), body.description(), body.active(), body.sortOrder()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "保存聚合支付加密配置（AES-256-GCM 密文落库 + 脱敏审计）")
    @PutMapping("/payment-methods/{id}/gateway-config")
    public ApiResult<AdminPaymentAndOpsService.PaymentMethodAdminVO> updateGatewayConfig(
            @PathVariable Long id, @RequestBody GatewayConfigBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.updateGatewayConfig(
                        id,
                        new AdminPaymentAndOpsService.GatewayConfigCommand(
                                body.gatewayBaseUrl(), body.pid(), body.key(),
                                body.cid(), body.checkoutMode(), body.originalRefundEnabled()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "保存备用人工收款码图片与文案配置")
    @PutMapping("/payment-methods/{id}/manual-qr-config")
    public ApiResult<AdminPaymentAndOpsService.PaymentMethodAdminVO> updateManualQrConfig(
            @PathVariable Long id, @RequestBody ManualQrConfigBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.updateManualQrConfig(
                        id,
                        new AdminPaymentAndOpsService.ManualQrConfigCommand(
                                body.qrFileKey(), body.receiverName(), body.instructions()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Payment Records & Active Sync ====================

    @Operation(summary = "分页查询支付流水与脱敏回调日志")
    @GetMapping("/payment-records")
    public ApiResult<PageData<AdminPaymentAndOpsService.AdminPaymentRecordVO>> listPaymentRecords(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String paymentNo,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(
                service.listPaymentRecords(orderNo, paymentNo, status, page, pageSize),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "管理员主动向上游聚合网关查单并走统一支付确认管道")
    @PostMapping("/payments/{paymentNo}/sync")
    public ApiResult<AdminPaymentAndOpsService.PaymentSyncResultVO> syncPayment(
            @PathVariable String paymentNo, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.syncPayment(paymentNo, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Refunds ====================

    @Operation(summary = "分页查询退款记录")
    @GetMapping("/refunds")
    public ApiResult<PageData<AdminPaymentAndOpsService.AdminRefundVO>> listRefunds(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(service.listRefunds(orderNo, status, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "创建退款申请（已显密或已发卡密邮件强制高危人工复核 70004）")
    @PostMapping("/orders/{orderNo}/refund")
    public ResponseEntity<ApiResult<AdminPaymentAndOpsService.AdminRefundVO>> createRefund(
            @PathVariable String orderNo,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateRefundBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = service.createRefund(
                orderNo,
                idempotencyKey,
                new AdminPaymentAndOpsService.CreateRefundCommand(
                        body.reason(), body.refundMode(), body.highRiskAcknowledged()),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "二次确认并执行退款（支持原路退款或线下登记）")
    @PostMapping("/refunds/{id}/confirm")
    public ApiResult<AdminPaymentAndOpsService.AdminRefundVO> confirmRefund(
            @PathVariable Long id,
            @RequestBody(required = false) ConfirmRefundBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.confirmRefund(
                        id,
                        body == null ? null : body.note(),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Files ====================

    @Operation(summary = "上传商品图/收款码图片（PNG/JPG/WEBP ≤ 5MB，GAP-02）")
    @PostMapping(value = "/files/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResult<AdminPaymentAndOpsService.UploadedFileVO> uploadFile(
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "PRODUCT_IMAGE") String bizType,
            @RequestParam(defaultValue = "PUBLIC") String visibility,
            HttpServletRequest request)
            throws IOException {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.uploadFile(
                        file.getContentType(),
                        file.getBytes(),
                        bizType,
                        visibility,
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "管理员鉴权读取图片/私密付款凭证")
    @GetMapping("/files/{fileKey}")
    public ResponseEntity<byte[]> readAdminFile(@PathVariable String fileKey) {
        return service.loadAdminFile(fileKey)
                .map(res -> ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore())
                        .contentType(MediaType.parseMediaType(res.contentType()))
                        .body(res.content()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // ==================== Site Config ====================

    @Operation(summary = "读取站点配置（含管理端专用店主告警邮箱，GAP-03）")
    @GetMapping("/site-config")
    public ApiResult<AdminPaymentAndOpsService.AdminSiteConfigVO> getSiteConfig() {
        return ApiResult.ok(service.getSiteConfig(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "更新站点公告、客服方式、店主告警邮箱与预告标签（自动失效 Redis 缓存 + 写审计日志）")
    @PutMapping("/site-config")
    public ApiResult<AdminPaymentAndOpsService.AdminSiteConfigVO> updateSiteConfig(
            @RequestBody UpdateSiteConfigBody body, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                service.updateSiteConfig(
                        new AdminPaymentAndOpsService.UpdateSiteConfigCommand(
                                body.siteName(),
                                body.announcement(),
                                body.supportTg(),
                                body.supportWechat(),
                                body.supportEmail(),
                                body.supportHours(),
                                body.upcomingBrands(),
                                body.ownerAlertEmail()),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    // ==================== Dashboard, Audit & Outbox ====================

    @Operation(summary = "控制台经营概览与待处理计数")
    @GetMapping("/dashboard/summary")
    public ApiResult<AdminPaymentAndOpsService.DashboardSummaryVO> dashboardSummary() {
        return ApiResult.ok(service.getDashboardSummary(), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分页查询管理员操作审计日志")
    @GetMapping("/audit-logs")
    public ApiResult<PageData<AdminAuditService.AuditLogVO>> listAuditLogs(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(auditService.list(action, targetType, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "分页查询异步 Outbox 任务列表")
    @GetMapping("/outbox-tasks")
    public ApiResult<PageData<AdminPaymentAndOpsService.OutboxTaskVO>> listOutboxTasks(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(service.listOutboxTasks(status, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "手动重试失败/死信 Outbox 任务")
    @PostMapping("/outbox-tasks/{id}/retry")
    public ApiResult<Void> retryOutboxTask(@PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        service.retryOutboxTask(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }
}
