package com.enterprise.messagecenter.domain.enums;

/**
 * 模板变量类型。渲染前做严格转换，失败即拒绝。
 */
public enum VariableType {

    STRING,
    INT,
    DECIMAL,
    DATE,
    DATETIME,
    BOOL,
    ENUM;

    public static VariableType of(String value) {
        if (value == null || value.isBlank()) {
            return STRING;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return STRING;
        }
    }
}
