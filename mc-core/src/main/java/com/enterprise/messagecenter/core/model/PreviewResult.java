package com.enterprise.messagecenter.core.model;

import java.util.List;

/**
 * 模板预览结果。不产生消息、不消耗配额、不落库。
 */
public class PreviewResult {

    private String sceneCode;
    private String channelType;
    private String channelInstanceCode;
    private Integer templateVersion;
    private String renderedTitle;
    private String renderedContent;
    private List<String> missingVariables;
    private List<String> extraVariables;
    private List<String> warnings;
    private int charCount;
    private int smsSegments;

    public String getSceneCode() {
        return sceneCode;
    }

    public void setSceneCode(String sceneCode) {
        this.sceneCode = sceneCode;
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

    public Integer getTemplateVersion() {
        return templateVersion;
    }

    public void setTemplateVersion(Integer templateVersion) {
        this.templateVersion = templateVersion;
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

    public List<String> getMissingVariables() {
        return missingVariables;
    }

    public void setMissingVariables(List<String> missingVariables) {
        this.missingVariables = missingVariables;
    }

    public List<String> getExtraVariables() {
        return extraVariables;
    }

    public void setExtraVariables(List<String> extraVariables) {
        this.extraVariables = extraVariables;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings;
    }

    public int getCharCount() {
        return charCount;
    }

    public void setCharCount(int charCount) {
        this.charCount = charCount;
    }

    public int getSmsSegments() {
        return smsSegments;
    }

    public void setSmsSegments(int smsSegments) {
        this.smsSegments = smsSegments;
    }
}
