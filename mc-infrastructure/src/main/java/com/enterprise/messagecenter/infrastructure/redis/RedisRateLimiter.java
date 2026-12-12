package com.enterprise.messagecenter.infrastructure.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 基于 Redis 的限流器。
 * <p>QPS 用令牌桶（允许突发），QPM/QPD 用固定窗口计数（语义更直观）。
 */
@Component
public class RedisRateLimiter {

    /**
     * 令牌桶 Lua：原子地"补令牌 → 判断 → 扣令牌"。
     * 返回 1 允许，0 拒绝。
     */
    private static final String TOKEN_BUCKET_LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local rate = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local requested = tonumber(ARGV[4])

            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local lastTs = tonumber(data[2])

            if tokens == nil then
              tokens = capacity
              lastTs = now
            end

            local delta = math.max(0, now - lastTs) / 1000
            tokens = math.min(capacity, tokens + delta * rate)

            local allowed = 0
            if tokens >= requested then
              tokens = tokens - requested
              allowed = 1
            end

            redis.call('HMSET', key, 'tokens', tostring(tokens), 'ts', tostring(now))
            local ttl = 1000
            if rate > 0 then
              ttl = math.ceil(capacity / rate * 1000) + 1000
            end
            redis.call('PEXPIRE', key, ttl)
            return allowed
            """;

    private static final DefaultRedisScript<Long> TOKEN_BUCKET_SCRIPT =
            new DefaultRedisScript<>(TOKEN_BUCKET_LUA, Long.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 令牌桶限流。
     *
     * @param key        限流键
     * @param capacity   桶容量（允许的最大突发）
     * @param ratePerSec 每秒补充的令牌数
     */
    public boolean tryAcquireToken(String key, int capacity, int ratePerSec) {
        if (capacity <= 0 || ratePerSec <= 0) {
            return true;
        }
        Long result = redis.execute(TOKEN_BUCKET_SCRIPT, List.of(key),
                String.valueOf(capacity),
                String.valueOf(ratePerSec),
                String.valueOf(System.currentTimeMillis()),
                "1");
        return result != null && result == 1L;
    }

    /**
     * 固定窗口计数限流。窗口按自然时间片划分，实现简单、语义清晰。
     */
    public boolean tryAcquireWindow(String key, int threshold, int windowSeconds) {
        if (threshold <= 0 || windowSeconds <= 0) {
            return true;
        }
        long slot = System.currentTimeMillis() / 1000 / windowSeconds;
        String windowKey = key + ":" + slot;
        Long count = redis.opsForValue().increment(windowKey);
        if (count != null && count == 1L) {
            redis.expire(windowKey, Duration.ofSeconds(windowSeconds + 2L));
        }
        return count != null && count <= threshold;
    }

    /**
     * 当前窗口已用量，供管理端展示"这个场景现在用到多少了"。
     *
     * @return 已用次数；无数据返回 0
     */
    public long currentWindowUsage(String key, int windowSeconds) {
        if (windowSeconds <= 0) {
            return 0;
        }
        long slot = System.currentTimeMillis() / 1000 / windowSeconds;
        String value = redis.opsForValue().get(key + ":" + slot);
        if (value == null) {
            return 0;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 令牌桶剩余令牌数。
     *
     * @return 剩余令牌；桶不存在（尚未请求或已过期）返回 -1
     */
    public double currentTokens(String key) {
        Object tokens = redis.opsForHash().get(key, "tokens");
        if (tokens == null) {
            return -1;
        }
        try {
            return Double.parseDouble(String.valueOf(tokens));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
