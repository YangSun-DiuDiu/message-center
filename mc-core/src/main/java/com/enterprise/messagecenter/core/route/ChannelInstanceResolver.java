package com.enterprise.messagecenter.core.route;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.mapper.ChannelInstanceMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 渠道实例查询。凭证配置高频读取，必须走缓存；配置变更通过广播失效。
 */
@Component
public class ChannelInstanceResolver {

    private final Cache<String, Optional<ChannelInstance>> cache;
    private final ChannelInstanceMapper mapper;

    public ChannelInstanceResolver(ChannelInstanceMapper mapper, CacheEvictBus evictBus) {
        this.mapper = mapper;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(500)
                .build();
        evictBus.register((type, key) -> {
            if ("channel".equals(type)) {
                if ("*".equals(key)) {
                    cache.invalidateAll();
                } else {
                    cache.invalidate(key);
                }
            }
        });
    }

    public Optional<ChannelInstance> get(String instanceCode) {
        if (instanceCode == null) {
            return Optional.empty();
        }
        return cache.get(instanceCode, code -> Optional.ofNullable(
                mapper.selectOne(new LambdaQueryWrapper<ChannelInstance>()
                        .eq(ChannelInstance::getInstanceCode, code)
                        .last("LIMIT 1"))));
    }

    public void evict(String instanceCode) {
        cache.invalidate(instanceCode);
    }

    public void evictAll() {
        cache.invalidateAll();
    }
}
