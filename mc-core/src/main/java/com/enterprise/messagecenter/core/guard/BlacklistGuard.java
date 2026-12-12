package com.enterprise.messagecenter.core.guard;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.auth.IpUtils;
import com.enterprise.messagecenter.domain.entity.Blacklist;
import com.enterprise.messagecenter.domain.mapper.BlacklistMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 黑名单校验（三级：SCENE > APP > GLOBAL，任一命中即拦截）。
 *
 * <p>本地缓存 30s。黑名单变更频率低但要求尽快生效，因此变更时主动广播失效。
 */
@Component
public class BlacklistGuard {

    private static final String GLOBAL_SCOPE_VALUE = "*";

    private final BlacklistMapper mapper;
    private final IpUtils ipUtils;
    private final Cache<String, ScopeRules> cache;

    public BlacklistGuard(BlacklistMapper mapper, IpUtils ipUtils, CacheEvictBus evictBus) {
        this.mapper = mapper;
        this.ipUtils = ipUtils;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(30))
                .maximumSize(5000)
                .build();
        evictBus.register((type, key) -> {
            if ("blacklist".equals(type)) {
                if ("*".equals(key)) {
                    cache.invalidateAll();
                } else {
                    cache.invalidate(key);
                }
            }
        });
    }

    /**
     * @return 命中的拦截原因，未命中返回 null
     */
    public String check(String appKey, String sceneCode, String receiveValue, String clientIp) {
        // 场景级优先，其次接入方级，最后全局
        if (sceneCode != null) {
            String hit = match("SCENE", sceneCode, receiveValue, clientIp);
            if (hit != null) {
                return "场景级黑名单命中: " + hit;
            }
        }
        if (appKey != null) {
            String hit = match("APP", appKey, receiveValue, clientIp);
            if (hit != null) {
                return "接入方级黑名单命中: " + hit;
            }
        }
        String hit = match("GLOBAL", GLOBAL_SCOPE_VALUE, receiveValue, clientIp);
        if (hit != null) {
            return "全局黑名单命中: " + hit;
        }
        return null;
    }

    private String match(String scopeType, String scopeValue, String receiveValue, String clientIp) {
        ScopeRules rules = cache.get(scopeType + ":" + scopeValue, this::load);
        if (rules == null) {
            return null;
        }
        if (receiveValue != null && !receiveValue.isBlank() && rules.receivers.contains(receiveValue)) {
            return "receiver=" + mask(receiveValue);
        }
        if (clientIp != null && !clientIp.isBlank()) {
            for (String rule : rules.ipRules) {
                if (rule.contains("/") ? ipUtils.isAllowed(clientIp, rule)
                        : rule.equals(clientIp)) {
                    return "ip=" + clientIp;
                }
            }
        }
        return null;
    }

    private ScopeRules load(String scopeKey) {
        int idx = scopeKey.indexOf(':');
        String scopeType = scopeKey.substring(0, idx);
        String scopeValue = scopeKey.substring(idx + 1);

        List<Blacklist> rows = mapper.selectList(new LambdaQueryWrapper<Blacklist>()
                .eq(Blacklist::getScopeType, scopeType)
                .eq(Blacklist::getScopeValue, scopeValue)
                .eq(Blacklist::getStatus, 1)
                .and(w -> w.isNull(Blacklist::getExpireAt)
                        .or().gt(Blacklist::getExpireAt, LocalDateTime.now())));

        Set<String> receivers = new HashSet<>();
        List<String> ipRules = new ArrayList<>();
        for (Blacklist row : rows) {
            if ("IP".equalsIgnoreCase(row.getListType())) {
                ipRules.add(row.getTargetValue());
            } else {
                receivers.add(row.getTargetValue());
            }
        }
        return new ScopeRules(receivers, ipRules);
    }

    private String mask(String value) {
        return value.length() > 7 ? value.substring(0, 3) + "****" : "****";
    }

    public void evict(String scopeType, String scopeValue) {
        cache.invalidate(scopeType + ":" + scopeValue);
    }

    public void evictAll() {
        cache.invalidateAll();
    }

    private record ScopeRules(Set<String> receivers, List<String> ipRules) {
    }
}
