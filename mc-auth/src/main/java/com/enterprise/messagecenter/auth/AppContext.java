package com.enterprise.messagecenter.auth;

/**
 * 请求上下文。由 {@code AccessGuardInterceptor} 在 preHandle 填充，afterCompletion 清理。
 *
 * <p>平台已移除 AccessKey/AccessSecret 签名鉴权、按单租户部署，因此上下文里
 * <b>不再有接入方身份</b>，只保留请求维度的信息（来源 IP、requestId），
 * 供审计落库、黑名单 IP 规则与日志检索使用。
 */
public final class AppContext {

    private static final ThreadLocal<AppContext> HOLDER = new ThreadLocal<>();

    private final String clientIp;
    private final String requestId;

    public AppContext(String clientIp, String requestId) {
        this.clientIp = clientIp;
        this.requestId = requestId;
    }

    public static void set(AppContext context) {
        HOLDER.set(context);
    }

    public static AppContext current() {
        return HOLDER.get();
    }

    public static String currentClientIp() {
        AppContext ctx = HOLDER.get();
        return ctx == null ? null : ctx.clientIp;
    }

    public static String currentRequestId() {
        AppContext ctx = HOLDER.get();
        return ctx == null ? null : ctx.requestId;
    }

    public static void clear() {
        HOLDER.remove();
    }

    public String getClientIp() {
        return clientIp;
    }

    public String getRequestId() {
        return requestId;
    }
}
