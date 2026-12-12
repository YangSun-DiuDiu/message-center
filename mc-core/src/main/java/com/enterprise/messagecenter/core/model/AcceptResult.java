package com.enterprise.messagecenter.core.model;

import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.MessageStatus;

/**
 * 受理结果。对外 API 直接映射成响应 data。
 */
public class AcceptResult {

    private String messageId;
    private MessageStatus status;
    private boolean duplicated;
    private ChannelType channelType;
    private String channelInstanceCode;
    private String thirdPartyMsgId;
    private String errorCode;
    private String errorMsg;
    private Integer costMs;
    private boolean forced;
    private boolean mock;
    private String nextRetryAt;

    public static AcceptResult accepted(String messageId, MessageStatus status) {
        AcceptResult r = new AcceptResult();
        r.messageId = messageId;
        r.status = status;
        return r;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public void setStatus(MessageStatus status) {
        this.status = status;
    }

    public boolean isDuplicated() {
        return duplicated;
    }

    public void setDuplicated(boolean duplicated) {
        this.duplicated = duplicated;
    }

    public ChannelType getChannelType() {
        return channelType;
    }

    public void setChannelType(ChannelType channelType) {
        this.channelType = channelType;
    }

    public String getChannelInstanceCode() {
        return channelInstanceCode;
    }

    public void setChannelInstanceCode(String channelInstanceCode) {
        this.channelInstanceCode = channelInstanceCode;
    }

    public String getThirdPartyMsgId() {
        return thirdPartyMsgId;
    }

    public void setThirdPartyMsgId(String thirdPartyMsgId) {
        this.thirdPartyMsgId = thirdPartyMsgId;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorMsg() {
        return errorMsg;
    }

    public void setErrorMsg(String errorMsg) {
        this.errorMsg = errorMsg;
    }

    public Integer getCostMs() {
        return costMs;
    }

    public void setCostMs(Integer costMs) {
        this.costMs = costMs;
    }

    public boolean isForced() {
        return forced;
    }

    public void setForced(boolean forced) {
        this.forced = forced;
    }

    public boolean isMock() {
        return mock;
    }

    public void setMock(boolean mock) {
        this.mock = mock;
    }

    public String getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(String nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }
}
