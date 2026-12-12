package com.enterprise.messagecenter.admin.advice;

import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 管理端异常转换。
 *
 * <p>必须单独一份：{@code @RestControllerAdvice(basePackages=...)} 只作用于声明的包，
 * 业务 API 的 handler 不会兜住 /admin/** 的异常，否则管理端报错会变成 Spring 默认错误页。
 */
@RestControllerAdvice(basePackages = "com.enterprise.messagecenter.admin")
public class AdminExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AdminExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResult<Void>> handleBiz(BizException e, HttpServletRequest request) {
        ErrorCode code = e.getErrorCode();
        if (code.getHttpStatus() >= 500) {
            log.error("admin business error, path={}, code={}, msg={}",
                    request.getRequestURI(), code.getCode(), e.getMessage(), e);
        } else {
            log.warn("admin business error, path={}, code={}, msg={}",
                    request.getRequestURI(), code.getCode(), e.getMessage());
        }
        return ResponseEntity.status(code.getHttpStatus())
                .body(ApiResult.<Void>fail(code, e.getMessage()));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<ApiResult<Void>> handleDuplicate(DuplicateKeyException e,
                                                           HttpServletRequest request) {
        log.warn("admin duplicate key, path={}, msg={}", request.getRequestURI(), e.getMessage());
        return ResponseEntity.status(400)
                .body(ApiResult.<Void>fail(ErrorCode.PARAM_INVALID,
                        "存在唯一约束冲突，可能是并发提交或重复的唯一键，请刷新后重试"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Void>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldError() == null
                ? "请求参数校验失败"
                : e.getBindingResult().getFieldError().getField() + ": "
                + e.getBindingResult().getFieldError().getDefaultMessage();
        return ResponseEntity.status(400)
                .body(ApiResult.<Void>fail(ErrorCode.PARAM_MISSING, message));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResult<Void>> handleBadRequest(Exception e, HttpServletRequest request) {
        log.warn("admin bad request, path={}, msg={}", request.getRequestURI(), e.getMessage());
        return ResponseEntity.status(400)
                .body(ApiResult.<Void>fail(ErrorCode.PARAM_INVALID, "请求体格式非法或参数类型不匹配"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResult<Void>> handleUnknown(Exception e, HttpServletRequest request) {
        log.error("admin unexpected error, path={}", request.getRequestURI(), e);
        return ResponseEntity.status(500)
                .body(ApiResult.<Void>fail(ErrorCode.INTERNAL_ERROR, "管理端内部错误，请查看服务日志"));
    }
}
