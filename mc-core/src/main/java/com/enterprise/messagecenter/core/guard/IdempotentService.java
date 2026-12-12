package com.enterprise.messagecenter.core.guard;

import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 幂等控制。
 *
 * <p><b>Redis 只是快速拦截，DB 唯一索引才是最终防线。</b>
 * Redis 可能被淘汰、主从延迟、甚至被清空，任何把唯一性完全托付给 Redis 的设计都是错的。
 *
 * <p>典型流程：
 * <pre>
 * 1. Redis SETNX dedupKey -> messageId   （命中则直接查回原消息）
 * 2. 落库；若触发 DuplicateKeyException，说明并发的另一个请求先落了库
 *    → 释放 Redis 占位 → 按 dedupKey 查原记录返回（对调用方表现为幂等成功）
 * </pre>
 */
@Component
public class IdempotentService {

    private final StringRedisTemplate redis;

    public IdempotentService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * @return true 表示抢到（首次受理），false 表示已存在
     */
    public boolean tryAcquire(String dedupKey, String messageId, int ttlSeconds) {
        Boolean ok = redis.opsForValue().setIfAbsent(
                RedisKeys.dedup(dedupKey), messageId, Duration.ofSeconds(Math.max(60, ttlSeconds)));
        return Boolean.TRUE.equals(ok);
    }

    public String getMessageId(String dedupKey) {
        return redis.opsForValue().get(RedisKeys.dedup(dedupKey));
    }

    /** 落库失败或发现 DB 已存在时回滚占位，避免误拦截后续合法请求 */
    public void release(String dedupKey, String messageId) {
        String current = getMessageId(dedupKey);
        if (messageId != null && messageId.equals(current)) {
            redis.delete(RedisKeys.dedup(dedupKey));
        }
    }

    public void overwrite(String dedupKey, String messageId, int ttlSeconds) {
        redis.opsForValue().set(RedisKeys.dedup(dedupKey), messageId,
                Duration.ofSeconds(Math.max(60, ttlSeconds)));
    }
}
