package com.enterprise.messagecenter.infrastructure.redis;

/**
 * Redis key 命名规范。所有 key 以 mc: 开头，便于与同实例其他业务隔离。
 */
public final class RedisKeys {

    /** 幂等去重：mc:dedup:{sha256} -> messageId */
    public static final String DEDUP = "mc:dedup:";

    /** 防重放 nonce：mc:nonce:{appKey}:{nonce} */
    public static final String NONCE = "mc:nonce:";

    /** 限流：mc:rl:{scope}:{value} */
    public static final String RATE_LIMIT = "mc:rl:";

    /** 分布式锁：mc:lock:{name} */
    public static final String LOCK = "mc:lock:";

    /** 黑名单集合：mc:bl:{scopeType}:{scopeValue} */
    public static final String BLACKLIST = "mc:bl:";

    /** 微信 access_token：mc:wx:token:{appId} */
    public static final String WX_TOKEN = "mc:wx:token:";

    /** 缓存失效广播频道 */
    public static final String CACHE_EVICT_CHANNEL = "mc:cache:evict";

    private RedisKeys() {
    }

    public static String dedup(String dedupKey) {
        return DEDUP + dedupKey;
    }

    public static String nonce(String appKey, String nonce) {
        return NONCE + appKey + ":" + nonce;
    }

    public static String rateLimit(String scope, String value) {
        return RATE_LIMIT + scope + ":" + value;
    }

    public static String lock(String name) {
        return LOCK + name;
    }

    public static String blacklist(String scopeType, String scopeValue) {
        return BLACKLIST + scopeType + ":" + scopeValue;
    }

    public static String wxToken(String appId) {
        return WX_TOKEN + appId;
    }
}
