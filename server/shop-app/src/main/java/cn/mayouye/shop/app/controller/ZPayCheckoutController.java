package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.core.order.OrderService;
import cn.mayouye.shop.paymentgateway.PaymentCreateResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ZPay SUBMIT_POST 收银台中转表单页（严格防 XSS HTML 转义，仅对未过期 PENDING 支付单生效）。
 * 解决 ZPAY-INTEGRATION-SPEC.md 第 3/4.3 节：避免官方 java.zip 未转义拼接 XSS 漏洞，同时保持前端 payUrl 契约零变更。
 */
@Tag(name = "Shop Payments", description = "聚合支付收银台安全中转")
@RestController
@RequestMapping("/api/shop/payments")
public class ZPayCheckoutController {

    private final OrderService orderService;

    public ZPayCheckoutController(OrderService orderService) {
        this.orderService = orderService;
    }

    @Operation(summary = "ZPay SUBMIT_POST 自动提交收银台中转表单（no-store，严格 HTML 转义）")
    @GetMapping(value = "/{paymentNo}/checkout", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> checkout(@PathVariable String paymentNo) {
        Optional<PaymentCreateResult> formOpt = orderService.buildZPayCheckoutForm(paymentNo);
        if (formOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .cacheControl(CacheControl.noStore())
                    .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                    .body("Payment checkout unavailable");
        }
        PaymentCreateResult form = formOpt.get();
        String html = renderEscapedAutoSubmitForm(form.actionUrl(), form.formFields());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; form-action https:;")
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .body(html);
    }

    static String renderEscapedAutoSubmitForm(String actionUrl, Map<String, String> fields) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">")
                .append("<meta name=\"referrer\" content=\"no-referrer\">")
                .append("<title>正在跳转收银台</title></head><body>")
                .append("<form id=\"zpayForm\" method=\"post\" action=\"")
                .append(escapeHtml(actionUrl))
                .append("\">");
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                sb.append("<input type=\"hidden\" name=\"")
                        .append(escapeHtml(entry.getKey()))
                        .append("\" value=\"")
                        .append(escapeHtml(entry.getValue()))
                        .append("\"/>");
            }
        }
        sb.append("<noscript><button type=\"submit\">点击前往收银台</button></noscript>")
                .append("</form><script>document.getElementById('zpayForm').submit();</script>")
                .append("</body></html>");
        return sb.toString();
    }

    static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
