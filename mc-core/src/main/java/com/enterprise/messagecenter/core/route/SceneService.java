package com.enterprise.messagecenter.core.route;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.domain.entity.AppScene;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.mapper.AppSceneMapper;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 场景与授权查询。
 * <p>缓存 60s + Redis 广播失效；授权关系变更最迟 60s 生效，可接受（授权是低频管理操作）。
 */
@Component
public class SceneService {

    private final Cache<String, Optional<Scene>> sceneCache;
    private final Cache<String, Boolean> authCache;

    private final SceneMapper sceneMapper;
    private final AppSceneMapper appSceneMapper;

    public SceneService(SceneMapper sceneMapper, AppSceneMapper appSceneMapper, CacheEvictBus evictBus) {
        this.sceneMapper = sceneMapper;
        this.appSceneMapper = appSceneMapper;
        this.sceneCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(5000)
                .build();
        this.authCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(30))
                .maximumSize(20000)
                .build();
        evictBus.register((type, key) -> {
            if ("scene".equals(type)) {
                if ("*".equals(key)) {
                    sceneCache.invalidateAll();
                    authCache.invalidateAll();
                } else {
                    sceneCache.invalidate(key);
                    authCache.invalidateAll();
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

    /** 授权校验：这是平台唯一的权限边界，SQL 必须带 app_key 条件 */
    public boolean isAuthorized(String appKey, String sceneCode) {
        if (appKey == null || sceneCode == null) {
            return false;
        }
        String key = appKey + ":" + sceneCode;
        return authCache.get(key, k -> {
            Long count = appSceneMapper.selectCount(new LambdaQueryWrapper<AppScene>()
                    .eq(AppScene::getAppKey, appKey)
                    .eq(AppScene::getSceneCode, sceneCode)
                    .eq(AppScene::getStatus, 1));
            return count != null && count > 0;
        });
    }

    public void evict(String sceneCode) {
        if (sceneCode != null) {
            sceneCache.invalidate(sceneCode);
        }
        authCache.invalidateAll();
    }

    public void evictAll() {
        sceneCache.invalidateAll();
        authCache.invalidateAll();
    }
}
