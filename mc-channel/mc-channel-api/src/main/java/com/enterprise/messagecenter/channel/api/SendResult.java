package com.enterprise.messagecenter.channel.api;

/**
 * 渠道发送结果。
 * <p>{@code retryable} 是失败分类的唯一依据，由渠道实现判断——
 * 它最了解"这个错误码重试有没有意义"。
 */
public class SendResult {

    private boolean success;
    private boolean retryable;
    private String errorCode;
    private String errorMsg;
    private String thirdPartyMsgId;
    private long costMs;
    private String rawRequest;
    private String rawResponse;

    public static SendResult success(String thirdPartyMsgId, long costMs) {
        SendResult r = new SendResult();
        r.success = true;
        r.retryable = false;
        r.thirdPartyMsgId = thirdPartyMsgId;
        r.costMs = costMs;
        return r;
    }

    public static SendResult retryable(String errorCode, String errorMsg, long costMs) {
        SendResult r = new SendResult();
        r.success = false;
        r.retryable = true;
        r.errorCode = errorCode;
        r.errorMsg = errorMsg;
        r.costMs = costMs;
        return r;
    }

    public static SendResult failed(String errorCode, String errorMsg, long costMs) {
        SendResult r = new SendResult();
        r.success = false;
        r.retryable = false;
        r.errorCode = errorCode;
        r.errorMsg = errorMsg;
        r.costMs = costMs;
        return r;
    }

    public SendResult withRaw(String rawRequest, String rawResponse) {
        this.rawRequest = rawRequest;
        this.rawResponse = rawResponse;
        return this;
    }

    public boolean isSuccess() {
        return success;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMsg() {
        return errorMsg;
    }

    public String getThirdPartyMsgId() {
        return thirdPartyMsgId;
    }

    public long getCostMs() {
        return costMs;
    }

    public String getRawRequest() {
        return rawRequest;
    }

    public String getRawResponse() {
        return rawResponse;
    }
}
