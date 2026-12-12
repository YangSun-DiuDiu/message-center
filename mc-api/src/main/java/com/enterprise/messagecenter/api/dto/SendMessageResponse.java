package com.enterprise.messagecenter.api.dto;

import com.enterprise.messagecenter.core.model.AcceptResult;

/**
 * 发送响应 data。
 */
public class SendMessageResponse {

    private String messageId;
    private String status;
    private boolean duplicated;
    private String channelType;
    private String channelInstanceCode;
    private String thirdPartyMsgId;
    private String errorCode;
    private String errorMsg;
    private Integer costMs;
    private Boolean forced;
    private Boolean mock;
    private String nextRetryAt;

    public static SendMessageResponse from(AcceptResult result) {
        SendMessageResponse response = new SendMessageResponse();
        response.messageId = result.getMessageId();
        response.status = result.getStatus() == null ? null : result.getStatus().name();
        response.duplicated = result.isDuplicated();
        response.channelType = result.getChannelType() == null ? null : result.getChannelType().name();
        response.channelInstanceCode = result.getChannelInstanceCode();
        response.thirdPartyMsgId = result.getThirdPartyMsgId();
        response.errorCode = result.getErrorCode();
        response.errorMsg = result.getErrorMsg();
        response.costMs = result.getCostMs();
        response.forced = result.isForced();
        response.mock = result.isMock();
        response.nextRetryAt = result.getNextRetryAt();
        return response;
    }

    public String getMessageId() {
        return messageId;
    }

    public String getStatus() {
        return status;
    }

    public boolean isDuplicated() {
        return duplicated;
    }

    public String getChannelType() {
        return channelType;
    }

    public String getChannelInstanceCode() {
        return channelInstanceCode;
    }

    public String getThirdPartyMsgId() {
        return thirdPartyMsgId;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMsg() {
        return errorMsg;
    }

    public Integer getCostMs() {
        return costMs;
    }

    public Boolean getForced() {
        return forced;
    }

    public Boolean getMock() {
        return mock;
    }

    public String getNextRetryAt() {
        return nextRetryAt;
    }
}
