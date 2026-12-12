package com.enterprise.messagecenter.channel.api;

/**
 * 渠道错误码常量。与第三方原始错误码分离：原始码进 rawResponse，归一类错误码进 errorCode。
 * <p>这样不同渠道的同类失败可以统一聚合（"所有渠道的超时" vs "所有渠道的参数错误"）。
 */
public final class ChannelErrorCodes {

    /* 可重试 */
    public static final String TIMEOUT = "CHANNEL_TIMEOUT";
    public static final String NETWORK = "CHANNEL_NETWORK";
    public static final String SERVER_5XX = "CHANNEL_5XX";
    public static final String RATE_LIMITED = "CHANNEL_RATE_LIMITED";
    public static final String TOKEN_EXPIRED = "CHANNEL_TOKEN_EXPIRED";

    /* 不可重试 */
    public static final String AUTH_ERROR = "CHANNEL_AUTH_ERROR";
    public static final String INVALID_RECEIVER = "CHANNEL_INVALID_RECEIVER";
    public static final String TEMPLATE_DISABLED = "CHANNEL_TEMPLATE_DISABLED";
    public static final String PARAM_ERROR = "CHANNEL_PARAM_ERROR";
    public static final String QUOTA_EXHAUSTED = "CHANNEL_QUOTA_EXHAUSTED";

    /* 兜底 */
    public static final String UNKNOWN = "CHANNEL_UNKNOWN";

    private ChannelErrorCodes() {
    }
}
