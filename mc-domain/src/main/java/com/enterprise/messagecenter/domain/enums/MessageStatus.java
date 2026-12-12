package com.enterprise.messagecenter.domain.enums;

/**
 * 消息状态机。
 *
 * <pre>
 * REJECTED (终态, 不入库或短保留)
 * ACCEPTED → SENDING → SUCCESS        (终态)
 *                    → FAILED         (终态, 不可重试)
 *                    → FAILED_RETRYABLE → SENDING → ... → DEAD_LETTER (终态)
 * </pre>
 */
public enum MessageStatus {

    /** 未通过校验：黑名单、限流、越权、参数错误 */
    REJECTED(false),
    /** 已受理，待发送 */
    ACCEPTED(false),
    /** 已抢占，正在调用渠道 */
    SENDING(false),
    /** 渠道受理成功。注意：不等于用户已收到 */
    SUCCESS(true),
    /** 不可重试的失败 */
    FAILED(true),
    /** 可重试失败，等待下次调度 */
    FAILED_RETRYABLE(false),
    /** 重试耗尽，需人工介入 */
    DEAD_LETTER(true),
    /** 业务方在重试间隙主动撤回 */
    CANCELLED(true);

    private final boolean terminal;

    MessageStatus(boolean terminal) {
        this.terminal = terminal;
    }

    public boolean isTerminal() {
        return terminal;
    }

    /** 是否应触发回调：仅终态且非 REJECTED */
    public boolean shouldCallback() {
        return terminal && this != REJECTED;
    }

    public static MessageStatus of(String value) {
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
