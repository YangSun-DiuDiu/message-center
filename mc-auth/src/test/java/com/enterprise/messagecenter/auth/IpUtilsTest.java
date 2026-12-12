package com.enterprise.messagecenter.auth;

import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 取真实客户端 IP 与白名单匹配。
 *
 * <p>这里守的是一条安全边界：{@code X-Forwarded-For} 是调用方可写的请求头，
 * 只有当 TCP 对端本身是登记过的可信代理时才可采信，否则 IP 白名单形同虚设。
 */
class IpUtilsTest {

    private MessageCenterProperties properties;
    private IpUtils ipUtils;

    @BeforeEach
    void setUp() {
        properties = new MessageCenterProperties();
        ipUtils = new IpUtils(properties);
    }

    private MockHttpServletRequest request(String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    @Test
    @DisplayName("未配置可信代理时，伪造的 X-Forwarded-For 必须被忽略")
    void forgedForwardedForIsIgnoredByDefault() {
        MockHttpServletRequest request = request("203.0.113.9");
        request.addHeader("X-Forwarded-For", "10.1.2.3");
        request.addHeader("X-Real-IP", "10.1.2.3");

        assertEquals("203.0.113.9", ipUtils.getClientIp(request));
        assertFalse(ipUtils.isTrustedProxy("203.0.113.9"));
    }

    @Test
    @DisplayName("对端是可信代理时，取转发链最右侧的不可信地址")
    void usesRightmostUntrustedHopBehindTrustedProxy() {
        properties.getSecurity().setTrustedProxies(List.of("127.0.0.1", "10.0.0.0/8"));

        MockHttpServletRequest request = request("127.0.0.1");
        // 客户端自己伪造了 1.2.3.4，代理追加了真实来源 203.0.113.9
        request.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.9");

        assertEquals("203.0.113.9", ipUtils.getClientIp(request));
    }

    @Test
    @DisplayName("多级可信代理全部跳过")
    void skipsAllTrustedHops() {
        properties.getSecurity().setTrustedProxies(List.of("10.0.0.0/8"));

        MockHttpServletRequest request = request("10.0.0.1");
        request.addHeader("X-Forwarded-For", "198.51.100.7, 10.0.0.3, 10.0.0.2");

        assertEquals("198.51.100.7", ipUtils.getClientIp(request));
    }

    @Test
    @DisplayName("IPv4 映射地址归一化后可用于 CIDR 匹配")
    void normalizesIpv4MappedAddress() {
        properties.getSecurity().setTrustedProxies(List.of("127.0.0.1"));

        MockHttpServletRequest request = request("::ffff:127.0.0.1");
        request.addHeader("X-Forwarded-For", "192.0.2.44");

        assertEquals("192.0.2.44", ipUtils.getClientIp(request));
    }

    @Test
    @DisplayName("白名单：精确 IP、CIDR、空值不限")
    void whitelistMatching() {
        assertTrue(ipUtils.isAllowed("192.168.1.7", null));
        assertTrue(ipUtils.isAllowed("192.168.1.7", " "));
        assertTrue(ipUtils.isAllowed("192.168.1.7", "192.168.1.0/24"));
        assertTrue(ipUtils.isAllowed("192.168.1.7", "10.0.0.1, 192.168.1.7"));
        assertFalse(ipUtils.isAllowed("192.168.2.7", "192.168.1.0/24"));
        assertFalse(ipUtils.isAllowed(null, "192.168.1.0/24"));
        // /0 匹配一切
        assertTrue(ipUtils.isAllowed("8.8.8.8", "0.0.0.0/0"));
        // 前缀越界视为非法规则，不匹配
        assertFalse(ipUtils.isAllowed("8.8.8.8", "0.0.0.0/33"));
    }
}
