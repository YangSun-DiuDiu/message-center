package com.enterprise.messagecenter.infrastructure.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 基于 Redis 的分布式锁，用于「多实例只有一个执行定时任务」这类场景。
 * <p>释放时用 Lua 比对 token，避免误删他人持有的锁。
 */
@Component
public class RedisDistributedLock {

    private static final String UNLOCK_LUA = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            else
              return 0
            end
            """;

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT =
            new DefaultRedisScript<>(UNLOCK_LUA, Long.class);

    private final StringRedisTemplate redis;

    public RedisDistributedLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 返回持有凭证；拿不到锁返回 null。 */
    public String tryLock(String name, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent(RedisKeys.lock(name), token, ttl);
        return Boolean.TRUE.equals(ok) ? token : null;
    }

    public void unlock(String name, String token) {
        if (token == null) {
            return;
        }
        redis.execute(UNLOCK_SCRIPT, List.of(RedisKeys.lock(name)), token);
    }

    /**
     * 拿锁执行业务，无论成败都释放。拿不到锁时返回 null（调用方跳过本次执行）。
     */
    public <T> T executeWithLock(String name, Duration ttl, Supplier<T> action) {
        String token = tryLock(name, ttl);
        if (token == null) {
            return null;
        }
        try {
            return action.get();
        } finally {
            unlock(name, token);
        }
    }
}
