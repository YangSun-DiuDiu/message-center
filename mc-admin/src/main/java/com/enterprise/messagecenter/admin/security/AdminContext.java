package com.enterprise.messagecenter.admin.security;

import com.enterprise.messagecenter.domain.enums.AdminRole;

/**
 * 当前管理员上下文。
 */
public final class AdminContext {

    private static final ThreadLocal<AdminContext> HOLDER = new ThreadLocal<>();

    private final String username;
    private final AdminRole role;
    private final String clientIp;

    public AdminContext(String username, AdminRole role, String clientIp) {
        this.username = username;
        this.role = role;
        this.clientIp = clientIp;
    }

    public static void set(AdminContext context) {
        HOLDER.set(context);
    }

    public static AdminContext current() {
        return HOLDER.get();
    }

    public static String currentUsername() {
        AdminContext ctx = HOLDER.get();
        return ctx == null ? "system" : ctx.username;
    }

    public static void clear() {
        HOLDER.remove();
    }

    public String getUsername() {
        return username;
    }

    public AdminRole getRole() {
        return role;
    }

    public String getClientIp() {
        return clientIp;
    }
}
