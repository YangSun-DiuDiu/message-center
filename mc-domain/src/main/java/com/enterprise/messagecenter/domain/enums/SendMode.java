package com.enterprise.messagecenter.domain.enums;

/**
 * 发送模式。
 * <p>SYNC：平台同步调用渠道并返回结果（默认）。
 * ASYNC：校验通过即返回 202，后台异步发送。
 */
public enum SendMode {
    SYNC,
    ASYNC;

    public static SendMode of(String value) {
        if (value == null || value.isBlank()) {
            return SYNC;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return SYNC;
        }
    }
}
