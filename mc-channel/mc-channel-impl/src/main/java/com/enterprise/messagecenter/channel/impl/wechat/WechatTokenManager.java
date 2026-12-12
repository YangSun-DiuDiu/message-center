package com.enterprise.messagecenter.channel.impl.wechat;

import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.infrastructure.redis.RedisDistributedLock;
import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * 微信 access_token 管理。
 *
 * <p>token 有效期 7200s 且有调用频次限制，必须缓存并加锁刷新：
 * <ul>
 *   <li>缓存到 Redis，TTL = expires_in - 200s，提前过期避免临界点失效</li>
 *   <li>刷新用分布式锁，防止多实例并发刷新把当日配额打光</li>
 * </ul>
 */
@Component
public class WechatTokenManager {

    private static final Logger log = LoggerFactory.getLogger(WechatTokenManager.class);
    private static final String TOKEN_URL =
            "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=%s&secret=%s";
    private static final Duration LOCK_TTL = Duration.ofSeconds(10);

    private final StringRedisTemplate redis;
    private final RestTemplate restTemplate;
    private final RedisDistributedLock lock;

    public WechatTokenManager(StringRedisTemplate redis,
                              @Qualifier("wechatRestTemplate") RestTemplate restTemplate,
                              RedisDistributedLock lock) {
        this.redis = redis;
        this.restTemplate = restTemplate;
        this.lock = lock;
    }

    /**
     * 获取 access_token。失败返回 null（调用方按 AUTH_ERROR 处理，不重试）。
     */
    public String getToken(String appId, String appSecret) {
        String cacheKey = RedisKeys.wxToken(appId);
        String cached = redis.opsForValue().get(cacheKey);
        if (cached != null && !cached.isBlank()) {
            return cached;
        }
        return lock.executeWithLock("wx:token:" + appId, LOCK_TTL, () -> {
            // 双重检查：可能在等锁期间已被其他实例刷新
            String again = redis.opsForValue().get(cacheKey);
            if (again != null && !again.isBlank()) {
                return again;
            }
            return refresh(appId, appSecret);
        });
    }

    public void invalidate(String appId) {
        redis.delete(RedisKeys.wxToken(appId));
    }

    private String refresh(String appId, String appSecret) {
        String url = String.format(TOKEN_URL,
                URLEncoder.encode(appId, StandardCharsets.UTF_8),
                URLEncoder.encode(appSecret, StandardCharsets.UTF_8));
        try {
            String response = restTemplate.getForObject(url, String.class);
            Map<String, Object> body = JsonUtils.parse(response, new TypeReference<Map<String, Object>>() {
            });
            if (body == null) {
                log.error("wechat token response is empty, appId={}", appId);
                return null;
            }
            Object token = body.get("access_token");
            if (token == null) {
                log.error("wechat token refresh failed, appId={}, errcode={}, errmsg={}",
                        appId, body.get("errcode"), body.get("errmsg"));
                return null;
            }
            int expiresIn = body.get("expires_in") == null ? 7200 : Integer.parseInt(String.valueOf(body.get("expires_in")));
            long ttl = Math.max(60, expiresIn - 200L);
            redis.opsForValue().set(RedisKeys.wxToken(appId), String.valueOf(token), Duration.ofSeconds(ttl));
            log.info("wechat token refreshed, appId={}, ttl={}s", appId, ttl);
            return String.valueOf(token);
        } catch (Exception e) {
            log.error("wechat token refresh exception, appId={}", appId, e);
            return null;
        }
    }
}
