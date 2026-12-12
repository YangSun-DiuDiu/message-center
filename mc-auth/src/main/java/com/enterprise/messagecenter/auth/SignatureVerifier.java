package com.enterprise.messagecenter.auth;

import com.enterprise.messagecenter.common.HashUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;

/**
 * 签名算法 v1。
 *
 * <pre>
 * StringToSign =
 *     HTTP_METHOD       + "\n" +
 *     PATH              + "\n" +
 *     CanonicalQuery    + "\n" +
 *     LowerHex(SHA256(body)) + "\n" +
 *     X-MC-Timestamp    + "\n" +
 *     X-MC-Nonce
 *
 * Signature = Base64(HMAC-SHA256(accessSecret, StringToSign))
 * </pre>
 *
 * 注意：body 为空时也必须对空字节数组求摘要（e3b0c442...），否则 GET 请求无法验签。
 */
public final class SignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private SignatureVerifier() {
    }

    /**
     * 构造规范化查询串：按 key 的 ASCII 码升序（大写字母在小写前），
     * 多值按原顺序，空值保留 k=。
     */
    public static String canonicalQueryString(Map<String, String[]> params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        TreeMap<String, String[]> sorted = new TreeMap<>(params);
        StringBuilder sb = new StringBuilder();
        sorted.forEach((key, values) -> {
            if (values == null || values.length == 0) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append(key).append('=');
                return;
            }
            for (String value : values) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append(key).append('=').append(value == null ? "" : value);
            }
        });
        return sb.toString();
    }

    /**
     * 从原始 queryString 构造规范化串。
     * <p>使用原始（未解码）的 value，与客户端签名时的 URL 编码形式保持一致；
     * key 解码后用于排序。同名多值不支持（会以后者覆盖前者），接口设计中已避免。
     */
    public static String canonicalQueryString(jakarta.servlet.http.HttpServletRequest request) {
        String queryString = request.getQueryString();
        if (queryString == null || queryString.isEmpty()) {
            return "";
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (String pair : queryString.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            String rawKey = idx < 0 ? pair : pair.substring(0, idx);
            String rawValue = idx < 0 ? "" : pair.substring(idx + 1);
            String decodedKey = java.net.URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            sorted.put(decodedKey, rawValue);
        }
        StringBuilder sb = new StringBuilder();
        sorted.forEach((k, v) -> {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(k).append('=').append(v);
        });
        return sb.toString();
    }

    public static String buildStringToSign(String method, String path, String canonicalQuery,
                                           byte[] body, String timestamp, String nonce) {
        String bodyHash = HashUtils.sha256Hex(body == null ? new byte[0] : body);
        return method.toUpperCase() + "\n"
                + path + "\n"
                + (canonicalQuery == null ? "" : canonicalQuery) + "\n"
                + bodyHash + "\n"
                + timestamp + "\n"
                + nonce;
    }

    public static String sign(String secret, String stringToSign) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("hmac sha256 failed", e);
        }
    }

    /**
     * 常量时间比较，避免时序侧信道。
     */
    public static boolean verify(String secret, String stringToSign, String providedSignature) {
        if (secret == null || providedSignature == null) {
            return false;
        }
        String expected = sign(secret, stringToSign);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.getBytes(StandardCharsets.UTF_8));
    }
}
