package com.enterprise.messagecenter.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 哈希与编码工具。
 */
public final class HashUtils {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HashUtils() {
    }

    /** 小写十六进制 SHA-256，长度恒为 64。 */
    public static String sha256Hex(String input) {
        return sha256Hex(input == null ? new byte[0] : input.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return toHex(digest.digest(input == null ? new byte[0] : input));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    /**
     * 构造幂等键：sha256(sceneCode|tenantId|bizId)。
     * tenantId 为空时占位为空串，保证同一 bizId 在全局维度唯一。
     */
    public static String dedupKey(String sceneCode, String tenantId, String bizId) {
        String tenant = tenantId == null ? "" : tenantId;
        return sha256Hex(sceneCode + "|" + tenant + "|" + bizId);
    }
}
