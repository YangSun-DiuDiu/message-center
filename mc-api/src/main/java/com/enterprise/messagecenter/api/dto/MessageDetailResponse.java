package com.enterprise.messagecenter.api.dto;

import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 消息详情视图。接收人与变量已脱敏——对外接口不返回明文。
 */
public class MessageDetailResponse {

    private String messageId;
    private String appKey;
    private String sceneCode;
    private String bizId;
    private String tenantId;
    private String receiveType;
    private String receiveMasked;
    private String channelType;
    private String channelInstanceCode;
    private String status;
    private Integer retryCount;
    private Integer maxRetry;
    private String errorCode;
    private String errorMsg;
    private Integer costMs;
    private Boolean mock;
    private Boolean forced;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
    private String renderedContent;
    private List<AttemptView> attempts;

    public static MessageDetailResponse from(Message message) {
        MessageDetailResponse response = new MessageDetailResponse();
        response.messageId = message.getMessageId();
        response.appKey = message.getAppKey();
        response.sceneCode = message.getSceneCode();
        response.bizId = message.getBizId();
        response.tenantId = message.getTenantId();
        response.receiveType = message.getReceiveType();
        response.receiveMasked = message.getReceiveMasked();
        response.channelType = message.getChannelType();
        response.channelInstanceCode = message.getChannelInstanceCode();
        response.status = message.getStatus();
        response.retryCount = message.getRetryCount();
        response.maxRetry = message.getMaxRetry();
        response.errorCode = message.getErrorCode();
        response.errorMsg = message.getErrorMsg();
        response.costMs = message.getCostMs();
        response.mock = message.getMock() != null && message.getMock() == 1;
        response.forced = message.getForceSend() != null && message.getForceSend() == 1;
        response.createdAt = message.getCreatedAt();
        response.finishedAt = message.getFinishedAt();
        response.renderedContent = message.getRenderedContent();
        return response;
    }

    public record AttemptView(int attemptNo, String channelType, String channelInstanceCode,
                              boolean success, boolean retryable, String errorCode,
                              String thirdPartyMsgId, Integer costMs, boolean mock,
                              LocalDateTime createdAt) {
        public static AttemptView from(MessageAttempt attempt) {
            return new AttemptView(
                    attempt.getAttemptNo() == null ? 0 : attempt.getAttemptNo(),
                    attempt.getChannelType(),
                    attempt.getChannelInstanceCode(),
                    attempt.getSuccess() != null && attempt.getSuccess() == 1,
                    attempt.getRetryable() != null && attempt.getRetryable() == 1,
                    attempt.getErrorCode(),
                    attempt.getThirdPartyMsgId(),
                    attempt.getCostMs(),
                    attempt.getMock() != null && attempt.getMock() == 1,
                    attempt.getCreatedAt());
        }
    }

    public String getMessageId() {
        return messageId;
    }

    public String getAppKey() {
        return appKey;
    }

    public String getSceneCode() {
        return sceneCode;
    }

    public String getBizId() {
        return bizId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getReceiveType() {
        return receiveType;
    }

    public String getReceiveMasked() {
        return receiveMasked;
    }

    public String getChannelType() {
        return channelType;
    }

    public String getChannelInstanceCode() {
        return channelInstanceCode;
    }

    public String getStatus() {
        return status;
    }

    public Integer getRetryCount() {
        return retryCount;
    }

    public Integer getMaxRetry() {
        return maxRetry;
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

    public Boolean getMock() {
        return mock;
    }

    public Boolean getForced() {
        return forced;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getFinishedAt() {
        return finishedAt;
    }

    public String getRenderedContent() {
        return renderedContent;
    }

    public List<AttemptView> getAttempts() {
        return attempts;
    }

    public void setAttempts(List<AttemptView> attempts) {
        this.attempts = attempts;
    }
}
