package com.enterprise.messagecenter.domain.enums;

/**
 * 管理员角色。
 * <p>VIEWER 只读；OPERATOR 可做消息与治理操作；ADMIN 可改配置与密钥。
 */
public enum AdminRole {

    VIEWER(0),
    OPERATOR(1),
    ADMIN(2);

    private final int level;

    AdminRole(int level) {
        this.level = level;
    }

    public int getLevel() {
        return level;
    }

    public boolean atLeast(AdminRole required) {
        return this.level >= required.level;
    }

    public static AdminRole of(String value) {
        if (value == null) {
            return VIEWER;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return VIEWER;
        }
    }
}
