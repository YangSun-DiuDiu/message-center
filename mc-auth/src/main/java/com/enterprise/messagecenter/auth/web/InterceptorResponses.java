package com.enterprise.messagecenter.auth.web;

import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.JsonUtils;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 拦截器直接写错误响应。
 * <p>不抛 BizException 交给 @RestControllerAdvice：拦截器异常在 handler 为 null 时
 * 不会进入 ExceptionHandlerExceptionResolver，直接写响应更可控。
 */
public final class InterceptorResponses {

    private InterceptorResponses() {
    }

    public static void writeError(HttpServletResponse response, ErrorCode errorCode,
                                  String message, String requestId) throws IOException {
        response.setStatus(errorCode.getHttpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        ApiResult<Void> body = ApiResult.<Void>fail(errorCode, message).withRequestId(requestId);
        response.getWriter().write(JsonUtils.toJson(body));
        response.getWriter().flush();
    }
}
