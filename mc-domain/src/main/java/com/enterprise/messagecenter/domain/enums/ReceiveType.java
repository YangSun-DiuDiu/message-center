package com.enterprise.messagecenter.domain.enums;

import java.util.regex.Pattern;

/**
 * 接收人类型。决定校验规则与渠道能力匹配。
 */
public enum ReceiveType {

    MOBILE("手机号"),
    OPENID("微信 openid"),
    EMAIL("邮箱"),
    USER_ID("内部用户 ID");

    /** 中国大陆手机号或 E.164 */
    private static final Pattern MOBILE_PATTERN =
            Pattern.compile("^(\\+?86)?1[3-9]\\d{9}$|^\\+[1-9]\\d{7,14}$");

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    /** 微信 openid/unionid 合法字符集 */
    private static final Pattern OPENID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    private static final Pattern USER_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_.@-]{1,64}$");

    private final String description;

    ReceiveType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /** 格式校验。只校验"能不能发"，不校验"这个人是否存在"——后者属于业务方职责。 */
    public boolean isValidValue(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String v = value.trim();
        return switch (this) {
            case MOBILE -> MOBILE_PATTERN.matcher(v).matches();
            case EMAIL -> EMAIL_PATTERN.matcher(v).matches();
            case OPENID -> OPENID_PATTERN.matcher(v).matches();
            case USER_ID -> USER_ID_PATTERN.matcher(v).matches();
        };
    }

    public static ReceiveType of(String value) {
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
