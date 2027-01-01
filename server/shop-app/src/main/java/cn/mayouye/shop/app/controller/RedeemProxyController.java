package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.upstream.RedeemProxyService;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "In-Site Redeem Proxy", description = "模式 A 站内直充核销代理（自有域名 /redeem 零跳转，一次性凭证零落库零日志）")
@Validated
@RestController
@RequestMapping("/api/redeem")
public class RedeemProxyController {

    private final RedeemProxyService redeemProxyService;

    public RedeemProxyController(RedeemProxyService redeemProxyService) {
        this.redeemProxyService = redeemProxyService;
    }

    public record LookupBody(@NotBlank String code) {}

    public record SubmitBody(@NotBlank String code, @NotBlank String sessionJson) {}

    public record PollBody(@NotBlank String code, String orderNo) {}

    @Operation(summary = "步骤 1：核验卡密有效性并获取动态品牌激活指引")
    @PostMapping("/lookup")
    public ApiResult<RedeemProxyService.RedeemLookupVO> lookup(
            @Valid @RequestBody LookupBody body, HttpServletRequest request) {
        return ApiResult.ok(
                redeemProxyService.lookup(body.code(), resolveClientIp(request)),
                TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "步骤 2：瞬时透传一次性 Session 凭证启动直充（零落库、零日志、充完即焚）")
    @PostMapping("/submit")
    public ResponseEntity<ApiResult<RedeemProxyService.RedeemSubmitVO>> submit(
            @Valid @RequestBody SubmitBody body, HttpServletRequest request) {
        var vo = redeemProxyService.submit(body.code(), body.sessionJson(), resolveClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "步骤 3：轮询实时直充状态（processing / awaiting_captcha / succeeded / failed）")
    @PostMapping("/poll")
    public ResponseEntity<ApiResult<RedeemProxyService.RedeemPollVO>> poll(
            @Valid @RequestBody PollBody body, HttpServletRequest request) {
        var vo = redeemProxyService.poll(body.code(), body.orderNo(), resolveClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(vo, TraceIdFilter.currentTraceId()));
    }

    private static final Set<String> ALLOWED_EXTENSION_MIME = Set.of(
            "application/zip",
            "application/x-zip-compressed",
            "application/octet-stream");
    private static final Pattern SAFE_FILENAME = Pattern.compile("filename=\"?([A-Za-z0-9._-]{1,64})\"?");

    @Operation(summary = "代理下载 Google One 辅助提取插件（严格白名单渠道 SSRF 防护，强降级安全 MIME 与 attachment 防同源 XSS）")
    @GetMapping("/google-extension")
    public ResponseEntity<byte[]> downloadGoogleExtension(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) Long channelId,
            HttpServletRequest request) {
        DujiaoNextProtocolClient.BinaryDownloadResult res = redeemProxyService.downloadGoogleExtension(
                code, channelId, resolveClientIp(request));
        // P0-4 防同源 XSS：严禁透传上游 text/html / image/svg+xml 等可渲染类型
        String rawMime = res.contentType() == null ? "" : res.contentType().split(";", 2)[0].trim().toLowerCase();
        MediaType safeMediaType = ALLOWED_EXTENSION_MIME.contains(rawMime)
                ? MediaType.parseMediaType(rawMime)
                : MediaType.APPLICATION_OCTET_STREAM;
        String safeDisposition = buildSafeAttachmentDisposition(res.contentDisposition());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(safeMediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, safeDisposition)
                .header("X-Content-Type-Options", "nosniff")
                .contentLength(res.body().length)
                .body(res.body());
    }

    private static String buildSafeAttachmentDisposition(String raw) {
        String filename = "google-extension.zip";
        if (raw != null && !raw.isBlank() && !raw.contains("\r") && !raw.contains("\n")) {
            Matcher m = SAFE_FILENAME.matcher(raw);
            if (m.find()) {
                String candidate = m.group(1);
                if (!candidate.startsWith(".")) {
                    filename = candidate;
                }
            }
        }
        return "attachment; filename=\"" + filename + "\"";
    }

    private static String resolveClientIp(HttpServletRequest request) {
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }
}
