package com.enterprise.messagecenter.domain.enums;

/**
 * 渠道可靠性等级。
 * <p>BEST_EFFORT 用于 MQTT/WebSocket 这类在线实时通道：失败不重试、不进死信，
 * 因为它们只承担"在线时尽快送达"，不承担离线必达。
 */
public enum Reliability {
    RELIABLE,
    BEST_EFFORT
}
