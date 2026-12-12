package com.enterprise.messagecenter.infrastructure.crypto;

import com.enterprise.messagecenter.common.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道配置加载器。
 * <p>把 t_channel_instance.config_json 中形如 {@code ENC(v2:aesgcm:...)} 的敏感值就地解密，
 * 解密后的明文只存活于本次发送调用期间，不写日志、不进缓存快照。
 */
@Component
public class ChannelConfigLoader {

    private final AesGcmCipher cipher;

    public ChannelConfigLoader(AesGcmCipher cipher) {
        this.cipher = cipher;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> load(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return new HashMap<>();
        }
        Map<String, Object> raw = JsonUtils.parse(configJson, new TypeReference<LinkedHashMap<String, Object>>() {
        });
        if (raw == null) {
            return new HashMap<>();
        }
        return (Map<String, Object>) decryptNode(raw);
    }

    private Object decryptNode(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), decryptNode(v)));
            return out;
        }
        if (node instanceof List<?> list) {
            return list.stream().map(this::decryptNode).toList();
        }
        if (node instanceof String str && AesGcmCipher.isEncrypted(str)) {
            return cipher.decrypt(str);
        }
        return node;
    }

    public static String getString(Map<String, Object> cfg, String key) {
        Object v = cfg.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public static String getString(Map<String, Object> cfg, String key, String defaultValue) {
        String v = getString(cfg, key);
        return v == null || v.isBlank() ? defaultValue : v;
    }

    public static int getInt(Map<String, Object> cfg, String key, int defaultValue) {
        Object v = cfg.get(key);
        if (v == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static boolean getBool(Map<String, Object> cfg, String key, boolean defaultValue) {
        Object v = cfg.get(key);
        if (v == null) {
            return defaultValue;
        }
        return Boolean.parseBoolean(String.valueOf(v));
    }
}
