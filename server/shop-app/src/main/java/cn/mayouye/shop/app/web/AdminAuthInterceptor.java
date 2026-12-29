package cn.mayouye.shop.app.web;

import cn.mayouye.shop.core.admin.AdminAuthService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理端统一鉴权拦截器（API v0.3 §6）：
 * 除 /api/admin/auth/login 与 /api/admin/auth/totp/verify 外，
 * 所有 /api/admin/** 接口均强制校验 MySQL admin_session 且 totp_verified = 1。
 */
@Component
public class AdminAuthInterceptor implements HandlerInterceptor {

    public static final String ATTR_ADMIN_PRINCIPAL = "shop.admin.principal";

    private final AdminAuthService adminAuthService;

    public AdminAuthInterceptor(AdminAuthService adminAuthService) {
        this.adminAuthService = adminAuthService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        if ("/api/admin/auth/login".equals(path) || "/api/admin/auth/totp/verify".equals(path)) {
            return true;
        }
        String token = extractSessionCookie(request);
        AdminAuthService.AdminPrincipal principal = adminAuthService.authenticate(token);
        request.setAttribute(ATTR_ADMIN_PRINCIPAL, principal);
        return true;
    }

    public static String extractSessionCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (AdminAuthService.SESSION_COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    public static AdminAuthService.AdminPrincipal currentPrincipal(HttpServletRequest request) {
        return (AdminAuthService.AdminPrincipal) request.getAttribute(ATTR_ADMIN_PRINCIPAL);
    }

    public static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }
}
