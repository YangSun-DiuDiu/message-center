package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.accept.IdempotentHitException;
import com.enterprise.messagecenter.core.guard.IdempotentService;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 4：幂等去重。
 * <p>放在限流之前：重复请求不该消耗调用方的配额。
 * <p>这里只是 Redis 快筛，DB 唯一索引（uk_dedup）才是最终防线。
 */
@Component
@Order(40)
public class IdempotentHandler implements AcceptHandler {

    private static final int DEFAULT_DEDUP_TTL_SEC = 86400;

    private final IdempotentService idempotentService;
    private final MessageCenterMetrics metrics;

    public IdempotentHandler(IdempotentService idempotentService, MessageCenterMetrics metrics) {
        this.idempotentService = idempotentService;
        this.metrics = metrics;
    }

    @Override
    public void handle(AcceptContext context) {
        if (context.isForced()) {
            return;
        }
        int ttl = context.getScene() != null && context.getScene().getDedupWindowSeconds() != null
                ? context.getScene().getDedupWindowSeconds()
                : DEFAULT_DEDUP_TTL_SEC;

        boolean acquired = idempotentService.tryAcquire(
                context.getDedupKey(), context.getMessageId(), ttl);
        if (acquired) {
            return;
        }

        String existingMessageId = idempotentService.getMessageId(context.getDedupKey());
        if (existingMessageId == null || existingMessageId.isBlank()) {
            // Redis 刚过期但 SETNX 失败（极小概率），覆盖后继续
            idempotentService.overwrite(context.getDedupKey(), context.getMessageId(), ttl);
            return;
        }
        metrics.recordIdempotentHit(context.appKey(), context.sceneCode());
        throw new IdempotentHitException(existingMessageId);
    }
}
