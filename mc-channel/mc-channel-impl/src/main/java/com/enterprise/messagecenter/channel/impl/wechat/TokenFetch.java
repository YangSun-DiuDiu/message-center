package com.enterprise.messagecenter.channel.impl.wechat;

/**
 * access_token 获取结果。
 *
 * <p>必须把"失败"拆成两类，否则会把可恢复的网络抖动升级成永久死信：
 * <ul>
 *   <li>{@link Status#PERMANENT_ERROR}：appId/appSecret 错误、IP 未在白名单、接口无权限。
 *       重试一百次也一样，直接用 AUTH_ERROR 结束，让运维去改配置，改完人工重投。</li>
 *   <li>{@link Status#TRANSIENT_ERROR}：网络超时、微信侧系统繁忙、接口频次超限。
 *       过一会儿就能成功，必须标可重试，交给重试阶梯处理。</li>
 * </ul>
 */
record TokenFetch(String token, Status status, String detail) {

    enum Status {
        OK,
        /** 配置类错误，重试无意义 */
        PERMANENT_ERROR,
        /** 临时性失败，应重试 */
        TRANSIENT_ERROR
    }

    static TokenFetch ok(String token) {
        return new TokenFetch(token, Status.OK, null);
    }

    static TokenFetch permanent(String detail) {
        return new TokenFetch(null, Status.PERMANENT_ERROR, detail);
    }

    static TokenFetch transientError(String detail) {
        return new TokenFetch(null, Status.TRANSIENT_ERROR, detail);
    }

    boolean isOk() {
        return status == Status.OK && token != null && !token.isBlank();
    }

    boolean isTransient() {
        return status == Status.TRANSIENT_ERROR;
    }
}
