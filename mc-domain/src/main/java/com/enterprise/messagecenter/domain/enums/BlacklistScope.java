package com.enterprise.messagecenter.domain.enums;

/**
 * 黑名单作用域。匹配优先级 SCENE > APP > GLOBAL，任一命中即拒绝。
 */
public enum BlacklistScope {
    GLOBAL,
    APP,
    SCENE;

    public static BlacklistScope of(String value) {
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
