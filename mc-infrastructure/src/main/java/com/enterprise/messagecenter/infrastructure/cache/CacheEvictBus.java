package com.enterprise.messagecenter.infrastructure.cache;

import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * 本地缓存失效广播。
 * <p>凭证/场景/模板在各级模块用 Caffeine 缓存，管理台变更后通过 Redis Pub/Sub 通知所有实例清理。
 * <p>Redis 断连时本地缓存仍会在 TTL（60s）后自然过期，最长 60s 配置延迟，可接受——
 * 不回退到"每次查库"，避免打垮 DB。
 */
@Component
public class CacheEvictBus implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(CacheEvictBus.class);

    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer container;
    private final List<BiConsumer<String, String>> listeners = new CopyOnWriteArrayList<>();

    public CacheEvictBus(StringRedisTemplate redis, RedisMessageListenerContainer container) {
        this.redis = redis;
        this.container = container;
    }

    @PostConstruct
    public void init() {
        container.addMessageListener(this, new ChannelTopic(RedisKeys.CACHE_EVICT_CHANNEL));
    }

    /** 注册监听器，参数为 (type, key) */
    public void register(BiConsumer<String, String> listener) {
        listeners.add(listener);
    }

    /** 广播失效。type 取 app / scene / template，key 为对应业务键；key 为 * 表示全清。 */
    public void publish(String type, String key) {
        try {
            redis.convertAndSend(RedisKeys.CACHE_EVICT_CHANNEL, type + "|" + key);
        } catch (Exception e) {
            log.warn("cache evict publish failed, type={}, key={}", type, key, e);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        int idx = body.indexOf('|');
        if (idx <= 0) {
            return;
        }
        String type = body.substring(0, idx);
        String key = body.substring(idx + 1);
        for (BiConsumer<String, String> listener : listeners) {
            try {
                listener.accept(type, key);
            } catch (Exception e) {
                log.warn("cache evict listener failed, type={}, key={}", type, key, e);
            }
        }
    }
}
