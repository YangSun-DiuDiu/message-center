package com.enterprise.messagecenter.core.model;

import com.enterprise.messagecenter.domain.enums.ReceiveType;
import com.enterprise.messagecenter.domain.enums.SendMode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内部消息命令。由 API 层 DTO 转换而来，core 不感知 HTTP。
 */
public class MessageCommand {

    private String appKey;
    private String sceneCode;
    private String bizId;
    private String tenantId;
    private ReceiveType receiveType;
    private String receiveValue;
    private Map<String, Object> variables = new LinkedHashMap<>();
    private boolean forceSend;
    private String callbackUrl;
    private SendMode sendMode = SendMode.SYNC;
    private String clientIp;
    private String requestId;

    public String getAppKey() {
        return appKey;
    }

    public void setAppKey(String appKey) {
        this.appKey = appKey;
    }

    public String getSceneCode() {
        return sceneCode;
    }

    public void setSceneCode(String sceneCode) {
        this.sceneCode = sceneCode;
    }

    public String getBizId() {
        return bizId;
    }

    public void setBizId(String bizId) {
        this.bizId = bizId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public ReceiveType getReceiveType() {
        return receiveType;
    }

    public void setReceiveType(ReceiveType receiveType) {
        this.receiveType = receiveType;
    }

    public String getReceiveValue() {
        return receiveValue;
    }

    public void setReceiveValue(String receiveValue) {
        this.receiveValue = receiveValue;
    }

    public Map<String, Object> getVariables() {
        return variables;
    }

    public void setVariables(Map<String, Object> variables) {
        this.variables = variables == null ? new LinkedHashMap<>() : variables;
    }

    public boolean isForceSend() {
        return forceSend;
    }

    public void setForceSend(boolean forceSend) {
        this.forceSend = forceSend;
    }

    public String getCallbackUrl() {
        return callbackUrl;
    }

    public void setCallbackUrl(String callbackUrl) {
        this.callbackUrl = callbackUrl;
    }

    public SendMode getSendMode() {
        return sendMode;
    }

    public void setSendMode(SendMode sendMode) {
        this.sendMode = sendMode == null ? SendMode.SYNC : sendMode;
    }

    public String getClientIp() {
        return clientIp;
    }

    public void setClientIp(String clientIp) {
        this.clientIp = clientIp;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
