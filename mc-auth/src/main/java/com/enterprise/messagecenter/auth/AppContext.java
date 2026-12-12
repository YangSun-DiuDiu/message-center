package com.enterprise.messagecenter.auth;

/**
 * 调用上下文。由签名拦截器在 preHandle 填充，afterCompletion 清理。
 * <p>业务代码通过 {@link #current()} 获取，禁止把 secret 传递到下层。
 */
public final class AppContext {

    private static final ThreadLocal<AppContext> HOLDER = new ThreadLocal<>();

    private final String appKey;
    private final String clientIp;
    private final String requestId;
    private final boolean forceSendAllowed;
    private final boolean mockEnabled;
    private final int qpsLimit;

    public AppContext(String appKey, String clientIp, String requestId,
                      boolean forceSendAllowed, boolean mockEnabled, int qpsLimit) {
        this.appKey = appKey;
        this.clientIp = clientIp;
        this.requestId = requestId;
        this.forceSendAllowed = forceSendAllowed;
        this.mockEnabled = mockEnabled;
        this.qpsLimit = qpsLimit;
    }

    public static void set(AppContext context) {
        HOLDER.set(context);
    }

    public static AppContext current() {
        return HOLDER.get();
    }

    public static String currentAppKey() {
        AppContext ctx = HOLDER.get();
        return ctx == null ? null : ctx.appKey;
    }

    public static void clear() {
        HOLDER.remove();
    }

    public String getAppKey() {
        return appKey;
    }

    public String getClientIp() {
        return clientIp;
    }

    public String getRequestId() {
        return requestId;
    }

    public boolean isForceSendAllowed() {
        return forceSendAllowed;
    }

    public boolean isMockEnabled() {
        return mockEnabled;
    }

    public int getQpsLimit() {
        return qpsLimit;
    }
}
