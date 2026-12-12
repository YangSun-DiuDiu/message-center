package com.enterprise.messagecenter.core.model;

import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.ReceiveType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 受理上下文。责任链各环节逐步填充，最终由持久化环节落库。
 */
public class AcceptContext {

    private MessageCommand command;

    private String dedupKey;
    private String messageId;

    private Scene scene;
    private ChannelInstance channelInstance;
    private ChannelType channelType;
    private Template template;
    private Template fallbackTemplate;

    /** 校验并类型转换后的变量 */
    private Map<String, Object> convertedVariables = new LinkedHashMap<>();

    private String renderedTitle;
    private String renderedContent;

    private boolean mock;
    private boolean forced;
    private int maxRetry;
    private int[] retryLadder;

    public MessageCommand getCommand() {
        return command;
    }

    public void setCommand(MessageCommand command) {
        this.command = command;
    }

    public String getDedupKey() {
        return dedupKey;
    }

    public void setDedupKey(String dedupKey) {
        this.dedupKey = dedupKey;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public Scene getScene() {
        return scene;
    }

    public void setScene(Scene scene) {
        this.scene = scene;
    }

    public ChannelInstance getChannelInstance() {
        return channelInstance;
    }

    public void setChannelInstance(ChannelInstance channelInstance) {
        this.channelInstance = channelInstance;
    }

    public ChannelType getChannelType() {
        return channelType;
    }

    public void setChannelType(ChannelType channelType) {
        this.channelType = channelType;
    }

    public Template getTemplate() {
        return template;
    }

    public void setTemplate(Template template) {
        this.template = template;
    }

    public Template getFallbackTemplate() {
        return fallbackTemplate;
    }

    public void setFallbackTemplate(Template fallbackTemplate) {
        this.fallbackTemplate = fallbackTemplate;
    }

    public Map<String, Object> getConvertedVariables() {
        return convertedVariables;
    }

    public void setConvertedVariables(Map<String, Object> convertedVariables) {
        this.convertedVariables = convertedVariables;
    }

    public String getRenderedTitle() {
        return renderedTitle;
    }

    public void setRenderedTitle(String renderedTitle) {
        this.renderedTitle = renderedTitle;
    }

    public String getRenderedContent() {
        return renderedContent;
    }

    public void setRenderedContent(String renderedContent) {
        this.renderedContent = renderedContent;
    }

    public boolean isMock() {
        return mock;
    }

    public void setMock(boolean mock) {
        this.mock = mock;
    }

    public boolean isForced() {
        return forced;
    }

    public void setForced(boolean forced) {
        this.forced = forced;
    }

    public int getMaxRetry() {
        return maxRetry;
    }

    public void setMaxRetry(int maxRetry) {
        this.maxRetry = maxRetry;
    }

    public int[] getRetryLadder() {
        return retryLadder;
    }

    public void setRetryLadder(int[] retryLadder) {
        this.retryLadder = retryLadder;
    }

    public String appKey() {
        return command.getAppKey();
    }

    public String sceneCode() {
        return command.getSceneCode();
    }

    public String tenantId() {
        return command.getTenantId();
    }

    public ReceiveType receiveType() {
        return command.getReceiveType();
    }

    public String receiveValue() {
        return command.getReceiveValue();
    }
}
