package com.enterprise.messagecenter.domain.enums;

/**
 * 黑名单/限流的作用对象类型。
 */
public enum ScopeType {
    GLOBAL,
    APP,
    SCENE,
    CHANNEL,
    TENANT;

    public static ScopeType of(String value) {
        if (value == null) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
