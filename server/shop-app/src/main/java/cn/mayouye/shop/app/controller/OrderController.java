package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.order.OrderTokenService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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

@Validated
@RestController
@RequestMapping("/api/shop/orders")
public class OrderController {

    private static final String ORDER_COOKIE_NAME = "shop_order_ctx";

    private final OrderService orders;
    private final OrderTokenService tokenService;
    private final boolean cookieSecure;

    public OrderController(
            OrderService orders,
            OrderTokenService tokenService,
            @Value("${shop.security.cookie.secure:true}") boolean cookieSecure) {
        this.orders = orders;
        this.tokenService = tokenService;
        this.cookieSecure = cookieSecure;
    }

    public record CreateBody(
            @NotBlank String specId,
            @NotBlank String fulfillmentMethodId,
            @NotBlank String paymentMethodId,
            @NotNull @Positive Integer quantity,
            @NotBlank @Email String email,
            boolean mustReadAck) {}

    public record RecoveryBody(@NotBlank @Email String email, String orderNo) {}

    public record VerifyBody(@NotBlank @Email String email, @NotBlank String code, String orderNo) {}

    @PostMapping
    public ResponseEntity<ApiResult<OrderService.CreateResponse>> create(
            @Valid @RequestBody CreateBody body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest request,
            HttpServletResponse response) {
        var result = orders.create(
                new OrderService.CreateRequest(
                        body.specId(),
                        body.fulfillmentMethodId(),
                        body.paymentMethodId(),
                        body.quantity(),
                        body.email(),
                        body.mustReadAck()),
                key,
                resolveClientIp(request));
        issueOrderCookie(request, response, List.of(result.orderNo()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.ok(result, TraceIdFilter.currentTraceId()));
    }

    @GetMapping("/{orderNo}")
    public ApiResult<OrderService.Detail> detail(
            @PathVariable String orderNo, HttpServletRequest request) {
        authorize(orderNo, request);
        return ApiResult.ok(orders.detail(orderNo), TraceIdFilter.currentTraceId());
    }

    @GetMapping("/{orderNo}/payment-status")
    public ApiResult<OrderService.Status> status(
            @PathVariable String orderNo,
            @RequestParam(name = "sync", defaultValue = "true") boolean sync,
            HttpServletRequest request) {
        authorize(orderNo, request);
        return ApiResult.ok(orders.status(orderNo, sync), TraceIdFilter.currentTraceId());
    }

    @PostMapping("/{orderNo}/delivery/reveal")
    public ResponseEntity<ApiResult<OrderService.Reveal>> reveal(
            @PathVariable String orderNo, HttpServletRequest request) {
        authorize(orderNo, request);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(orders.reveal(orderNo), TraceIdFilter.currentTraceId()));
    }

    @GetMapping("/recent")
    public ApiResult<List<OrderService.Summary>> recent(HttpServletRequest request) {
        List<String> orderNos = readCookieOrderNos(request);
        if (orderNos.isEmpty()) {
            Optional<String> headerOrderNo = tokenService.verifyAccessToken(request.getHeader("X-Order-Token"));
            orderNos = headerOrderNo.map(List::of).orElse(List.of());
        }
        return ApiResult.ok(orders.recentByOrderNos(orderNos), TraceIdFilter.currentTraceId());
    }

    @PostMapping("/recovery/send-code")
    public ApiResult<Void> send(@Valid @RequestBody RecoveryBody body) {
        orders.sendCode(body.email(), body.orderNo());
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @PostMapping("/recovery/verify")
    public ApiResult<List<OrderService.Summary>> verify(
            @Valid @RequestBody VerifyBody body,
            HttpServletRequest request,
            HttpServletResponse response) {
        var list = orders.verifyCode(body.email(), body.code(), body.orderNo());
        if (!list.isEmpty()) {
            List<String> recoveredOrderNos = list.stream()
                    .map(OrderService.Summary::orderNo)
                    .limit(OrderTokenService.MAX_COOKIE_ORDERS)
                    .toList();
            issueOrderCookie(request, response, recoveredOrderNos);
        }
        return ApiResult.ok(list, TraceIdFilter.currentTraceId());
    }

    private void authorize(String orderNo, HttpServletRequest request) {
        List<String> cookieOrders = readCookieOrderNos(request);
        if (cookieOrders.contains(orderNo)) {
            return;
        }
        Optional<String> headerOrderNo = tokenService.verifyAccessToken(request.getHeader("X-Order-Token"));
        if (headerOrderNo.isPresent() && headerOrderNo.get().equals(orderNo)) {
            return;
        }
        throw new BusinessException(ErrorCode.ORDER_TOKEN_INVALID);
    }

    private List<String> readCookieOrderNos(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return List.of();
        }
        return Arrays.stream(request.getCookies())
                .filter(c -> ORDER_COOKIE_NAME.equals(c.getName()))
                .findFirst()
                .map(c -> tokenService.parseCookieOrderNos(c.getValue()))
                .orElse(List.of());
    }

    private void issueOrderCookie(
            HttpServletRequest request, HttpServletResponse response, List<String> newOrderNos) {
        List<String> existing = readCookieOrderNos(request);
        String signedValue = tokenService.issueCookieValue(existing, newOrderNos);
        response.addHeader(
                "Set-Cookie",
                ORDER_COOKIE_NAME + "=" + signedValue
                        + "; Max-Age=" + OrderTokenService.COOKIE_TTL_SECONDS
                        + "; Path=/api/shop; HttpOnly; "
                        + (cookieSecure ? "Secure; " : "")
                        + "SameSite=Lax");
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }
}
