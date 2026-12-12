package com.enterprise.messagecenter.auth.web;

import com.enterprise.messagecenter.auth.AppContext;
import com.enterprise.messagecenter.auth.AppCredential;
import com.enterprise.messagecenter.auth.CredentialCache;
import com.enterprise.messagecenter.auth.IpUtils;
import com.enterprise.messagecenter.auth.NonceGuard;
import com.enterprise.messagecenter.auth.SignatureVerifier;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Optional;
import java.util.UUID;

/**
 * 接入方签名校验拦截器。
 *
 * <p>校验顺序（顺序不可调换）：
 * <ol>
 *   <li>accessKey 存在性与状态 —— 无身份则后续无意义</li>
 *   <li>IP 白名单</li>
 *   <li>时间戳窗口</li>
 *   <li>验签（常量时间比较）</li>
 *   <li>写入 nonce —— 必须在验签之后，否则可用随机 nonce 撑爆 Redis</li>
 * </ol>
 */
@Component
public class SignatureInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(SignatureInterceptor.class);

    public static final String HEADER_ACCESS_KEY = "X-MC-Access-Key";
    public static final String HEADER_TIMESTAMP = "X-MC-Timestamp";
    public static final String HEADER_NONCE = "X-MC-Nonce";
    public static final String HEADER_SIGNATURE = "X-MC-Signature";
    public static final String HEADER_SEND_MODE = "X-MC-Send-Mode";
    public static final String HEADER_REQUEST_ID = "X-Request-Id";
    public static final String RESPONSE_REQUEST_ID = "X-Request-Id";

    private final CredentialCache credentialCache;
    private final NonceGuard nonceGuard;
    private final IpUtils ipUtils;
    private final MessageCenterMetrics metrics;

    public SignatureInterceptor(CredentialCache credentialCache, NonceGuard nonceGuard,
                                IpUtils ipUtils, MessageCenterMetrics metrics) {
        this.credentialCache = credentialCache;
        this.nonceGuard = nonceGuard;
        this.ipUtils = ipUtils;
        this.metrics = metrics;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String requestId = resolveRequestId(request);
        MDC.put("requestId", requestId);
        response.setHeader(RESPONSE_REQUEST_ID, requestId);

        String appKey = request.getHeader(HEADER_ACCESS_KEY);
        if (isBlank(appKey)) {
            metrics.recordSignatureFail("none", ErrorCode.ACCESS_KEY_INVALID.getCode());
            InterceptorResponses.writeError(response, ErrorCode.ACCESS_KEY_INVALID,
                    "缺少请求头 " + HEADER_ACCESS_KEY, requestId);
            return false;
        }

        Optional<AppCredential> credentialOpt = credentialCache.get(appKey);
        if (credentialOpt.isEmpty()) {
            metrics.recordSignatureFail(appKey, ErrorCode.ACCESS_KEY_INVALID.getCode());
            InterceptorResponses.writeError(response, ErrorCode.ACCESS_KEY_INVALID,
                    "accessKey 不存在: " + appKey, requestId);
            return false;
        }
        AppCredential credential = credentialOpt.get();
        if (!credential.isEnabled()) {
            metrics.recordSignatureFail(appKey, ErrorCode.ACCESS_KEY_INVALID.getCode());
            InterceptorResponses.writeError(response, ErrorCode.ACCESS_KEY_INVALID,
                    "accessKey 已禁用: " + appKey, requestId);
            return false;
        }

        String clientIp = ipUtils.getClientIp(request);
        if (!ipUtils.isAllowed(clientIp, credential.getIpWhitelist())) {
            metrics.recordSignatureFail(appKey, ErrorCode.IP_NOT_ALLOWED.getCode());
            InterceptorResponses.writeError(response, ErrorCode.IP_NOT_ALLOWED,
                    "来源 IP 不在白名单内: " + clientIp, requestId);
            return false;
        }

        String timestampHeader = request.getHeader(HEADER_TIMESTAMP);
        String nonce = request.getHeader(HEADER_NONCE);
        String signature = request.getHeader(HEADER_SIGNATURE);
        if (isBlank(timestampHeader) || isBlank(nonce) || isBlank(signature)) {
            metrics.recordSignatureFail(appKey, ErrorCode.SIGNATURE_MISMATCH.getCode());
            InterceptorResponses.writeError(response, ErrorCode.SIGNATURE_MISMATCH,
                    "签名头不完整，需同时提供 " + HEADER_TIMESTAMP + " / " + HEADER_NONCE + " / " + HEADER_SIGNATURE,
                    requestId);
            return false;
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            metrics.recordSignatureFail(appKey, ErrorCode.TIMESTAMP_EXPIRED.getCode());
            InterceptorResponses.writeError(response, ErrorCode.TIMESTAMP_EXPIRED,
                    "时间戳格式非法: " + timestampHeader, requestId);
            return false;
        }
        if (!nonceGuard.isTimestampValid(timestamp)) {
            metrics.recordSignatureFail(appKey, ErrorCode.TIMESTAMP_EXPIRED.getCode());
            InterceptorResponses.writeError(response, ErrorCode.TIMESTAMP_EXPIRED,
                    "时间戳超出容差窗口，请校准服务器时间（NTP）", requestId);
            return false;
        }

        byte[] body = request instanceof CachedBodyHttpServletRequest cached
                ? cached.getCachedBody()
                : new byte[0];
        String canonicalQuery = SignatureVerifier.canonicalQueryString(request);
        String path = request.getRequestURI();
        String toSign = SignatureVerifier.buildStringToSign(
                request.getMethod(), path, canonicalQuery, body, timestampHeader.trim(), nonce.trim());

        boolean verified = SignatureVerifier.verify(credential.getAppSecret(), toSign, signature.trim());
        if (!verified) {
            String prevSecret = credential.getEffectivePrevSecret();
            if (prevSecret != null) {
                verified = SignatureVerifier.verify(prevSecret, toSign, signature.trim());
                if (verified) {
                    log.warn("request signed with previous secret (rotation in progress), appKey={}", appKey);
                }
            }
        }
        if (!verified) {
            metrics.recordSignatureFail(appKey, ErrorCode.SIGNATURE_MISMATCH.getCode());
            log.warn("signature mismatch, appKey={}, path={}, requestId={}", appKey, path, requestId);
            InterceptorResponses.writeError(response, ErrorCode.SIGNATURE_MISMATCH,
                    "签名不匹配，请核对签名算法与 accessSecret", requestId);
            return false;
        }

        // 验签通过后才落 nonce，避免恶意请求污染去重集合
        if (!nonceGuard.tryAcquire(appKey, nonce.trim())) {
            metrics.recordSignatureFail(appKey, ErrorCode.NONCE_REPLAY.getCode());
            InterceptorResponses.writeError(response, ErrorCode.NONCE_REPLAY,
                    "nonce 重复，疑似重放请求", requestId);
            return false;
        }

        AppContext.set(new AppContext(
                appKey,
                clientIp,
                requestId,
                credential.isForceSendEnabled(),
                credential.isMockEnabled(),
                credential.getQpsLimit()));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AppContext.clear();
        MDC.remove("requestId");
    }

    private String resolveRequestId(HttpServletRequest request) {
        String header = request.getHeader(HEADER_REQUEST_ID);
        if (header != null && !header.isBlank() && header.length() <= 64) {
            return header.trim();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
