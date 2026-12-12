package com.enterprise.messagecenter.api.controller;

import com.enterprise.messagecenter.auth.SignatureVerifier;
import com.enterprise.messagecenter.auth.web.SignatureInterceptor;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 签名调试辅助。
 *
 * <p>签名不匹配是最难自查的对接问题：调用方无法看到服务端拼出的待签串。
 * 本接口回显服务端参与签名的原始内容（<b>不含 secret</b>），让调用方直接比对差异。
 *
 * <p>默认关闭，且必须通过 {@code mc.debug.sign-check-enabled=true} 显式开启；
 * 生产环境严禁开启。
 */
@RestController
@RequestMapping("/api/v1/debug")
public class DebugController {

    private final MessageCenterProperties properties;

    public DebugController(MessageCenterProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/sign-check")
    public ApiResult<Map<String, Object>> signCheck(HttpServletRequest request) {
        if (!properties.getDebug().isSignCheckEnabled()) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "接口未开放");
        }
        String path = request.getRequestURI();
        String canonicalQuery = SignatureVerifier.canonicalQueryString(request);
        String timestamp = request.getHeader(SignatureInterceptor.HEADER_TIMESTAMP);
        String nonce = request.getHeader(SignatureInterceptor.HEADER_NONCE);

        String toSign = SignatureVerifier.buildStringToSign(
                request.getMethod(), path, canonicalQuery,
                new byte[0], timestamp == null ? "" : timestamp, nonce == null ? "" : nonce);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("method", request.getMethod());
        result.put("path", path);
        result.put("canonicalQuery", canonicalQuery);
        result.put("bodyHashOfEmpty", com.enterprise.messagecenter.common.HashUtils
                .sha256Hex("".getBytes(StandardCharsets.UTF_8)));
        result.put("timestamp", timestamp);
        result.put("nonce", nonce);
        result.put("stringToSign", toSign);
        result.put("algorithm", "Base64(HMAC-SHA256(accessSecret, stringToSign))");
        return ApiResult.ok(result);
    }
}
