package com.enterprise.messagecenter.core.accept;

/**
 * 幂等命中。不是错误——对调用方应返回原消息的结果。
 * <p>单独定义异常是为了让 service 能区分「需要释放 Redis 占位的失败」与「幂等命中」。
 */
public class IdempotentHitException extends RuntimeException {

    private final String messageId;

    public IdempotentHitException(String messageId) {
        super("duplicated request, existing messageId=" + messageId);
        this.messageId = messageId;
    }

    public String getMessageId() {
        return messageId;
    }
}
