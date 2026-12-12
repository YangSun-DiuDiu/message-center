package com.enterprise.messagecenter.channel.impl.aliyun;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;

import java.util.HashMap;
import java.util.Map;

/**
 * 阿里云短信错误码 → 平台归一类错误码。
 *
 * <p>设计原则：
 * <ol>
 *   <li><b>errorCode 与 retryable 解耦</b>。errorCode 只负责聚合监控（"所有渠道的超时" vs
 *       "所有渠道的参数错误"），retryable 单独决定调度层是否还要再试一次。二者不能互相推导：
 *       例如 {@code SignatureNonceUsed} 归 PARAM_ERROR（参数类），但重试是有意义的——
 *       SDK 每次请求会重新生成 nonce，重试即成功。</li>
 *   <li><b>不可重试是默认值</b>。未知错误码落到 UNKNOWN + 不重试，宁可进死信等人工判断，
 *       也不做"所有异常都重试"——后者会让配置类错误在重试阶梯上反复打第三方接口，
 *       放大故障并消耗配额。</li>
 *   <li><b>hint 进日志</b>。每条码附一句处置建议，值班同学看日志即可定位，
 *       不必再去翻文档。</li>
 * </ol>
 *
 * <p>错误码来源：阿里云《国内消息API错误码》与 OpenAPI 通用错误码。表中未收录的码
 * 一律走 {@link #DEFAULT}。{@code isv.BUSINESS_LIMIT_CONTROL_BY_PHONE} 不在官方公开表中，
 * 但现网确有此返回，按"号码维度流控"保守归为限流（重试）。
 */
final class AliyunErrorMapper {

    /**
     * @param errorCode 平台归一类错误码，见 {@link ChannelErrorCodes}
     * @param retryable 调度层是否应再试
     * @param hint      处置建议，写入日志与发送明细
     */
    record Classification(String errorCode, boolean retryable, String hint) {
    }

    private static final Classification DEFAULT =
            new Classification(ChannelErrorCodes.UNKNOWN, false, "未收录的错误码，请查阅阿里云文档后补充映射");

    private static final Map<String, Classification> TABLE = buildTable();

    private static Map<String, Classification> buildTable() {
        Map<String, Classification> m = new HashMap<>(64);

        // ── 服务端故障：等一会儿可能恢复 ──
        Classification s5xx = new Classification(ChannelErrorCodes.SERVER_5XX, true, "第三方服务异常，等待重试");
        put(m, s5xx, "isp.SYSTEM_ERROR", "isv.SYSTEM_ERROR", "ServiceUnavailable",
                "InternalError", "isp.UNKNOWN_ERR_CODE", "isp.DAO_EXCEPTION");

        // ── 流控：退避重试有意义，但要盯住是不是在打第三方 ──
        Classification limited = new Classification(ChannelErrorCodes.RATE_LIMITED, true, "触发流控，按重试阶梯退避");
        put(m, limited, "isv.BUSINESS_LIMIT_CONTROL", "isv.BUSINESS_LIMIT_CONTROL_BY_PHONE",
                "isv.DAY_LIMIT_CONTROL", "isv.MONTH_LIMIT_CONTROL", "isv.FLOW_LIMIT",
                "Throttling", "Throttling.User", "Throttling.Api", "Throttling.Resource");

        // ── 额度/欠费：重试无用，必须人工充值或续订 ──
        Classification quota = new Classification(ChannelErrorCodes.QUOTA_EXHAUSTED, false,
                "账户余额或套餐不足，请充值后人工重投");
        put(m, quota, "isv.AMOUNT_NOT_ENOUGH", "isv.OUT_OF_SERVICE", "isv.ACCOUNT_ABNORMAL",
                "isv.ACCOUNT_NOT_EXISTS", "isv.PRODUCT_UNSUBSCRIBE", "isv.PRODUCT_UN_SUBSCRIPT");

        // ── 接收人问题：重试无意义，且继续发可能造成投诉 ──
        Classification receiver = new Classification(ChannelErrorCodes.INVALID_RECEIVER, false,
                "号码不可达或已退订，检查号码来源");
        put(m, receiver, "isv.MOBILE_NUMBER_ILLEGAL", "isv.BLACK_KEY_CONTROL_LIMIT",
                "isv.CUSTOMER_REFUSED", "isv.NO_NOT_EXIST");

        // ── 模板/内容被判不可用：需运营在控制台处理 ──
        Classification template = new Classification(ChannelErrorCodes.TEMPLATE_DISABLED, false,
                "模板未通过审核或被封禁，请检查控制台模板状态");
        put(m, template, "isv.SMS_TEMPLATE_ILLEGAL", "isv.TEMPLATE_UNDER_REVIEW",
                "isv.SMS_CONTENT_ILLEGAL", "isv.TEMPLATE_PARAMS_ILLEGAL",
                "template_parameter_count_illegal", "isv.SMS_TEST_TEMPLATE_PARAMS_ILLEGAL");

        // ── 凭据/签名/时钟：配置层问题，重试必然同样失败 ──
        Classification auth = new Classification(ChannelErrorCodes.AUTH_ERROR, false,
                "检查 AccessKey、签名报备与服务器时钟（NTP）");
        put(m, auth, "SignatureDoesNotMatch", "InvalidAccessKeyId.NotFound", "InvalidAccessKeyId.Inactive",
                "isp.RAM_PERMISSION_DENY", "Forbidden.RAM", "Forbidden.NoAuth", "UserStatusInvalid",
                "isv.SMS_SIGNATURE_ILLEGAL", "isv.SIGNATURE_NOT_MATCH", "isv.SMS_SIGN_ILLEGAL",
                "isv.SMS_SIGN_EMOJI_ILLEGAL", "isv.DENY_IP_RANGE",
                "InvalidTimeStamp.Expired", "InvalidTimeStamp.Format");

        // ── 参数问题：多数是平台侧渲染或契约问题 ──
        Classification param = new Classification(ChannelErrorCodes.PARAM_ERROR, false,
                "检查模板变量个数、长度与内容（是否含 URL）");
        put(m, param, "isv.PARAM_LENGTH_LIMIT", "isv.PARAM_NOT_SUPPORT_URL", "isv.ILLEGAL_ARGUMENT",
                "isv.INVALID_PARAMETERS", "PARAMS_ILLEGAL", "isv.MOBILE_COUNT_OVER_LIMIT",
                "isv.TEMPLATE_MISSING_PARAMETERS", "isv.INVALID_JSON_PARAM");

        // ── 特例：nonce 重复。归参数类但可重试（SDK 每次请求重新生成 nonce） ──
        m.put("SignatureNonceUsed", new Classification(ChannelErrorCodes.PARAM_ERROR, true,
                "请求被判定为重放，重试将生成新 nonce"));

        return Map.copyOf(m);
    }

    private static void put(Map<String, Classification> m, Classification c, String... codes) {
        for (String code : codes) {
            m.put(code, c);
        }
    }

    static Classification classify(String code) {
        if (code == null || code.isBlank()) {
            return DEFAULT;
        }
        return TABLE.getOrDefault(code, DEFAULT);
    }

    private AliyunErrorMapper() {
    }
}
