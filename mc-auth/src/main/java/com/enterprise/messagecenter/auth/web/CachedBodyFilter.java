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
 * 限制 /api/** 的 JSON 请求体大小，并把已读内容包装成可重复读取的 request。
 *
 * <p>历史用途是给签名校验提供完整报文；签名鉴权已移除，但 1MB 上限仍然必要——
 * 否则一个超大 body 就能把工作线程的内存打满。因此保留本过滤器，只做体积控制。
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
