package com.enterprise.messagecenter.auth.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 缓存 /api/** 的请求体，供签名校验使用。
 * <p>放在过滤器链最前端，确保 DispatcherServlet 拿到的已是可重复读取的包装对象。
 */
@Component
@Order(1)
public class CachedBodyFilter extends OncePerRequestFilter {

    /** 与 server.max-http-request-header-size / 网关限制保持一致，防止大报文占满内存 */
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null || !path.startsWith("/api/")) {
            return true;
        }
        String contentType = request.getContentType();
        return contentType == null || !contentType.toLowerCase().contains("json");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"400002\",\"message\":\"request body too large\"}");
            return;
        }
        CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(request, body);
        filterChain.doFilter(wrapped, response);
    }
}
