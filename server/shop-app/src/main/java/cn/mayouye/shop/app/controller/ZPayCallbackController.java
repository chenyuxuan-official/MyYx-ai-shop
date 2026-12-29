package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.core.payment.PaymentCallbackService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ZPay 异步通知与同步回跳中转入口（严格遵循《ZPAY-INTEGRATION-SPEC.md》第 2.4 节）。
 * 1. notify_url 主接 GET（兼 POST），验签、金额与状态全通过后仅返回纯文本 success；
 * 2. return_url 主接 GET（兼 POST），绝不信任回跳参数判付，仅反查 orderNo 后 303 重定向至 /pay/return?orderNo=...。
 */
@Tag(name = "Payment Callbacks", description = "第三方聚合支付回调与回跳中转")
@RestController
@RequestMapping("/api/callbacks/zpay")
public class ZPayCallbackController {
    private static final Pattern PAYMENT_NO = Pattern.compile("^\\d{1,32}$");
    private static final Pattern ORDER_NO = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final PaymentCallbackService paymentCallbackService;

    public ZPayCallbackController(PaymentCallbackService paymentCallbackService) {
        this.paymentCallbackService = paymentCallbackService;
    }

    @Operation(summary = "ZPay 异步支付结果通知（GET 主入口）")
    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> notifyGet(@RequestParam Map<String, String> params) {
        return handleNotify(params);
    }

    @Operation(summary = "ZPay 异步支付结果通知（POST 兼容入口）")
    @PostMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> notifyPost(@RequestParam Map<String, String> params) {
        return handleNotify(params);
    }

    @Operation(summary = "ZPay 同步回跳中转（GET/POST 均转 303 落地页，不判付）")
    @RequestMapping(
            value = "/return",
            method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<Void> handleReturn(
            @RequestParam(name = "out_trade_no", required = false) String outTradeNo) {
        Optional<String> orderNoOpt = outTradeNo != null && PAYMENT_NO.matcher(outTradeNo).matches()
                ? paymentCallbackService.resolveOrderNoByPaymentNo(outTradeNo) : Optional.empty();
        orderNoOpt = orderNoOpt.filter(v -> ORDER_NO.matcher(v).matches());
        String location = orderNoOpt
                .map(orderNo -> "/pay/return?orderNo=" + URLEncoder.encode(orderNo, StandardCharsets.UTF_8))
                .orElse("/pay/return");
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(URI.create(location))
                .build();
    }

    private ResponseEntity<String> handleNotify(Map<String, String> params) {
        boolean valid = paymentCallbackService.verifyZPayCallback(params);
        if (!valid) {
            return ResponseEntity.badRequest()
                    .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                    .body("fail");
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("success");
    }
}
