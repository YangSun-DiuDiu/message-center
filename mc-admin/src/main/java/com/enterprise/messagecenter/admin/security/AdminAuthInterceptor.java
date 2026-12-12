package com.enterprise.messagecenter.admin.security;

import com.enterprise.messagecenter.auth.IpUtils;
import com.enterprise.messagecenter.auth.web.InterceptorResponses;
import com.enterprise.messagecenter.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理端鉴权拦截器。
 * <p>除登录接口外，/admin/** 全部要求 Bearer Token；方法上的 {@link RequireRole}
 * 声明最低角色要求。
 */
@Component
public class AdminAuthInterceptor implements HandlerInterceptor {

    private static final String AUTH_HEADER = "Authorization";
    private static final String BEARER = "Bearer ";

    private final JwtService jwtService;
    private final IpUtils ipUtils;

    public AdminAuthInterceptor(JwtService jwtService, IpUtils ipUtils) {
        this.jwtService = jwtService;
        this.ipUtils = ipUtils;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        if (path.startsWith("/admin/v1/auth/login")) {
            return true;
        }

        String header = request.getHeader(AUTH_HEADER);
        if (header == null || !header.startsWith(BEARER)) {
            InterceptorResponses.writeError(response, ErrorCode.SIGNATURE_MISMATCH,
                    "缺少 Authorization: Bearer <token>", null);
            return false;
        }
        JwtService.AdminPrincipal principal;
        try {
            principal = jwtService.parse(header.substring(BEARER.length()).trim());
        } catch (Exception e) {
            InterceptorResponses.writeError(response, ErrorCode.SIGNATURE_MISMATCH,
                    "token 无效或已过期", null);
            return false;
        }

        String clientIp = ipUtils.getClientIp(request);
        AdminContext.set(new AdminContext(principal.username(), principal.role(), clientIp));

        if (handler instanceof HandlerMethod handlerMethod) {
            RequireRole requireRole = handlerMethod.getMethodAnnotation(RequireRole.class);
            if (requireRole == null) {
                requireRole = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
            }
            if (requireRole != null && !principal.role().atLeast(requireRole.value())) {
                InterceptorResponses.writeError(response, ErrorCode.ADMIN_FORBIDDEN,
                        "需要 " + requireRole.value() + " 及以上角色", null);
                AdminContext.clear();
                return false;
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AdminContext.clear();
    }
}
