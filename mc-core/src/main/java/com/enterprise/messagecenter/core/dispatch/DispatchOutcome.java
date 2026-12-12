package com.enterprise.messagecenter.core.dispatch;

import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.enums.MessageStatus;

import java.time.LocalDateTime;

/**
 * 单次发送的执行结果。
 */
public class DispatchOutcome {

    private MessageStatus status;
    private String errorCode;
    private String errorMsg;
    private String thirdPartyMsgId;
    private long costMs;
    private LocalDateTime nextRetryAt;

    public static DispatchOutcome of(Message message) {
        DispatchOutcome outcome = new DispatchOutcome();
        outcome.status = MessageStatus.of(message.getStatus());
        outcome.errorCode = message.getErrorCode();
        outcome.errorMsg = message.getErrorMsg();
        outcome.costMs = message.getCostMs() == null ? 0 : message.getCostMs();
        outcome.nextRetryAt = message.getNextRetryAt();
        return outcome;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public void setStatus(MessageStatus status) {
        this.status = status;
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

    public String getThirdPartyMsgId() {
        return thirdPartyMsgId;
    }

    public void setThirdPartyMsgId(String thirdPartyMsgId) {
        this.thirdPartyMsgId = thirdPartyMsgId;
    }

    public long getCostMs() {
        return costMs;
    }

    public void setCostMs(long costMs) {
        this.costMs = costMs;
    }

    public LocalDateTime getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(LocalDateTime nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }
}
