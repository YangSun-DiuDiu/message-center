package com.enterprise.messagecenter.auth;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * IP 工具：取真实客户端 IP、校验白名单（支持 CIDR）。
 *
 * <p><b>关于转发头</b>：{@code X-Forwarded-For} / {@code X-Real-IP} 是调用方可以随意伪造的，
 * 直接取用等于把 IP 白名单的决定权交给请求方。因此这里只在「TCP 对端本身是可信代理」时
 * 才解析转发链，并且从右往左跳过可信代理、取第一个不可信地址——最左侧那一段是客户端
 * 自己写进来的，不可信。
 *
 * <p>可信代理由 {@code mc.security.trusted-proxies} 配置；留空表示谁都不信，
 * 一律使用 {@code getRemoteAddr()}。
 */
@Component
public class IpUtils {

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private static final String HEADER_FORWARDED_FOR = "X-Forwarded-For";
    private static final String HEADER_REAL_IP = "X-Real-IP";

    private final MessageCenterProperties properties;

    public IpUtils(MessageCenterProperties properties) {
        this.properties = properties;
    }

    /**
     * 取真实 IP。
     *
     * <p>对端不是可信代理时，转发头一律忽略，返回 TCP 对端地址。
     * 对端是可信代理时，按 {@code X-Forwarded-For} 从右往左找第一个不可信地址；
     * 全部命可信代理（或没有该头）时回落 {@code X-Real-IP}、最后回落对端地址。
     */
    public String getClientIp(jakarta.servlet.http.HttpServletRequest request) {
        String remote = normalize(request.getRemoteAddr());
        if (!isTrustedProxy(remote)) {
            // 直连，或代理未登记：转发头可能是调用方伪造的，不能采信
            return remote;
        }

        String xff = request.getHeader(HEADER_FORWARDED_FOR);
        if (xff != null && !xff.isBlank()) {
            String[] hops = xff.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = normalize(hops[i]);
                if (hop.isEmpty()) {
                    continue;
                }
                if (isTrustedProxy(hop)) {
                    continue;
                }
                return hop;
            }
        }

        String realIp = request.getHeader(HEADER_REAL_IP);
        if (realIp != null && !realIp.isBlank()) {
            return normalize(realIp);
        }
        return remote;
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

    /** 是否登记为可信反向代理。未配置或解析不出地址时恒为 false（谁都不信）。 */
    public boolean isTrustedProxy(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        List<String> proxies = properties.getSecurity().getTrustedProxies();
        if (proxies == null || proxies.isEmpty()) {
            return false;
        }
        return isAllowed(normalize(ip), String.join(",", proxies));
    }

    private String normalize(String ip) {
        if (ip == null) {
            return "";
        }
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
