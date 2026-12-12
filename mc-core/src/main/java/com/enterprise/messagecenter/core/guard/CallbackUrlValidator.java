package com.enterprise.messagecenter.core.guard;

import com.enterprise.messagecenter.auth.IpUtils;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;

/**
 * 回调地址安全校验（SSRF 防护）。
 *
 * <p>callbackUrl 由接入方提供，若平台不做内网地址拦截，攻击者可以让平台向内网
 * 管理接口、云元数据服务（169.254.169.254）发起 POST，形成 SSRF。
 *
 * <p>校验项：
 * <ol>
 *   <li>协议必须是 http/https</li>
 *   <li>域名解析出的<b>所有</b> IP 都必须是公网地址</li>
 *   <li>命中域名白名单时跳过 IP 校验（用于允许回调到指定内网网关）</li>
 * </ol>
 */
@Component
public class CallbackUrlValidator {

    private static final Logger log = LoggerFactory.getLogger(CallbackUrlValidator.class);

    private final IpUtils ipUtils;
    private final MessageCenterProperties properties;

    public CallbackUrlValidator(IpUtils ipUtils, MessageCenterProperties properties) {
        this.ipUtils = ipUtils;
        this.properties = properties;
    }

    public void assertSafe(String callbackUrl) {
        if (callbackUrl == null || callbackUrl.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(callbackUrl);
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 格式非法: " + callbackUrl);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 必须是 http(s) 协议");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 缺少主机名");
        }

        List<String> whitelist = properties.getSecurity().getCallbackDomainWhitelist();
        if (whitelist != null && whitelist.stream().anyMatch(h -> h.equalsIgnoreCase(host))) {
            return;
        }
        if (properties.getSecurity().isCallbackAllowPrivateIp()) {
            log.warn("callbackAllowPrivateIp is enabled, SSRF protection is weakened");
            return;
        }

        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (ipUtils.isPrivateAddress(address.getHostAddress())) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "callbackUrl 解析到内网地址，已拒绝: " + host + " -> " + address.getHostAddress());
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "callbackUrl 域名解析失败: " + host);
        }
    }
}
