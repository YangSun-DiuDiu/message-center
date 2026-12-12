package com.enterprise.messagecenter.api.advice;

import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常转换。
 * <p>生产环境不返回堆栈，只返回错误码 + 简短描述。
 */
@RestControllerAdvice(basePackages = "com.enterprise.messagecenter.api")
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResult<Void>> handleBiz(BizException e, HttpServletRequest request) {
        ErrorCode code = e.getErrorCode();
        if (code.getHttpStatus() >= 500) {
            log.error("business error, path={}, code={}, msg={}",
                    request.getRequestURI(), code.getCode(), e.getMessage(), e);
        } else {
            log.warn("business error, path={}, code={}, msg={}",
                    request.getRequestURI(), code.getCode(), e.getMessage());
        }
        ApiResult<Void> body = ApiResult.<Void>fail(code, e.getMessage()).withRequestId(requestId());
        return ResponseEntity.status(code.getHttpStatus()).body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Void>> handleValidation(MethodArgumentNotValidException e,
                                                            HttpServletRequest request) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        String message = fieldError == null
                ? "请求参数校验失败"
                : fieldError.getField() + ": " + fieldError.getDefaultMessage();
        ApiResult<Void> body = ApiResult.<Void>fail(ErrorCode.PARAM_MISSING, message)
                .withRequestId(requestId());
        return ResponseEntity.status(400).body(body);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResult<Void>> handleBadRequest(Exception e, HttpServletRequest request) {
        log.warn("bad request, path={}, msg={}", request.getRequestURI(), e.getMessage());
        ApiResult<Void> body = ApiResult.<Void>fail(ErrorCode.PARAM_INVALID,
                        "请求体格式非法或参数类型不匹配")
                .withRequestId(requestId());
        return ResponseEntity.status(400).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResult<Void>> handleUnknown(Exception e, HttpServletRequest request) {
        log.error("unexpected error, path={}", request.getRequestURI(), e);
        ApiResult<Void> body = ApiResult.<Void>fail(ErrorCode.INTERNAL_ERROR,
                        "服务内部错误，请稍后用相同 bizId 重试（幂等保护已生效），requestId=" + requestId())
                .withRequestId(requestId());
        return ResponseEntity.status(500).body(body);
    }

    private String requestId() {
        return MDC.get("requestId");
    }
}
