package com.enterprise.messagecenter.core.route;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 场景查询。
 *
 * <p>平台已改为单租户并移除接入方鉴权，因此不再有「接入方 → 场景」授权关系
 * （{@code t_app_scene} 保留为历史数据与运营档案，不再参与任何判定）。
 * 缓存 60s + Redis 广播失效，场景启停最迟 60s 生效。
 */
@Component
public class SceneService {

    private final Cache<String, Optional<Scene>> sceneCache;
    private final SceneMapper sceneMapper;

    public SceneService(SceneMapper sceneMapper, CacheEvictBus evictBus) {
        this.sceneMapper = sceneMapper;
        this.sceneCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(5000)
                .build();
        evictBus.register((type, key) -> {
            if ("scene".equals(type)) {
                if ("*".equals(key)) {
                    sceneCache.invalidateAll();
                } else {
                    sceneCache.invalidate(key);
                }
            }
        });
    }

    public Optional<Scene> getScene(String sceneCode) {
        if (sceneCode == null) {
            return Optional.empty();
        }
        return sceneCache.get(sceneCode, code -> Optional.ofNullable(
                sceneMapper.selectOne(new LambdaQueryWrapper<Scene>()
                        .eq(Scene::getSceneCode, code)
                        .last("LIMIT 1"))));
    }

    public void evict(String sceneCode) {
        if (sceneCode != null) {
            sceneCache.invalidate(sceneCode);
        }
    }

    public void evictAll() {
        sceneCache.invalidateAll();
    }
}
