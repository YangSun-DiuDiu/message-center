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
import java.util.concurrent.ThreadLocalRandom;

/**
 * 微信 access_token 管理。
 *
 * <p>token 有效期 7200s 且有调用频次限制，必须缓存并加锁刷新：
 * <ul>
 *   <li>缓存到 Redis，TTL = expires_in - 200s，提前过期避免临界点失效</li>
 *   <li>刷新用分布式锁，防止多实例并发刷新把当日配额打光</li>
 * </ul>
 *
 * <p><b>关于等锁</b>：{@link RedisDistributedLock#executeWithLock} 拿不到锁时直接返回 null
 * （不阻塞），这是为"定时任务只有一个实例执行"设计的语义——跳过本次即可。但 token 是
 * 强依赖：拿不到锁说明别的实例正在刷新，此时<b>不能</b>直接判失败，否则刷新窗口内并发到达
 * 的消息会全部落到 AUTH_ERROR（不可重试）而直接进死信。因此这里改为带截止时间的轮询：
 * 等锁 + 反复读缓存，超时才返回 TRANSIENT_ERROR 让调度层重试。
 *
 * <p><b>锁 TTL 必须大于单次 HTTP 调用的最坏耗时</b>（当前 connect 3s + read 6s = 9s），
 * 否则锁会在调用返回前过期，导致两个实例同时刷新。故取 15s。
 */
@Component
public class WechatTokenManager {

    private static final Logger log = LoggerFactory.getLogger(WechatTokenManager.class);
    private static final String TOKEN_URL =
            "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=%s&secret=%s";

    /** 大于 connectTimeout(3s) + readTimeout(6s)，见 ChannelHttpClientConfig */
    private static final Duration LOCK_TTL = Duration.ofSeconds(15);
    /** 等锁总时长；超过即返回瞬时失败，交给重试阶梯 */
    private static final long WAIT_BUDGET_MS = 3000L;
    private static final long POLL_MIN_MS = 50L;
    private static final long POLL_MAX_MS = 150L;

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
     * 获取 access_token。返回值区分永久/瞬时失败，调用方据此决定是否可重试。
     */
    public TokenFetch getToken(String appId, String appSecret) {
        String cached = readCache(appId);
        if (cached != null) {
            return TokenFetch.ok(cached);
        }

        long deadline = System.currentTimeMillis() + WAIT_BUDGET_MS;
        while (true) {
            TokenFetch fetched = lock.executeWithLock("wx:token:" + appId, LOCK_TTL, () -> {
                // 双重检查：可能在等锁期间已被其他实例刷新
                String again = readCache(appId);
                return again != null ? TokenFetch.ok(again) : refresh(appId, appSecret);
            });

            // 非 null 说明本次持锁并完成了刷新判定，成败都已定性，无需再等
            if (fetched != null) {
                return fetched;
            }

            // 为 null 说明没抢到锁：别的实例正在刷新，等它写缓存
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                log.warn("wechat token wait timeout, appId={}, budgetMs={}", appId, WAIT_BUDGET_MS);
                return TokenFetch.transientError("等待其他实例刷新 access_token 超时");
            }
            sleepQuietly(Math.min(remain, ThreadLocalRandom.current().nextLong(POLL_MIN_MS, POLL_MAX_MS)));

            String afterWait = readCache(appId);
            if (afterWait != null) {
                return TokenFetch.ok(afterWait);
            }
        }
    }

    /** 仅用于 token 失效后强制刷新，调用方需自行再次 getToken */
    public void invalidate(String appId) {
        redis.delete(RedisKeys.wxToken(appId));
    }

    private String readCache(String appId) {
        String cached = redis.opsForValue().get(RedisKeys.wxToken(appId));
        return cached == null || cached.isBlank() ? null : cached;
    }

    private TokenFetch refresh(String appId, String appSecret) {
        String url = String.format(TOKEN_URL,
                URLEncoder.encode(appId, StandardCharsets.UTF_8),
                URLEncoder.encode(appSecret, StandardCharsets.UTF_8));
        try {
            String response = restTemplate.getForObject(url, String.class);
            Map<String, Object> body = JsonUtils.parse(response, new TypeReference<Map<String, Object>>() {
            });
            if (body == null) {
                log.error("wechat token response is empty, appId={}", appId);
                return TokenFetch.transientError("微信 token 接口返回空响应");
            }

            Object token = body.get("access_token");
            if (token != null) {
                int expiresIn = body.get("expires_in") == null
                        ? 7200 : Integer.parseInt(String.valueOf(body.get("expires_in")));
                long ttl = Math.max(60, expiresIn - 200L);
                redis.opsForValue().set(RedisKeys.wxToken(appId), String.valueOf(token), Duration.ofSeconds(ttl));
                log.info("wechat token refreshed, appId={}, ttl={}s", appId, ttl);
                return TokenFetch.ok(String.valueOf(token));
            }

            int errcode = body.get("errcode") == null
                    ? -2 : Integer.parseInt(String.valueOf(body.get("errcode")));
            String errmsg = body.get("errmsg") == null ? "" : String.valueOf(body.get("errmsg"));
            log.error("wechat token refresh failed, appId={}, errcode={}, errmsg={}", appId, errcode, errmsg);

            // -1 系统繁忙、45009/45011 频次超限属临时性问题；
            // 其余（appId 不存在、appSecret 错误、IP 未白名单）重试也不会变
            if (errcode == -1 || errcode == 45009 || errcode == 45011) {
                return TokenFetch.transientError("微信 token 接口繁忙或超限: [" + errcode + "] " + errmsg);
            }
            return TokenFetch.permanent("微信 token 获取被拒: [" + errcode + "] " + errmsg
                    + "；请检查 appId/appSecret 与 IP 白名单");
        } catch (Exception e) {
            // 网络层异常一律视为瞬时：超时、连接被拒、DNS 抖动都能靠重试恢复
            log.error("wechat token refresh exception, appId={}", appId, e);
            return TokenFetch.transientError("微信 token 接口访问异常: " + e.getClass().getSimpleName());
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
