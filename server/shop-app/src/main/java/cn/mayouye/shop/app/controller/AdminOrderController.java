package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.core.admin.AdminOrderService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Orders", description = "管理端订单、待处理中心与人工代充工单处置（API v0.3 §6.4）")
@Validated
@RestController
@RequestMapping("/api/admin")
public class AdminOrderController {

    private final AdminOrderService orderService;

    public AdminOrderController(AdminOrderService orderService) {
        this.orderService = orderService;
    }

    public record ConfirmPaymentBody(String channelTradeNo, String note) {}

    public record ReasonBody(@NotBlank String reason) {}

    public record CancelOrderBody(String reason) {}

    public record CompleteManualBody(String resultMessage, String internalNote) {}

    public record FailManualBody(@NotBlank String failureReason, String internalNote) {}

    public record ResendEmailVO(String outboxTaskId) {}

    public record ManualRescueCodeBody(@NotBlank String voucherCode, String redeemUrl, String note) {}

    @Operation(summary = "多条件分页查询订单")
    @GetMapping("/orders")
    public ApiResult<PageData<AdminOrderService.AdminOrderSummaryVO>> listOrders(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String orderStatus,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) String fulfillmentStatus,
            @RequestParam(required = false) String fulfillmentType,
            @RequestParam(required = false) Boolean needsAttention,
            @RequestParam(required = false) String attentionReason,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(
                orderService.listOrders(
                        orderNo, email, orderStatus, paymentStatus, fulfillmentStatus, fulfillmentType,
                        needsAttention, attentionReason, from, to, page, pageSize),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "待处理中心（聚合 needs_attention=1 的凭证、工单、缺货与异常订单）")
    @GetMapping("/orders/todos")
    public ApiResult<AdminOrderService.TodoCenterVO> listTodos(
            @RequestParam(required = false) String attentionReason,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(orderService.listTodos(attentionReason, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取订单全量详情（含支付流水、凭证、邮件记录、状态流水与退款记录）")
    @GetMapping("/orders/{orderNo}")
    public ApiResult<AdminOrderService.AdminOrderDetailVO> getOrderDetail(@PathVariable String orderNo) {
        return ApiResult.ok(orderService.getOrderDetail(orderNo), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "人工确认收款码到账（复用统一支付确认与即时发卡管道）")
    @PostMapping("/orders/{orderNo}/confirm-payment")
    public ApiResult<AdminOrderService.ConfirmPaymentResultVO> confirmPayment(
            @PathVariable String orderNo,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ConfirmPaymentBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.confirmManualPayment(
                        orderNo,
                        body == null ? null : body.channelTradeNo(),
                        body == null ? null : body.note(),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "驳回人工付款凭证并记录原因")
    @PostMapping("/orders/{orderNo}/reject-proof")
    public ApiResult<Void> rejectProof(
            @PathVariable String orderNo,
            @Valid @RequestBody ReasonBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        orderService.rejectProof(orderNo, body.reason(), p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "手动重试自动发卡（退款中/已退款禁止执行）")
    @PostMapping("/orders/{orderNo}/retry-fulfillment")
    public ApiResult<Void> retryFulfillment(@PathVariable String orderNo, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        orderService.retryFulfillment(orderNo, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "兜底方式 1：重新向上游拉卡（先查单防重扣 + 最高进货价熔断）")
    @PostMapping("/orders/{orderNo}/upstream-retry")
    public ApiResult<AdminOrderService.UpstreamRetryResultVO> retryUpstreamFulfillment(
            @PathVariable String orderNo, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.retryUpstreamFulfillment(orderNo, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "兜底方式 2：手动补填卡密救急并自动邮件通知买家")
    @PostMapping("/orders/{orderNo}/manual-rescue-code")
    public ApiResult<AdminOrderService.AdminOrderDetailVO> manualRescueCode(
            @PathVariable String orderNo,
            @Valid @RequestBody ManualRescueCodeBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.manualRescueCode(
                        orderNo,
                        body.voucherCode(),
                        body.redeemUrl(),
                        body.note(),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "手动重发订单交付邮件（写入新幂等键 Outbox 任务）")
    @PostMapping("/orders/{orderNo}/resend-email")
    public ApiResult<ResendEmailVO> resendEmail(@PathVariable String orderNo, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        String taskId = orderService.resendDeliveryEmail(
                orderNo, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(new ResendEmailVO(taskId), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "管理员取消未付款订单")
    @PostMapping("/orders/{orderNo}/cancel")
    public ApiResult<Void> cancelOrder(
            @PathVariable String orderNo,
            @RequestBody(required = false) CancelOrderBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        orderService.cancelOrder(
                orderNo,
                body == null ? null : body.reason(),
                p.adminId(),
                AdminAuthInterceptor.resolveClientIp(request));
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    // ==================== Manual Work Orders ====================

    @Operation(summary = "分页查询人工代充工单（仅返回 publicFields，不含敏感密文）")
    @GetMapping("/manual-work-orders")
    public ApiResult<PageData<AdminOrderService.ManualWorkOrderVO>> listManualWorkOrders(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResult.ok(orderService.listManualWorkOrders(status, page, pageSize), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取人工代充工单详情（仅返回 publicFields）")
    @GetMapping("/manual-work-orders/{id}")
    public ApiResult<AdminOrderService.ManualWorkOrderVO> getManualWorkOrder(@PathVariable Long id) {
        return ApiResult.ok(orderService.getManualWorkOrder(id), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "解密查看人工代充敏感字段（no-store + 强写审计日志）")
    @PostMapping("/manual-work-orders/{id}/reveal-secret")
    public ResponseEntity<ApiResult<AdminOrderService.ManualSecretRevealVO>> revealManualSecret(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        var vo = orderService.revealManualSecret(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "人工代充接单办理")
    @PostMapping("/manual-work-orders/{id}/start")
    public ApiResult<AdminOrderService.ManualWorkOrderVO> startManualWorkOrder(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.startManualWorkOrder(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "人工代充交付完成并触发邮件通知")
    @PostMapping("/manual-work-orders/{id}/complete")
    public ApiResult<AdminOrderService.ManualWorkOrderVO> completeManualWorkOrder(
            @PathVariable Long id,
            @RequestBody(required = false) CompleteManualBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.completeManualWorkOrder(
                        id,
                        body == null ? "" : body.resultMessage(),
                        body == null ? null : body.internalNote(),
                        p.adminId(),
                        AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "标记人工代充工单失败")
    @PostMapping("/manual-work-orders/{id}/fail")
    public ApiResult<AdminOrderService.ManualWorkOrderVO> failManualWorkOrder(
            @PathVariable Long id,
            @Valid @RequestBody FailManualBody body,
            HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.failManualWorkOrder(
                        id, body.failureReason(), body.internalNote(),
                        p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "手动擦除人工代充敏感资料")
    @PostMapping("/manual-work-orders/{id}/wipe-secret")
    public ApiResult<AdminOrderService.ManualWorkOrderVO> wipeManualSecret(
            @PathVariable Long id, HttpServletRequest request) {
        var p = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(
                orderService.wipeManualSecret(id, p.adminId(), AdminAuthInterceptor.resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }
}
