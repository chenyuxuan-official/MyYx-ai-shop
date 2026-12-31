package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@Tag(name = "Admin Auth", description = "管理端登录、TOTP 校验与 MySQL 会话管理（API v0.3 §6.1）")
@Validated
@RestController
@RequestMapping("/api/admin/auth")
public class AdminAuthController {

    private final AdminAuthService adminAuthService;
    private final boolean cookieSecure;

    public AdminAuthController(
            AdminAuthService adminAuthService,
            @Value("${shop.security.cookie.secure:true}") boolean cookieSecure) {
        this.adminAuthService = adminAuthService;
        this.cookieSecure = cookieSecure;
    }

    public record LoginBody(@NotBlank String username, @NotBlank String password) {}

    public record TotpVerifyBody(@NotBlank String code) {}
    public record TotpSetupBody(@NotBlank String currentPassword) {}
    public record TotpResetBody(@NotBlank String currentPassword, @NotBlank String currentCode) {}
    public record TotpCodeBody(@NotBlank String code) {}
    public record TotpDisableBody(@NotBlank String currentPassword, @NotBlank String code) {}

    public record LoginResponseVO(boolean totpRequired, AdminAuthService.AdminProfileVO admin) {}

    public record LogoutAllVO(int revokedSessions) {}

    @Operation(summary = "管理员账号密码登录（若启用 TOTP 返回 403/20002 并签发临时态会话 Cookie）")
    @PostMapping("/login")
    public ResponseEntity<ApiResult<LoginResponseVO>> login(
            @Valid @RequestBody LoginBody body,
            HttpServletRequest request,
            HttpServletResponse response) {
        String ip = AdminAuthInterceptor.resolveClientIp(request);
        String ua = request.getHeader("User-Agent");
        AdminAuthService.LoginOutcome outcome = adminAuthService.login(body.username(), body.password(), ip, ua);
        setSessionCookie(response, outcome.rawSessionToken());

        if (outcome.totpRequired()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new ApiResult<>(
                            ErrorCode.ADMIN_TOTP_REQUIRED.code(),
                            ErrorCode.ADMIN_TOTP_REQUIRED.defaultMessage(),
                            new LoginResponseVO(true, outcome.admin()),
                            TraceIdFilter.currentTraceId(),
                            java.time.Instant.now()));
        }
        return ResponseEntity.ok(ApiResult.ok(
                new LoginResponseVO(false, outcome.admin()),
                TraceIdFilter.currentTraceId()));
    }

    @Operation(summary = "校验 TOTP 验证码并升级会话为已认证态")
    @PostMapping("/totp/verify")
    public ApiResult<AdminAuthService.AdminProfileVO> verifyTotp(
            @Valid @RequestBody TotpVerifyBody body,
            HttpServletRequest request) {
        String token = AdminAuthInterceptor.extractSessionCookie(request);
        String ip = AdminAuthInterceptor.resolveClientIp(request);
        return ApiResult.ok(adminAuthService.verifyTotp(token, body.code(), ip), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "获取当前已认证管理员信息")
    @GetMapping("/me")
    public ApiResult<AdminAuthService.AdminProfileVO> me(HttpServletRequest request) {
        var principal = AdminAuthInterceptor.currentPrincipal(request);
        return ApiResult.ok(adminAuthService.me(principal.adminId()), TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "查询 TOTP 状态")
    @GetMapping("/totp/status")
    public ApiResult<AdminAuthService.TotpStatus> totpStatus(HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); return ApiResult.ok(adminAuthService.totpStatus(p.adminId()), TraceIdFilter.currentTraceId()); }
    @Operation(summary = "生成待确认 TOTP 密钥")
    @PostMapping("/totp/setup")
    public ApiResult<AdminAuthService.TotpSetup> totpSetup(@Valid @RequestBody TotpSetupBody body, HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); return ApiResult.ok(adminAuthService.setup(p.adminId(), body.currentPassword(), false, null, AdminAuthInterceptor.resolveClientIp(request)), TraceIdFilter.currentTraceId()); }
    @Operation(summary = "重绑 TOTP")
    @PostMapping("/totp/reset")
    public ApiResult<AdminAuthService.TotpSetup> totpReset(@Valid @RequestBody TotpResetBody body, HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); return ApiResult.ok(adminAuthService.setup(p.adminId(), body.currentPassword(), true, body.currentCode(), AdminAuthInterceptor.resolveClientIp(request)), TraceIdFilter.currentTraceId()); }
    @Operation(summary = "确认启用 TOTP")
    @PostMapping("/totp/enable")
    public ApiResult<AdminAuthService.TotpEnableResult> totpEnable(@Valid @RequestBody TotpCodeBody body, HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); return ApiResult.ok(adminAuthService.enable(p.adminId(), p.sessionId(), body.code(), AdminAuthInterceptor.resolveClientIp(request)), TraceIdFilter.currentTraceId()); }
    @Operation(summary = "关闭 TOTP")
    @PostMapping("/totp/disable")
    public ApiResult<Void> totpDisable(@Valid @RequestBody TotpDisableBody body, HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); adminAuthService.disable(p.adminId(), body.currentPassword(), body.code(), AdminAuthInterceptor.resolveClientIp(request)); return ApiResult.ok(TraceIdFilter.currentTraceId()); }
    @Operation(summary = "重置 TOTP 恢复码")
    @PostMapping("/totp/recovery-codes/reset")
    public ApiResult<List<String>> resetRecoveryCodes(@Valid @RequestBody TotpResetBody body, HttpServletRequest request) { var p=AdminAuthInterceptor.currentPrincipal(request); return ApiResult.ok(adminAuthService.resetRecoveryCodes(p.adminId(), body.currentPassword(), body.currentCode(), AdminAuthInterceptor.resolveClientIp(request)), TraceIdFilter.currentTraceId()); }

    @Operation(summary = "吊销当前会话并清除 Cookie")
    @PostMapping("/logout")
    public ApiResult<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        var principal = AdminAuthInterceptor.currentPrincipal(request);
        String token = AdminAuthInterceptor.extractSessionCookie(request);
        adminAuthService.logout(token, principal.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        clearSessionCookie(response);
        return ApiResult.ok(TraceIdFilter.currentTraceId());
    }

    @Operation(summary = "吊销当前管理员的全部有效会话")
    @PostMapping("/logout-all")
    public ApiResult<LogoutAllVO> logoutAll(HttpServletRequest request, HttpServletResponse response) {
        var principal = AdminAuthInterceptor.currentPrincipal(request);
        int count = adminAuthService.logoutAll(principal.adminId(), AdminAuthInterceptor.resolveClientIp(request));
        clearSessionCookie(response);
        return ApiResult.ok(new LogoutAllVO(count), TraceIdFilter.currentTraceId());
    }

    private void setSessionCookie(HttpServletResponse response, String token) {
        response.addHeader(
                "Set-Cookie",
                AdminAuthService.SESSION_COOKIE_NAME + "=" + token
                        + "; Max-Age=" + AdminAuthService.SESSION_TTL_SECONDS
                        + "; Path=/api/admin; HttpOnly; "
                        + (cookieSecure ? "Secure; " : "")
                        + "SameSite=Lax");
    }

    private void clearSessionCookie(HttpServletResponse response) {
        response.addHeader(
                "Set-Cookie",
                AdminAuthService.SESSION_COOKIE_NAME + "=; Max-Age=0; Path=/api/admin; HttpOnly; "
                        + (cookieSecure ? "Secure; " : "")
                        + "SameSite=Lax");
    }
}
