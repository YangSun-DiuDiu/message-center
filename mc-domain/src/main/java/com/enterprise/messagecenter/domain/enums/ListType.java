package com.enterprise.messagecenter.domain.enums;

/**
 * 黑名单对象类型。
 */
public enum ListType {
    /** 接收人（手机号/邮箱/openid/userId） */
    RECEIVER,
    /** 来源 IP 或 CIDR */
    IP;

    public static ListType of(String value) {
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
