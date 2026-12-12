package com.enterprise.messagecenter.common;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感信息脱敏工具。
 * <p>所有对外展示、日志输出、落库快照的敏感数据都必须经过本类处理。
 */
public final class SensitiveMasker {

    private static final String MASK = "****";

    /** 中国大陆手机号（可带 +86 / 86 前缀），做全局兜底替换用 */
    private static final Pattern MOBILE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+?86)?(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("([A-Za-z0-9._%+-])([A-Za-z0-9._%+-]*)@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    private SensitiveMasker() {
    }

    /** 13800138000 -> 138****8000 */
    public static String maskMobile(String mobile) {
        if (mobile == null || mobile.isEmpty()) {
            return mobile;
        }
        String digits = mobile.startsWith("+") ? mobile.substring(1) : mobile;
        if (digits.length() < 7) {
            return MASK;
        }
        int keepTail = 4;
        int keepHead = digits.length() > 11 ? digits.length() - 11 + 3 : 3;
        if (keepHead + keepTail >= digits.length()) {
            return MASK;
        }
        String prefix = mobile.startsWith("+") ? "+" : "";
        return prefix + digits.substring(0, keepHead) + MASK + digits.substring(digits.length() - keepTail);
    }

    /** zhangsan@example.com -> z***@example.com */
    public static String maskEmail(String email) {
        if (email == null || email.isEmpty()) {
            return email;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return MASK;
        }
        String local = email.substring(0, at);
        String domain = email.substring(at);
        if (local.length() <= 1) {
            return "*" + domain;
        }
        return local.charAt(0) + "***" + domain;
    }

    /** oABC1234567890xyz -> oABC12****xyz */
    public static String maskOpenId(String openId) {
        if (openId == null || openId.length() <= 10) {
            return MASK;
        }
        return openId.substring(0, 6) + MASK + openId.substring(openId.length() - 3);
    }

    /** u_10086 -> u_1**** */
    public static String maskUserId(String userId) {
        if (userId == null || userId.isEmpty()) {
            return userId;
        }
        if (userId.length() <= 3) {
            return MASK;
        }
        return userId.substring(0, 3) + MASK;
    }

    /** abcdefghijklmnop -> abc***nop */
    public static String maskSecret(String secret) {
        if (secret == null || secret.length() <= 6) {
            return MASK;
        }
        return secret.substring(0, 3) + "***" + secret.substring(secret.length() - 3);
    }

    /** 按接收人类型自动选择脱敏策略 */
    public static String maskByReceiveType(String receiveType, String value) {
        if (receiveType == null || value == null) {
            return value;
        }
        return switch (receiveType.toUpperCase()) {
            case "MOBILE" -> maskMobile(value);
            case "EMAIL" -> maskEmail(value);
            case "OPENID" -> maskOpenId(value);
            case "USER_ID" -> maskUserId(value);
            default -> MASK;
        };
    }

    /**
     * 兜底脱敏：对任意文本中的手机号、邮箱做正则替换。
     * 用于渠道响应报文、异常堆栈等无法结构化处理的场景。
     */
    public static String maskAll(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = MOBILE_PATTERN.matcher(text).replaceAll("$1****$3");
        Matcher m = EMAIL_PATTERN.matcher(result);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String head = m.group(1);
            String domain = m.group(3);
            m.appendReplacement(sb, Matcher.quoteReplacement(head + "***@" + domain));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
