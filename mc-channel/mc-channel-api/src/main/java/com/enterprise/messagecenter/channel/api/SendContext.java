package com.enterprise.messagecenter.channel.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 渠道发送上下文。
 * <p>由调度层构造，渠道实现只读。变量保持插入顺序（LinkedHashMap），
 * 以支持按位置传参的第三方模板（如部分短信供应商）。
 */
public class SendContext {

    private String messageId;
    private String sceneCode;
    private String tenantId;
    private String channelType;
    private String channelInstanceCode;
    private String receiveType;
    private String receiveValue;
    private String title;
    private String content;
    private String thirdPartyTemplateId;
    private String signName;
    private Map<String, Object> variables = new LinkedHashMap<>();
    private Map<String, Object> extConfig = new LinkedHashMap<>();
    private Map<String, Object> instanceConfig = new LinkedHashMap<>();
    private int timeoutMs = 5000;
    private int attemptNo = 1;
    private boolean mock;

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public String getSceneCode() {
        return sceneCode;
    }

    public void setSceneCode(String sceneCode) {
        this.sceneCode = sceneCode;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getChannelType() {
        return channelType;
    }

    public void setChannelType(String channelType) {
        this.channelType = channelType;
    }

    public String getChannelInstanceCode() {
        return channelInstanceCode;
    }

    public void setChannelInstanceCode(String channelInstanceCode) {
        this.channelInstanceCode = channelInstanceCode;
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

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getThirdPartyTemplateId() {
        return thirdPartyTemplateId;
    }

    public void setThirdPartyTemplateId(String thirdPartyTemplateId) {
        this.thirdPartyTemplateId = thirdPartyTemplateId;
    }

    public String getSignName() {
        return signName;
    }

    public void setSignName(String signName) {
        this.signName = signName;
    }

    public Map<String, Object> getVariables() {
        return variables;
    }

    public void setVariables(Map<String, Object> variables) {
        this.variables = variables == null ? new LinkedHashMap<>() : variables;
    }

    public Map<String, Object> getExtConfig() {
        return extConfig;
    }

    public void setExtConfig(Map<String, Object> extConfig) {
        this.extConfig = extConfig == null ? new LinkedHashMap<>() : extConfig;
    }

    public Map<String, Object> getInstanceConfig() {
        return instanceConfig;
    }

    public void setInstanceConfig(Map<String, Object> instanceConfig) {
        this.instanceConfig = instanceConfig == null ? new LinkedHashMap<>() : instanceConfig;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = Math.max(1000, timeoutMs);
    }

    public int getAttemptNo() {
        return attemptNo;
    }

    public void setAttemptNo(int attemptNo) {
        this.attemptNo = attemptNo;
    }

    public boolean isMock() {
        return mock;
    }

    public void setMock(boolean mock) {
        this.mock = mock;
    }

    public String extString(String key, String defaultValue) {
        Object v = extConfig.get(key);
        return v == null ? defaultValue : String.valueOf(v);
    }

    public String configString(String key, String defaultValue) {
        Object v = instanceConfig.get(key);
        return v == null || String.valueOf(v).isBlank() ? defaultValue : String.valueOf(v);
    }

    public int configInt(String key, int defaultValue) {
        Object v = instanceConfig.get(key);
        if (v == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
