package com.enterprise.messagecenter.auth;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * IP 工具：取真实客户端 IP、校验白名单（支持 CIDR）。
 */
@Component
public class IpUtils {

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    /**
     * 取真实 IP。优先 X-Forwarded-For 首个地址（最接近客户端），其次 X-Real-IP。
     * <p>前提：网关/Nginx 已正确设置这些头且不可被外部伪造覆盖。
     */
    public String getClientIp(jakarta.servlet.http.HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String first = xff.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * 白名单校验。whitelist 为空表示不限；支持精确 IP 与 IPv4 CIDR。
     */
    public boolean isAllowed(String ip, String whitelist) {
        if (whitelist == null || whitelist.isBlank()) {
            return true;
        }
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String clientIp = normalize(ip);
        for (String item : whitelist.split(",")) {
            String rule = item.trim();
            if (rule.isEmpty()) {
                continue;
            }
            if (rule.contains("/")) {
                if (matchCidr(clientIp, rule)) {
                    return true;
                }
            } else if (normalize(rule).equals(clientIp)) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String ip) {
        String v = ip.trim();
        if (v.startsWith("::ffff:")) {
            v = v.substring(7);
        }
        if ("0:0:0:0:0:0:0:1".equals(v) || "::1".equals(v)) {
            return "127.0.0.1";
        }
        return v;
    }

    private boolean matchCidr(String ip, String cidr) {
        if (!IPV4.matcher(ip).matches()) {
            return false;
        }
        String[] parts = cidr.split("/");
        if (parts.length != 2 || !IPV4.matcher(parts[0]).matches()) {
            return false;
        }
        try {
            int prefix = Integer.parseInt(parts[1]);
            if (prefix < 0 || prefix > 32) {
                return false;
            }
            long ipNum = ipv4ToLong(ip);
            long netNum = ipv4ToLong(parts[0]);
            long mask = prefix == 0 ? 0L : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
            return (ipNum & mask) == (netNum & mask);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private long ipv4ToLong(String ip) {
        String[] seg = ip.split("\\.");
        long result = 0;
        for (String s : seg) {
            result = (result << 8) | Integer.parseInt(s);
        }
        return result;
    }

    /** SSRF 防护：判断是否内网地址 */
    public boolean isPrivateAddress(String ip) {
        if (ip == null) {
            return true;
        }
        String v = normalize(ip);
        if ("127.0.0.1".equals(v) || "0.0.0.0".equals(v)) {
            return true;
        }
        if (!IPV4.matcher(v).matches()) {
            // IPv6 回环、链路本地、ULA
            return v.startsWith("::1") || v.startsWith("fe80") || v.startsWith("fc") || v.startsWith("fd");
        }
        long num = ipv4ToLong(v);
        return (num & 0xFF000000L) == 0x0A000000L        // 10.0.0.0/8
                || (num & 0xFFF00000L) == 0xAC100000L     // 172.16.0.0/12
                || (num & 0xFFFF0000L) == 0xC0A80000L     // 192.168.0.0/16
                || (num & 0xFFFF0000L) == 0xA9FE0000L     // 169.254.0.0/16
                || (num & 0xFF000000L) == 0x7F000000L;    // 127.0.0.0/8
    }

    public void assertAllowed(String ip, String whitelist) {
        if (!isAllowed(ip, whitelist)) {
            throw new BizException(ErrorCode.IP_NOT_ALLOWED, "来源 IP " + ip + " 不在白名单内");
        }
    }
}
