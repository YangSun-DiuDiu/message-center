package com.enterprise.messagecenter.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.domain.entity.App;
import com.enterprise.messagecenter.domain.mapper.AppMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.enterprise.messagecenter.infrastructure.crypto.AesGcmCipher;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 接入方凭证缓存。
 * <p>60s TTL + Redis Pub/Sub 主动失效。密钥变更后其他实例最迟 60s 感知，
 * 期间旧密钥仍可用于验签——这与密钥轮换存在过渡期的设计一致。
 */
@Component
public class CredentialCache {

    private static final Logger log = LoggerFactory.getLogger(CredentialCache.class);

    private final Cache<String, Optional<AppCredential>> cache;
    private final AppMapper appMapper;
    private final AesGcmCipher cipher;

    public CredentialCache(AppMapper appMapper, AesGcmCipher cipher, CacheEvictBus evictBus) {
        this.appMapper = appMapper;
        this.cipher = cipher;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(2000)
                .build();
        evictBus.register((type, key) -> {
            if (!"app".equals(type)) {
                return;
            }
            if ("*".equals(key)) {
                cache.invalidateAll();
            } else {
                cache.invalidate(key);
            }
        });
    }

    public Optional<AppCredential> get(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return Optional.empty();
        }
        return cache.get(appKey, this::load);
    }

    public void evict(String appKey) {
        cache.invalidate(appKey);
    }

    public void evictAll() {
        cache.invalidateAll();
    }

    private Optional<AppCredential> load(String appKey) {
        try {
            App app = appMapper.selectOne(new LambdaQueryWrapper<App>()
                    .eq(App::getAppKey, appKey)
                    .last("LIMIT 1"));
            if (app == null) {
                return Optional.empty();
            }
            String secret = cipher.decrypt(app.getAppSecretCipher());
            String prevSecret = cipher.decrypt(app.getAppSecretPrevCipher());
            long prevExpireAt = app.getSecretRotateAt() == null
                    ? 0L
                    : app.getSecretRotateAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            return Optional.of(new AppCredential(
                    app.getAppKey(),
                    secret,
                    prevSecret,
                    prevExpireAt,
                    app.isEnabled(),
                    app.getIpWhitelist(),
                    app.canForceSend(),
                    app.isMockOn(),
                    app.getQpsLimit() == null ? 0 : app.getQpsLimit(),
                    app.getRecordRejectLog() == null || app.getRecordRejectLog() == 1
            ));
        } catch (Exception e) {
            log.error("load credential failed, appKey={}", appKey, e);
            return Optional.empty();
        }
    }
}
