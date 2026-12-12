package com.enterprise.messagecenter.channel.impl.wechat;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 微信 errcode 映射单测。
 *
 * <p>重点锁死两类历史缺陷：
 * <ol>
 *   <li>{@code 50001}（用户未授权该 API）与 {@code 50002}（用户受限）曾被 5 万段数字
 *       误当成服务端故障而标可重试，结果每条消息都白跑三轮重试才进死信；</li>
 *   <li>{@code 41001}（缺少 access_token）未收录，落到 PARAM_ERROR 不可重试，
 *       丢失了"刷新 token 后重发"的机会。</li>
 * </ol>
 */
class WechatErrorMapperTest {

    @ParameterizedTest(name = "errcode {0} → {1} (retryable={2})")
    @CsvSource({
            // token 类：刷新后重发几乎必然成功
            "40001,  CHANNEL_TOKEN_EXPIRED,   true",
            "40014,  CHANNEL_TOKEN_EXPIRED,   true",
            "42001,  CHANNEL_TOKEN_EXPIRED,   true",
            "41001,  CHANNEL_TOKEN_EXPIRED,   true",
            // 频次/并发超限
            "45009,  CHANNEL_RATE_LIMITED,    true",
            "45011,  CHANNEL_RATE_LIMITED,    true",
            // 真·系统繁忙
            "-1,     CHANNEL_5XX,             true",
            // 50001/50002 不是 5xx
            "50001,  CHANNEL_AUTH_ERROR,      false",
            "50002,  CHANNEL_INVALID_RECEIVER, false",
            "48001,  CHANNEL_AUTH_ERROR,      false",
            // 接收人
            "40003,  CHANNEL_INVALID_RECEIVER, false",
            "43004,  CHANNEL_INVALID_RECEIVER, false",
            "40032,  CHANNEL_INVALID_RECEIVER, false",
            // 模板
            "40037,  CHANNEL_TEMPLATE_DISABLED, false",
            "41028,  CHANNEL_TEMPLATE_DISABLED, false",
            "41030,  CHANNEL_TEMPLATE_DISABLED, false",
            // 凭据
            "40013,  CHANNEL_AUTH_ERROR,      false",
            "40125,  CHANNEL_AUTH_ERROR,      false",
            "40164,  CHANNEL_AUTH_ERROR,      false",
            // 参数
            "47001,  CHANNEL_PARAM_ERROR,     false",
    })
    @DisplayName("微信全局返回码逐条映射")
    void shouldMapOfficialErrcodes(int errcode, String expectedErrorCode, boolean expectedRetryable) {
        WechatErrorMapper.Classification c = WechatErrorMapper.classify(errcode);

        assertEquals(expectedErrorCode, c.errorCode(), "错误码归类不符: " + errcode);
        assertEquals(expectedRetryable, c.retryable(), "可重试判定不符: " + errcode);
        assertFalse(c.hint().isBlank(), "每条码都应给出处置建议: " + errcode);
    }

    @Test
    @DisplayName("未收录 errcode 默认不可重试")
    void shouldNotRetryUnknownErrcode() {
        WechatErrorMapper.Classification c = WechatErrorMapper.classify(99999);

        assertEquals(ChannelErrorCodes.PARAM_ERROR, c.errorCode());
        assertFalse(c.retryable());
    }
}
