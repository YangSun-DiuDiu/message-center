package com.enterprise.messagecenter.auth;

import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 防重放：nonce 在时间窗内不可重复。
 * <p>调用顺序必须是「先验签、再写 nonce」——否则攻击者可用随机 nonce 撑爆 Redis。
 */
@Component
public class NonceGuard {

    private final StringRedisTemplate redis;
    private final MessageCenterProperties properties;

    public NonceGuard(StringRedisTemplate redis, MessageCenterProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /**
     * @return true 表示首次使用（放行），false 表示重放
     */
    public boolean tryAcquire(String appKey, String nonce) {
        int ttl = properties.getSignature().getNonceTtlSec();
        Boolean ok = redis.opsForValue().setIfAbsent(
                RedisKeys.nonce(appKey, nonce), "1", Duration.ofSeconds(ttl));
        return Boolean.TRUE.equals(ok);
    }

    public boolean isTimestampValid(long timestampMs) {
        long windowMs = properties.getSignature().getTimestampWindowSec() * 1000L;
        return Math.abs(System.currentTimeMillis() - timestampMs) <= windowMs;
    }
}
