package com.enterprise.messagecenter.auth.web;

import com.enterprise.messagecenter.auth.AppContext;
import com.enterprise.messagecenter.auth.IpUtils;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * 对外接口的访问守卫。
 *
 * <p>平台已移除 AccessKey/AccessSecret 签名鉴权（不再校验 accessKey、时间戳、nonce 与签名），
 * 按<b>单租户</b>部署。本拦截器只做三件事：
 * <ol>
 *   <li>生成/透传 requestId，写入 MDC 与响应头，便于全链路追踪</li>
 *   <li>全局来源 IP 白名单校验 —— 这是移除签名后<b>仅剩的访问控制</b></li>
 *   <li>填充 {@link AppContext}（来源 IP、requestId），供审计与黑名单使用</li>
 * </ol>
 *
 * <p>注意：既然调用方不再需要凭证，任何能连上端口且不在白名单之外的客户端都能调用。
 * 部署时必须靠网络隔离（安全组 / 内网 / 前置网关）与 {@code mc.security.ip-whitelist} 兜底。
 */
@Component
public class AccessGuardInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AccessGuardInterceptor.class);

    public static final String HEADER_REQUEST_ID = "X-Request-Id";
    public static final String RESPONSE_REQUEST_ID = "X-Request-Id";

    private final IpUtils ipUtils;
    private final MessageCenterProperties properties;
    private final MessageCenterMetrics metrics;

    public AccessGuardInterceptor(IpUtils ipUtils, MessageCenterProperties properties,
                                  MessageCenterMetrics metrics) {
        this.ipUtils = ipUtils;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String requestId = resolveRequestId(request);
        MDC.put("requestId", requestId);
        response.setHeader(RESPONSE_REQUEST_ID, requestId);

        boolean passed = false;
        try {
            String clientIp = ipUtils.getClientIp(request);
            String whitelist = properties.getSecurity().getIpWhitelist();
            if (!ipUtils.isAllowed(clientIp, whitelist)) {
                metrics.recordAccessReject("ip_not_allowed");
                log.warn("request rejected by ip whitelist, ip={}, path={}, requestId={}",
                        clientIp, request.getRequestURI(), requestId);
                InterceptorResponses.writeError(response, ErrorCode.IP_NOT_ALLOWED,
                        "来源 IP 不在白名单内: " + clientIp, requestId);
                return false;
            }

            AppContext.set(new AppContext(clientIp, requestId));
            passed = true;
            return true;
        } finally {
            // Spring 在 preHandle 返回 false 时不会回调 afterCompletion，
            // 不在这里清理 requestId 会留在 Tomcat 工作线程的 MDC 上，
            // 被下一个复用该线程的请求继承。不用 MDC.clear()：会抹掉上游 filter 的键。
            if (!passed) {
                MDC.remove("requestId");
            }
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AppContext.clear();
        MDC.remove("requestId");
    }

    private String resolveRequestId(HttpServletRequest request) {
        String header = request.getHeader(HEADER_REQUEST_ID);
        if (header != null && !header.isBlank() && header.length() <= 64) {
            return header.trim();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }
}
