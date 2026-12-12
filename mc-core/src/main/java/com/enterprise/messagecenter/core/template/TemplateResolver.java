package com.enterprise.messagecenter.core.template;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.TemplateStatus;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 模板解析：按 (sceneCode, channelType) 取当前生效版本。
 *
 * <p>版本选择顺序：ACTIVE → GRAY（命中灰度规则时优先）。Phase 1 未实现灰度分流，
 * 但保留结构，Phase 2 只需在此处补 grayRule 命中判断。
 */
@Component
public class TemplateResolver {

    private static final Logger log = LoggerFactory.getLogger(TemplateResolver.class);

    private final Cache<String, Optional<Template>> cache;
    private final TemplateMapper templateMapper;

    public TemplateResolver(TemplateMapper templateMapper, CacheEvictBus evictBus) {
        this.templateMapper = templateMapper;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(5000)
                .build();
        evictBus.register((type, key) -> {
            if ("template".equals(type)) {
                if ("*".equals(key)) {
                    cache.invalidateAll();
                } else {
                    cache.invalidate(key);
                }
            }
        });
    }

    public Optional<Template> resolve(String sceneCode, String channelType) {
        String key = sceneCode + ":" + channelType;
        return cache.get(key, k -> Optional.ofNullable(loadActive(sceneCode, channelType)));
    }

    /**
     * 不走缓存，直接从库读。管理台预览与测试需要拿到最新数据。
     */
    public Optional<Template> resolveFresh(String sceneCode, String channelType) {
        return Optional.ofNullable(loadActive(sceneCode, channelType));
    }

    private Template loadActive(String sceneCode, String channelType) {
        LocalDateTime now = LocalDateTime.now();
        List<Template> candidates = templateMapper.selectList(new LambdaQueryWrapper<Template>()
                .eq(Template::getSceneCode, sceneCode)
                .eq(Template::getChannelType, channelType)
                .eq(Template::getStatus, TemplateStatus.ACTIVE.name())
                .orderByDesc(Template::getVersion));
        for (Template template : candidates) {
            if (template.getEffectiveAt() == null || !template.getEffectiveAt().isAfter(now)) {
                return template;
            }
        }
        if (!candidates.isEmpty()) {
            log.debug("template found but not yet effective, scene={}, channel={}", sceneCode, channelType);
        }
        return null;
    }

    public void evict(String sceneCode) {
        cache.asMap().keySet().removeIf(key -> key.startsWith(sceneCode + ":"));
    }

    public void evict(String sceneCode, String channelType) {
        cache.invalidate(sceneCode + ":" + channelType);
    }

    public void evictAll() {
        cache.invalidateAll();
    }
}
