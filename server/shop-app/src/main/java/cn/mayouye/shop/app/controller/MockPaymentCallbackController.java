package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 开发与测试期模拟聚合支付回调与回跳中转入口（仅当 shop.payment.mock-enabled=true 时启用，生产默认关闭）。
 * 严格复用统一 PaymentConfirmService（行锁订单 + SKIP LOCKED 领卡 + Outbox 邮件）。
 */
@Tag(name = "Mock Payment Callbacks", description = "非生产模拟聚合支付回调与回跳中转")
@RestController
@RequestMapping("/api/callbacks/mock")
@Profile({"dev & !prod & !production", "test & !prod & !production"})
@ConditionalOnProperty(name = "shop.payment.mock-enabled", havingValue = "true")
public class MockPaymentCallbackController {

    private final OrderService orderService;
    private final PaymentConfirmService paymentConfirmService;
    private final PaymentGatewayRegistry paymentGatewayRegistry;

    public MockPaymentCallbackController(
            OrderService orderService,
            PaymentConfirmService paymentConfirmService,
            PaymentGatewayRegistry paymentGatewayRegistry) {
        this.orderService = orderService;
        this.paymentConfirmService = paymentConfirmService;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
    }

    public record MockCompleteBody(@NotBlank String paymentNo, String channelTradeNo) {}

    public record MockCompleteVO(String orderNo, String paymentNo, String outcome) {}

    @Operation(summary = "触发模拟聚合支付成功回调（非生产环境专用，走统一支付确认管道）")
    @PostMapping("/complete")
    public ApiResult<MockCompleteVO> complete(@Valid @RequestBody MockCompleteBody body) {
        String paymentNo = body.paymentNo().trim();
        BigDecimal expectedAmount = orderService.mockAmountByPaymentNo(paymentNo)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        String tradeNo = (body.channelTradeNo() == null || body.channelTradeNo().isBlank())
                ? "MOCK-" + paymentNo
                : body.channelTradeNo().trim();

        PaymentConfirmService.ConfirmResult result =
                paymentConfirmService.confirm(paymentNo, expectedAmount, tradeNo, "CALLBACK");

        if (result.outcome() != PaymentConfirmService.ConfirmOutcome.DUPLICATE) {
            paymentGatewayRegistry.mock().markPaid(paymentNo, tradeNo, expectedAmount);
        }
        return ApiResult.ok(
                new MockCompleteVO(result.orderNo(), paymentNo, result.outcome().name()),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "模拟支付同步回跳中转（GET/POST 均转 303 落地页，不判付）")
    @RequestMapping(
            value = "/return",
            method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<Void> handleReturn(
            @RequestParam(name = "out_trade_no", required = false) String outTradeNo) {
        Optional<String> orderNoOpt = orderService.orderNoByPaymentNo(outTradeNo);
        String location = orderNoOpt
                .map(orderNo -> "/pay/return?orderNo=" + URLEncoder.encode(orderNo, StandardCharsets.UTF_8))
                .orElse("/pay/return");
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(URI.create(location))
                .build();
    }
}
