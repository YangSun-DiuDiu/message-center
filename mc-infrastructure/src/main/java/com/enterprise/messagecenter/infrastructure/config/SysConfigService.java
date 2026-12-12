package com.enterprise.messagecenter.infrastructure.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.entity.SysConfig;
import com.enterprise.messagecenter.domain.mapper.SysConfigMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 系统配置读取（t_sys_config）。
 * <p>运行期可变配置：MOCK 开关、重试阶梯、扫描批量等。本地缓存 30s，避免高频查库。
 */
@Component
public class SysConfigService {

    private static final Logger log = LoggerFactory.getLogger(SysConfigService.class);
    private static final Duration TTL = Duration.ofSeconds(30);

    public static final String MOCK_GLOBAL_ENABLED = "mock.global.enabled";
    public static final String REJECT_LOG_ENABLED = "reject.log.enabled";
    public static final String RETRY_LADDER_DEFAULT = "retry.ladder.default";
    public static final String CALLBACK_RETRY_LADDER = "callback.retry.ladder";
    public static final String SYNC_TIMEOUT_MS = "send.sync.timeout.ms";
    public static final String DISPATCH_SCAN_BATCH = "dispatch.scan.batch";
    public static final String DISPATCH_STUCK_TIMEOUT_SEC = "dispatch.stuck.timeout.sec";
    public static final String DEDUP_REDIS_TTL_SEC = "dedup.redis.ttl.sec";
    public static final String MESSAGE_RETENTION_DAYS = "message.retention.days";

    private final SysConfigMapper mapper;
    private final Map<String, CachedValue> cache = new ConcurrentHashMap<>();

    public SysConfigService(SysConfigMapper mapper) {
        this.mapper = mapper;
    }

    private record CachedValue(String value, long expireAt) {
        boolean expired() {
            return System.currentTimeMillis() > expireAt;
        }
    }

    public String getRaw(String key) {
        CachedValue cached = cache.get(key);
        if (cached != null && !cached.expired()) {
            return cached.value();
        }
        SysConfig config = mapper.selectOne(
                new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, key).last("LIMIT 1"));
        String value = config == null ? null : config.getConfigValue();
        if (value != null) {
            cache.put(key, new CachedValue(value, System.currentTimeMillis() + TTL.toMillis()));
        }
        return value;
    }

    public String getString(String key, String defaultValue) {
        String v = getRaw(key);
        return v == null || v.isBlank() ? defaultValue : v;
    }

    public int getInt(String key, int defaultValue) {
        String v = getRaw(key);
        if (v == null || v.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            log.warn("sys config {} value [{}] is not a valid int, fallback to {}", key, v, defaultValue);
            return defaultValue;
        }
    }

    public boolean getBool(String key, boolean defaultValue) {
        String v = getRaw(key);
        if (v == null || v.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(v.trim());
    }

    /** 解析形如 [60,300,900] 的整数数组；解析失败降级为默认值并打 ERROR。 */
    public List<Integer> getIntList(String key, List<Integer> defaultValue) {
        String v = getRaw(key);
        if (v == null || v.isBlank()) {
            return defaultValue;
        }
        try {
            List<Integer> parsed = JsonUtils.parse(v, new TypeReference<List<Integer>>() {
            });
            if (parsed == null || parsed.isEmpty()) {
                return defaultValue;
            }
            return parsed;
        } catch (Exception e) {
            log.error("sys config {} value [{}] parse failed, fallback to {}", key, v, defaultValue, e);
            return defaultValue;
        }
    }

    public void invalidate(String key) {
        cache.remove(key);
    }

    public void invalidateAll() {
        cache.clear();
    }

    public List<SysConfig> listAll() {
        return mapper.selectList(null);
    }

    public List<SysConfig> listAllSafe() {
        try {
            return listAll();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
