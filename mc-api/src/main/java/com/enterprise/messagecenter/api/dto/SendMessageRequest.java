package com.enterprise.messagecenter.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一消息契约。字段语义见 docs/03-接口设计.md。
 */
public class SendMessageRequest {

    @NotBlank(message = "appKey 不能为空")
    private String appKey;

    @NotBlank(message = "sceneCode 不能为空")
    @Pattern(regexp = "^[A-Z][A-Z0-9_]{2,63}$",
            message = "sceneCode 需匹配 ^[A-Z][A-Z0-9_]{2,63}$")
    private String sceneCode;

    @NotBlank(message = "bizId 不能为空（用于业务幂等）")
    @Size(max = 128, message = "bizId 长度不能超过 128")
    private String bizId;

    @Size(max = 64, message = "tenantId 长度不能超过 64")
    private String tenantId;

    @NotBlank(message = "receiveType 不能为空")
    private String receiveType;

    @NotBlank(message = "receiveValue 不能为空")
    @Size(max = 256, message = "receiveValue 长度不能超过 256")
    private String receiveValue;

    private Map<String, Object> variables = new LinkedHashMap<>();

    private Boolean forceSend = Boolean.FALSE;

    @Size(max = 512, message = "callbackUrl 长度不能超过 512")
    private String callbackUrl;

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

    public String getReceiveType() {
        return receiveType;
    }

    public void setReceiveType(String receiveType) {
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
        this.variables = variables;
    }

    public Boolean getForceSend() {
        return forceSend;
    }

    public void setForceSend(Boolean forceSend) {
        this.forceSend = forceSend;
    }

    public String getCallbackUrl() {
        return callbackUrl;
    }

    public void setCallbackUrl(String callbackUrl) {
        this.callbackUrl = callbackUrl;
    }
}
