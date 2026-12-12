package com.enterprise.messagecenter.domain.enums;

/**
 * 模板生命周期状态。
 */
public enum TemplateStatus {

    /** 草稿，可自由编辑，不参与发送 */
    DRAFT,
    /** 灰度中，按 grayRuleJson 命中部分流量 */
    GRAY,
    /** 启用，该场景该渠道的当前生效版本 */
    ACTIVE,
    /** 已下线，保留可查可回滚 */
    OFFLINE;

    public static TemplateStatus of(String value) {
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
