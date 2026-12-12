package com.enterprise.messagecenter.domain.enums;

import java.util.EnumSet;
import java.util.Set;

/**
 * 渠道类型。
 * <p>每个渠道声明自己支持的接收人类型与可靠性等级，路由层据此判断"这个接收人能不能走这个渠道"。
 */
public enum ChannelType {

    ALIYUN_SMS("阿里云短信", Reliability.RELIABLE, EnumSet.of(ReceiveType.MOBILE)),
    WECHAT_MP("微信服务号", Reliability.RELIABLE, EnumSet.of(ReceiveType.OPENID)),
    WECOM_APP("企业微信", Reliability.RELIABLE, EnumSet.of(ReceiveType.USER_ID)),
    EMAIL("邮件", Reliability.RELIABLE, EnumSet.of(ReceiveType.EMAIL)),
    PUSHPLUS("PushPlus", Reliability.RELIABLE, EnumSet.of(ReceiveType.OPENID, ReceiveType.USER_ID)),
    SITE_INBOX("站内信", Reliability.RELIABLE, EnumSet.of(ReceiveType.USER_ID)),
    MQTT("MQTT", Reliability.BEST_EFFORT, EnumSet.of(ReceiveType.USER_ID)),
    WEBSOCKET("WebSocket", Reliability.BEST_EFFORT, EnumSet.of(ReceiveType.USER_ID));

    private final String description;
    private final Reliability reliability;
    private final Set<ReceiveType> supportedReceiveTypes;

    ChannelType(String description, Reliability reliability, Set<ReceiveType> supportedReceiveTypes) {
        this.description = description;
        this.reliability = reliability;
        this.supportedReceiveTypes = supportedReceiveTypes;
    }

    public String getDescription() {
        return description;
    }

    public Reliability getReliability() {
        return reliability;
    }

    public Set<ReceiveType> getSupportedReceiveTypes() {
        return supportedReceiveTypes;
    }

    public boolean supports(ReceiveType receiveType) {
        return receiveType != null && supportedReceiveTypes.contains(receiveType);
    }

    public boolean isBestEffort() {
        return reliability == Reliability.BEST_EFFORT;
    }

    public static ChannelType of(String value) {
        if (value == null) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
