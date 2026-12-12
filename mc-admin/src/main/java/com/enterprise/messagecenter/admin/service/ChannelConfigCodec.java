package com.enterprise.messagecenter.admin.service;

import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.infrastructure.crypto.AesGcmCipher;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 渠道配置里敏感字段的加解密与展示脱敏。
 *
 * <p>为什么必须加密而不是哈希：调用第三方要用明文（AppSecret 参与网关签名），
 * 哈希不可逆就发不出消息。所以传输/存储用 AES-GCM 密文，展示用掩码，
 * 明文只在一次发送调用期间存在于内存。
 */
@Component
public class ChannelConfigCodec {

    /** 命中即视为敏感字段（小写全量匹配或后缀匹配，兼容 wechatAppSecret 这类命名） */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "accesskeysecret", "appsecret", "corpsecret", "secret", "password", "pwd",
            "token", "aeskey", "encodingaeskey", "privatekey", "authtoken", "apikey",
            "agentsecret", "signkey", "webhooktoken");

    /** 前端回传该占位值表示"这个密钥不改"，避免掩码值被当成新密钥写库 */
    public static final String UNCHANGED_MARKER = "__UNCHANGED__";

    public static final String MASK = "******";

    private final AesGcmCipher cipher;

    public ChannelConfigCodec(AesGcmCipher cipher) {
        this.cipher = cipher;
    }

    /**
     * 入库前处理：敏感字段加密，未变更项保留原密文。
     *
     * @param incoming      前端提交的配置
     * @param existingJson  库中已有配置（可为 null）
     */
    public String encryptForStore(Map<String, Object> incoming, String existingJson) {
        Map<String, Object> existing = existingJson == null || existingJson.isBlank()
                ? new LinkedHashMap<>()
                : JsonUtils.parse(existingJson, new TypeReference<LinkedHashMap<String, Object>>() {
        });
        Map<String, Object> processed = process(incoming, existing);
        return JsonUtils.toJson(processed);
    }

    /**
     * 展示用：把 ENC(...) 替换成掩码。注意这里不调用解密——解密只应发生在上报调用前。
     */
    public String toMaskedJson(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return configJson;
        }
        Map<String, Object> raw = JsonUtils.parse(configJson,
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        if (raw == null) {
            return configJson;
        }
        return JsonUtils.toJson(maskNode(raw));
    }

    /**
     * 展示用（结构化）：直接返回可序列化为 JSON 对象的 Map，
     * 避免前端拿到一个"内容是 JSON 的字符串"还要二次 parse。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> toMaskedMap(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> raw = JsonUtils.parse(configJson,
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        return (Map<String, Object>) maskNode(raw);
    }

    /** 列出该配置里哪些字段是敏感字段，供前端渲染为密码框 */
    public List<String> sensitiveKeys(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return List.of();
        }
        Map<String, Object> raw = JsonUtils.parse(configJson,
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        if (raw == null) {
            return List.of();
        }
        return raw.keySet().stream().filter(ChannelConfigCodec::isSensitive).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> process(Map<String, Object> incoming, Map<String, Object> existing) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (incoming == null) {
            return out;
        }
        incoming.forEach((key, value) -> {
            if (value instanceof Map<?, ?> nested) {
                Object existingNested = existing == null ? null : existing.get(key);
                Map<String, Object> existingMap = existingNested instanceof Map<?, ?> m
                        ? (Map<String, Object>) m : new LinkedHashMap<>();
                out.put(key, process((Map<String, Object>) nested, existingMap));
                return;
            }
            if (!isSensitive(key)) {
                out.put(key, value);
                return;
            }
            String str = value == null ? null : String.valueOf(value);
            if (str == null || str.isBlank() || UNCHANGED_MARKER.equals(str) || MASK.equals(str)) {
                // 保持原值：新对象里没有就直接沿用旧密文
                Object old = existing == null ? null : existing.get(key);
                if (old != null) {
                    out.put(key, old);
                }
                return;
            }
            if (AesGcmCipher.isEncrypted(str)) {
                // 已是密文（如运维直接改库/导入），原样保留
                out.put(key, str);
                return;
            }
            out.put(key, cipher.encrypt(str));
        });
        // 保留旧配置中本次未提交的键，避免部分更新把字段删掉
        if (existing != null) {
            existing.forEach((key, value) -> out.putIfAbsent(key, value));
        }
        return out;
    }

    private Object maskNode(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                String key = String.valueOf(k);
                if (v instanceof String str && AesGcmCipher.isEncrypted(str)) {
                    out.put(key, MASK);
                } else {
                    out.put(key, maskNode(v));
                }
            });
            return out;
        }
        if (node instanceof List<?> list) {
            return list.stream().map(this::maskNode).toList();
        }
        return node;
    }

    public static boolean isSensitive(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase();
        if (SENSITIVE_KEYS.contains(lower)) {
            return true;
        }
        return SENSITIVE_KEYS.stream().anyMatch(lower::endsWith);
    }
}
