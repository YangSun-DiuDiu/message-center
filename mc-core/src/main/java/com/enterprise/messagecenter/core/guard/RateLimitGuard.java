package com.enterprise.messagecenter.core.guard;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.domain.entity.RateLimitRule;
import com.enterprise.messagecenter.domain.enums.LimitType;
import com.enterprise.messagecenter.domain.mapper.RateLimitRuleMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import com.enterprise.messagecenter.infrastructure.redis.RedisRateLimiter;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 三级限流：全局 → 场景 → 渠道实例。
 *
 * <p>为什么三级都要有：只有全局限流时，一个系统的告警风暴会耗尽短信通道配额，
 * 导致验证码发不出去——这是最典型的生产事故形态。场景限流把「验证码」和「告警」
 * 隔离开，渠道限流保护第三方配额。
 *
 * <p>平台已改为单租户：原「接入方」维度保留为 scope=APP、scope_value=tenant-name，
 * 这样 {@code t_rate_limit_rule} 与既有管理端配置无需迁移。
 */
@Component
public class RateLimitGuard {

    private final RateLimitRuleMapper ruleMapper;
    private final RedisRateLimiter limiter;
    private final MessageCenterMetrics metrics;
    private final Cache<String, List<RateLimitRule>> ruleCache;

    public RateLimitGuard(RateLimitRuleMapper ruleMapper, RedisRateLimiter limiter,
                          MessageCenterMetrics metrics, CacheEvictBus evictBus) {
        this.ruleMapper = ruleMapper;
        this.limiter = limiter;
        this.metrics = metrics;
        this.ruleCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(30))
                .maximumSize(5000)
                .build();
        evictBus.register((type, key) -> {
            if ("ratelimit".equals(type)) {
                ruleCache.invalidateAll();
            }
        });
    }

    public void checkApp(String appKey, int defaultQps) {
        List<RateLimitRule> rules = rules("APP", appKey);
        if (rules.isEmpty() && defaultQps > 0) {
            boolean allowed = limiter.tryAcquireToken(
                    RedisKeys.rateLimit("app", appKey), defaultQps, defaultQps);
            if (!allowed) {
                metrics.recordRateLimitHit("app", appKey);
                throw new BizException(ErrorCode.APP_RATE_LIMITED,
                        "超过全局 QPS 上限 " + defaultQps);
            }
            return;
        }
        apply("APP", appKey, rules, ErrorCode.APP_RATE_LIMITED);
    }

    public void checkScene(String sceneCode) {
        apply("SCENE", sceneCode, rules("SCENE", sceneCode), ErrorCode.SCENE_RATE_LIMITED);
    }

    public void checkChannel(String instanceCode) {
        apply("CHANNEL", instanceCode, rules("CHANNEL", instanceCode), ErrorCode.CHANNEL_RATE_LIMITED);
    }

    private void apply(String scopeType, String scopeValue, List<RateLimitRule> rules, ErrorCode errorCode) {
        for (RateLimitRule rule : rules) {
            LimitType limitType = LimitType.of(rule.getLimitType());
            int threshold = rule.getThreshold() == null ? 0 : rule.getThreshold();
            if (threshold <= 0) {
                continue;
            }
            String key = RedisKeys.rateLimit(scopeType.toLowerCase() + ":" + limitType.name(), scopeValue);
            boolean allowed = switch (limitType) {
                case QPS -> limiter.tryAcquireToken(key, rule.effectiveBurst(), threshold);
                case QPM, QPD -> limiter.tryAcquireWindow(key, threshold, limitType.getWindowSeconds());
            };
            if (!allowed) {
                metrics.recordRateLimitHit(scopeType.toLowerCase(), scopeValue);
                throw new BizException(errorCode,
                        scopeType + " [" + scopeValue + "] 超过 " + limitType + " 上限 " + threshold);
            }
        }
    }

    private List<RateLimitRule> rules(String scopeType, String scopeValue) {
        if (scopeValue == null) {
            return List.of();
        }
        return ruleCache.get(scopeType + ":" + scopeValue, k -> ruleMapper.selectList(
                new LambdaQueryWrapper<RateLimitRule>()
                        .eq(RateLimitRule::getScopeType, scopeType)
                        .eq(RateLimitRule::getScopeValue, scopeValue)
                        .eq(RateLimitRule::getStatus, 1)));
    }

    public void evictAll() {
        ruleCache.invalidateAll();
    }
}
