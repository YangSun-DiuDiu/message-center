package com.enterprise.messagecenter.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 统一响应体。
 * <pre>
 * { "code": "0", "message": "success", "requestId": "...", "timestamp": 1765507200123, "data": {...} }
 * </pre>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public class ApiResult<T> {

    private String code;
    private String message;
    private String requestId;
    private long timestamp;
    private T data;

    public ApiResult() {
        this.timestamp = System.currentTimeMillis();
    }

    public static <T> ApiResult<T> ok(T data) {
        ApiResult<T> r = new ApiResult<>();
        r.code = ErrorCode.SUCCESS.getCode();
        r.message = ErrorCode.SUCCESS.getMessage();
        r.data = data;
        return r;
    }

    public static <T> ApiResult<T> ok(String message, T data) {
        ApiResult<T> r = new ApiResult<>();
        r.code = ErrorCode.SUCCESS.getCode();
        r.message = message;
        r.data = data;
        return r;
    }

    public static <T> ApiResult<T> fail(ErrorCode errorCode) {
        return fail(errorCode, errorCode.getMessage());
    }

    public static <T> ApiResult<T> fail(ErrorCode errorCode, String message) {
        ApiResult<T> r = new ApiResult<>();
        r.code = errorCode.getCode();
        r.message = message;
        r.data = null;
        return r;
    }

    public ApiResult<T> withRequestId(String requestId) {
        this.requestId = requestId;
        return this;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }
}
