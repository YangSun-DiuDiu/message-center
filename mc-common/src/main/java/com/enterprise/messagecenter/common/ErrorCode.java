package com.enterprise.messagecenter.common;

/**
 * 全局错误码。
 * 编码规则：HTTP 状态码 + 3 位序号，便于调用方按段归类处理。
 */
public enum ErrorCode {

    SUCCESS("0", 200, "success"),

    /* ============ 400 参数类：修正请求，重试无意义 ============ */
    PARAM_MISSING("400001", 400, "必填字段缺失"),
    PARAM_INVALID("400002", 400, "字段格式非法"),
    RECEIVER_INVALID("400003", 400, "接收人格式非法"),
    VARIABLE_MISSING("400004", 400, "模板必填变量缺失"),
    VARIABLE_TYPE_ERROR("400005", 400, "变量类型或长度错误"),
    VARIABLE_EXTRA("400006", 400, "存在未定义的模板变量"),

    /* ============ 401 鉴权类 ============ */
    SIGNATURE_MISMATCH("401001", 401, "签名不匹配"),
    ACCESS_KEY_INVALID("401002", 401, "accessKey 不存在或已禁用"),
    TIMESTAMP_EXPIRED("401003", 401, "时间戳超出容差窗口"),
    NONCE_REPLAY("401004", 401, "nonce 重复，疑似重放"),
    IP_NOT_ALLOWED("401005", 401, "来源 IP 不在白名单"),

    /* ============ 403 权限类 ============ */
    SCENE_NOT_AUTHORIZED("403001", 403, "场景未授权给该接入方"),
    SCENE_DISABLED("403002", 403, "场景已停用"),
    BLACKLIST_HIT("403003", 403, "命中黑名单"),
    ADMIN_FORBIDDEN("403004", 403, "管理端权限不足"),

    /* ============ 404 资源类 ============ */
    TEMPLATE_NOT_FOUND("404001", 404, "模板不存在或未启用"),
    MESSAGE_NOT_FOUND("404002", 404, "消息不存在"),
    RESOURCE_NOT_FOUND("404003", 404, "资源不存在"),

    /* ============ 429 限流类 ============ */
    APP_RATE_LIMITED("429001", 429, "接入方 QPS 超限"),
    SCENE_RATE_LIMITED("429002", 429, "场景 QPS 超限"),
    CHANNEL_RATE_LIMITED("429003", 429, "渠道配额超限"),

    /* ============ 500 服务端类 ============ */
    INTERNAL_ERROR("500001", 500, "内部错误"),
    CHANNEL_ERROR("500002", 500, "渠道调用异常"),
    DEPENDENCY_UNAVAILABLE("500003", 500, "依赖不可用");

    private final String code;
    private final int httpStatus;
    private final String message;

    ErrorCode(String code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public String getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getMessage() {
        return message;
    }

    public boolean isSuccess() {
        return this == SUCCESS;
    }

    /**
     * 是否属于"调用方可用相同 bizId 安全重试"的错误。
     * 500001/500003 可重试（有幂等保护），其余 5xx 需按 errorMsg 判断。
     */
    public boolean retryableByCaller() {
        return this == INTERNAL_ERROR || this == DEPENDENCY_UNAVAILABLE;
    }
}
