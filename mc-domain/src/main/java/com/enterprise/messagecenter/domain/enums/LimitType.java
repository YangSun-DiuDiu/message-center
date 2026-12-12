package com.enterprise.messagecenter.domain.enums;

/**
 * 限流粒度。QPS 用令牌桶，QPM/QPD 用固定窗口计数。
 */
public enum LimitType {
    QPS(1),
    QPM(60),
    QPD(86400);

    /** 折算为秒的窗口长度 */
    private final int windowSeconds;

    LimitType(int windowSeconds) {
        this.windowSeconds = windowSeconds;
    }

    public int getWindowSeconds() {
        return windowSeconds;
    }

    public static LimitType of(String value) {
        if (value == null || value.isBlank()) {
            return QPS;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return QPS;
        }
    }
}
