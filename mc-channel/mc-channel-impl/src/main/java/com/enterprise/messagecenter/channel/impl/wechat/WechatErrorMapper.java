package com.enterprise.messagecenter.channel.impl.wechat;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;

import java.util.HashMap;
import java.util.Map;

/**
 * 微信服务号 errcode → 平台归一类错误码。
 *
 * <p>与 {@code AliyunErrorMapper} 同一套原则：errorCode 供监控聚合，retryable 单独决定
 * 调度层是否重试，未收录的码一律不可重试（宁可进死信等人工判断）。
 *
 * <p>几个容易搞错的点，都在代码里标了注释：
 * <ul>
 *   <li>{@code 50001} / {@code 50002} 虽然是 5 万段数字，但<b>不是</b>服务端故障：
 *       前者是"用户未授权该 API"，后者是"用户受限/被封禁"，重试都不会成功。</li>
 *   <li>{@code 41001} 是"缺少 access_token"，属于 token 类问题，应走令牌失效后的
 *       自动刷新重试，而不是当参数错误。</li>
 *   <li>{@code 45009} 接口日调用量超限、{@code 45011} 接口并发超限，都值得退避重试，
 *       但要盯住是不是在刷接口。</li>
 * </ul>
 */
final class WechatErrorMapper {

    record Classification(String errorCode, boolean retryable, String hint) {
    }

    private static final Classification DEFAULT =
            new Classification(ChannelErrorCodes.PARAM_ERROR, false, "未收录的 errcode，请查阅微信全局返回码文档后补充映射");

    private static final Map<Integer, Classification> TABLE = buildTable();

    private static Map<Integer, Classification> buildTable() {
        Map<Integer, Classification> m = new HashMap<>(48);

        // ── token 类：作废缓存后重发，几乎必然成功 ──
        Classification token = new Classification(ChannelErrorCodes.TOKEN_EXPIRED, true,
                "access_token 失效，触发一次强制刷新后重发");
        put(m, token, 40001, 40014, 42001, 41001, 42007);

        // ── 频次/并发超限：退避重试 ──
        Classification limited = new Classification(ChannelErrorCodes.RATE_LIMITED, true,
                "接口额度或并发超限，按重试阶梯退避并核查调用量");
        put(m, limited, 45009, 45011);

        // ── 真正的服务端繁忙 ──
        Classification s5xx = new Classification(ChannelErrorCodes.SERVER_5XX, true, "微信侧系统繁忙，等待重试");
        put(m, s5xx, -1);

        // ── 接收人问题：继续发只会积累投诉 ──
        Classification receiver = new Classification(ChannelErrorCodes.INVALID_RECEIVER, false,
                "openid 无效/已取关/用户受限，检查接收人来源与关注状态");
        // 50002 = 用户受限（如被冻结），不是 5xx
        put(m, receiver, 40003, 40032, 43004, 50002);

        // ── 模板问题：需运营在公众号后台处理 ──
        Classification template = new Classification(ChannelErrorCodes.TEMPLATE_DISABLED, false,
                "模板 ID 不存在或参数格式不符，请核对公众号后台模板");
        put(m, template, 40037, 41028, 41029, 41030);

        // ── 凭据/授权：配置层问题 ──
        Classification auth = new Classification(ChannelErrorCodes.AUTH_ERROR, false,
                "检查 appId/appSecret、IP 白名单与接口权限（认证服务号才有的接口）");
        // 50001 = 用户未授权该 API（非 5xx），48001 = API 功能未授权
        put(m, auth, 40013, 40125, 40164, 50001, 48001);

        // ── 参数问题 ──
        Classification param = new Classification(ChannelErrorCodes.PARAM_ERROR, false,
                "检查请求体字段与取值");
        put(m, param, 40002, 40005, 40006, 40008, 40035, 40036, 44002, 47001);

        return Map.copyOf(m);
    }

    private static void put(Map<Integer, Classification> m, Classification c, Integer... codes) {
        for (Integer code : codes) {
            m.put(code, c);
        }
    }

    static Classification classify(int errcode) {
        return TABLE.getOrDefault(errcode, DEFAULT);
    }

    private WechatErrorMapper() {
    }
}
