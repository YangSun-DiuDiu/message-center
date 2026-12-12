package com.enterprise.messagecenter.channel.impl.aliyun;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阿里云短信错误码映射单测。
 *
 * <p>重点锁死两类历史缺陷：
 * <ol>
 *   <li>{@code isp.SYSTEM_ERROR} 曾被归为 RATE_LIMITED，导致阿里云故障被误报成"我方被限流"；</li>
 *   <li>{@code Throttling.User} 等通用流控码未收录，落 default → UNKNOWN → 不可重试，
 *       真实限流场景直接进死信，而不是退避重试。</li>
 * </ol>
 */
class AliyunErrorMapperTest {

    @ParameterizedTest(name = "{0} → {1} (retryable={2})")
    @CsvSource({
            // 服务端故障：可重试。注意不能归 RATE_LIMITED，否则监控会把第三方故障读成我方限流
            "isp.SYSTEM_ERROR,              CHANNEL_5XX,            true",
            "isv.SYSTEM_ERROR,              CHANNEL_5XX,            true",
            "ServiceUnavailable,            CHANNEL_5XX,            true",
            "InternalError,                 CHANNEL_5XX,            true",
            // 流控：可重试
            "isv.BUSINESS_LIMIT_CONTROL,    CHANNEL_RATE_LIMITED,   true",
            "isv.DAY_LIMIT_CONTROL,         CHANNEL_RATE_LIMITED,   true",
            "Throttling,                    CHANNEL_RATE_LIMITED,   true",
            "Throttling.User,               CHANNEL_RATE_LIMITED,   true",
            "Throttling.Api,                CHANNEL_RATE_LIMITED,   true",
            // 号码维度流控曾被误归 PARAM_ERROR（不可重试），实际过一会儿就能发
            "isv.BUSINESS_LIMIT_CONTROL_BY_PHONE, CHANNEL_RATE_LIMITED, true",
            // 额度不足：不可重试，必须充值后人工重投
            "isv.AMOUNT_NOT_ENOUGH,         CHANNEL_QUOTA_EXHAUSTED, false",
            "isv.OUT_OF_SERVICE,            CHANNEL_QUOTA_EXHAUSTED, false",
            // 接收人问题
            "isv.MOBILE_NUMBER_ILLEGAL,     CHANNEL_INVALID_RECEIVER, false",
            "isv.BLACK_KEY_CONTROL_LIMIT,   CHANNEL_INVALID_RECEIVER, false",
            "isv.CUSTOMER_REFUSED,          CHANNEL_INVALID_RECEIVER, false",
            // 模板问题
            "isv.SMS_TEMPLATE_ILLEGAL,      CHANNEL_TEMPLATE_DISABLED, false",
            "isv.TEMPLATE_UNDER_REVIEW,     CHANNEL_TEMPLATE_DISABLED, false",
            // 凭据/签名/时钟
            "SignatureDoesNotMatch,         CHANNEL_AUTH_ERROR,     false",
            "InvalidAccessKeyId.NotFound,   CHANNEL_AUTH_ERROR,     false",
            "InvalidTimeStamp.Expired,      CHANNEL_AUTH_ERROR,     false",
            "isv.SMS_SIGNATURE_ILLEGAL,     CHANNEL_AUTH_ERROR,     false",
            // 参数问题
            "isv.PARAM_LENGTH_LIMIT,        CHANNEL_PARAM_ERROR,    false",
            "isv.TEMPLATE_MISSING_PARAMETERS, CHANNEL_PARAM_ERROR,  false",
    })
    @DisplayName("官方错误码逐条映射")
    void shouldMapOfficialCodes(String code, String expectedErrorCode, boolean expectedRetryable) {
        AliyunErrorMapper.Classification c = AliyunErrorMapper.classify(code);

        assertEquals(expectedErrorCode, c.errorCode(), "错误码归类不符: " + code);
        assertEquals(expectedRetryable, c.retryable(), "可重试判定不符: " + code);
        assertFalse(c.hint().isBlank(), "每条码都应给出处置建议: " + code);
    }

    @Test
    @DisplayName("SignatureNonceUsed 归参数类但可重试：SDK 每次请求会重新生成 nonce")
    void shouldAllowRetryForNonceReuse() {
        AliyunErrorMapper.Classification c = AliyunErrorMapper.classify("SignatureNonceUsed");

        assertEquals(ChannelErrorCodes.PARAM_ERROR, c.errorCode());
        assertTrue(c.retryable(), "nonce 重放重试即可成功，不能一枪打死");
    }

    @Test
    @DisplayName("未收录错误码默认不可重试，避免在重试阶梯上反复打第三方")
    void shouldNotRetryUnknownCode() {
        AliyunErrorMapper.Classification c = AliyunErrorMapper.classify("isv.SOMETHING_BRAND_NEW");

        assertEquals(ChannelErrorCodes.UNKNOWN, c.errorCode());
        assertFalse(c.retryable());
    }

    @Test
    @DisplayName("空错误码也要安全降级")
    void shouldHandleBlankCode() {
        assertEquals(ChannelErrorCodes.UNKNOWN, AliyunErrorMapper.classify(null).errorCode());
        assertEquals(ChannelErrorCodes.UNKNOWN, AliyunErrorMapper.classify("").errorCode());
        assertEquals(ChannelErrorCodes.UNKNOWN, AliyunErrorMapper.classify("   ").errorCode());
    }
}
