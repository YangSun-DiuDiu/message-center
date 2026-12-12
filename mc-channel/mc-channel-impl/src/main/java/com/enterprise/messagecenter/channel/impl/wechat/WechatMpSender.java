package com.enterprise.messagecenter.channel.impl.wechat;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import com.enterprise.messagecenter.channel.api.MessageChannelSender;
import com.enterprise.messagecenter.channel.api.SendContext;
import com.enterprise.messagecenter.channel.api.SendResult;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信服务号模板消息。
 *
 * <p>模板变量映射规则：
 * <ol>
 *   <li>模板 extJson 中配置 {@code fieldMapping}（平台变量名 → 微信模板字段名）时按其映射</li>
 *   <li>未配置时直接用变量名作为微信 data 的 key</li>
 * </ol>
 * 微信模板字段通常是 first / keyword1..n / remark，与平台变量名往往不一致，
 * 因此 fieldMapping 是常规配置而非特例。
 */
@Component
public class WechatMpSender implements MessageChannelSender {

    private static final Logger log = LoggerFactory.getLogger(WechatMpSender.class);
    private static final String SEND_URL =
            "https://api.weixin.qq.com/cgi-bin/message/template/send?access_token=";

    private final WechatTokenManager tokenManager;
    private final RestTemplate restTemplate;

    public WechatMpSender(WechatTokenManager tokenManager,
                          @Qualifier("wechatRestTemplate") RestTemplate restTemplate) {
        this.tokenManager = tokenManager;
        this.restTemplate = restTemplate;
    }

    @Override
    public ChannelType type() {
        return ChannelType.WECHAT_MP;
    }

    @Override
    public SendResult send(SendContext context) {
        long start = System.currentTimeMillis();
        String appId = context.configString("appId", null);
        String appSecret = context.configString("appSecret", null);
        String templateId = context.getThirdPartyTemplateId();

        if (appId == null || appSecret == null) {
            return SendResult.failed(ChannelErrorCodes.AUTH_ERROR,
                    "渠道实例缺少 appId / appSecret 配置", elapsed(start));
        }
        if (templateId == null || templateId.isBlank()) {
            return SendResult.failed(ChannelErrorCodes.TEMPLATE_DISABLED,
                    "模板未配置第三方模板号（微信 template_id）", elapsed(start));
        }

        String body = buildBody(context, templateId);
        TokenFetch tokenFetch = tokenManager.getToken(appId, appSecret);
        if (!tokenFetch.isOk()) {
            // 永久性失败（appId/appSecret 错、IP 未白名单）→ 直接终态，人工改配置后重投；
            // 瞬时性失败（网络抖动、接口繁忙）→ 标可重试，交给重试阶梯，不能一枪打死
            return tokenFetch.isTransient()
                    ? SendResult.retryable(ChannelErrorCodes.NETWORK, tokenFetch.detail(), elapsed(start))
                    : SendResult.failed(ChannelErrorCodes.AUTH_ERROR, tokenFetch.detail(), elapsed(start));
        }

        SendResult first = doSend(tokenFetch.token(), body, context, start);
        if (first.isSuccess() || !ChannelErrorCodes.TOKEN_EXPIRED.equals(first.getErrorCode())) {
            return first;
        }

        // token 失效：作废缓存后重试一次。这是唯一允许在 sender 内部重试的场景——
        // 重试成本低且几乎必然成功，上抛给调度层会浪费一个 1 分钟的重试窗口。
        tokenManager.invalidate(appId);
        TokenFetch refreshed = tokenManager.getToken(appId, appSecret);
        if (!refreshed.isOk()) {
            // 拿不到新 token 就保留第一次的结果（TOKEN_EXPIRED 本身可重试），
            // 比用一个"取 token 失败"覆盖掉更贴近真实现场
            return first;
        }
        return doSend(refreshed.token(), body, context, start);
    }

    private SendResult doSend(String token, String body, SendContext context, long start) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<String> entity = new HttpEntity<>(body, headers);

            String response = restTemplate.postForObject(SEND_URL + token, entity, String.class);
            long cost = elapsed(start);
            Map<String, Object> result = JsonUtils.parse(response, new TypeReference<Map<String, Object>>() {
            });

            if (result == null) {
                return SendResult.retryable(ChannelErrorCodes.SERVER_5XX, "微信返回空响应", cost);
            }
            int errcode = result.get("errcode") == null ? -1 : Integer.parseInt(String.valueOf(result.get("errcode")));
            String errmsg = result.get("errmsg") == null ? "" : String.valueOf(result.get("errmsg"));

            if (errcode == 0) {
                Object msgid = result.get("msgid");
                return SendResult.success(msgid == null ? null : String.valueOf(msgid), cost)
                        .withRaw(maskBody(body), response);
            }
            return mapError(errcode, errmsg, cost, response);

        } catch (ResourceAccessException e) {
            return SendResult.retryable(ChannelErrorCodes.TIMEOUT,
                    "微信接口访问超时: " + e.getMessage(), elapsed(start));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            String detail = "微信 HTTP " + status + " " + e.getStatusText();
            // 关键：4xx 说明我们自己的请求有问题（网关层拒绝），重试必然同样失败，
            // 只有 5xx 与 429（限流）才值得再试
            if (status >= 500) {
                return SendResult.retryable(ChannelErrorCodes.SERVER_5XX, detail, elapsed(start));
            }
            if (status == 429) {
                return SendResult.retryable(ChannelErrorCodes.RATE_LIMITED, detail, elapsed(start));
            }
            return SendResult.failed(ChannelErrorCodes.PARAM_ERROR, detail, elapsed(start));
        } catch (Exception e) {
            log.error("wechat mp send failed unexpectedly, messageId={}", context.getMessageId(), e);
            return SendResult.retryable(ChannelErrorCodes.UNKNOWN,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), elapsed(start));
        }
    }

    @SuppressWarnings("unchecked")
    private String buildBody(SendContext context, String templateId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("touser", context.getReceiveValue());
        body.put("template_id", templateId);

        String url = context.extString("url", null);
        if (url != null && !url.isBlank()) {
            body.put("url", url);
        }
        String miniAppId = context.extString("miniprogramAppId", null);
        if (miniAppId != null && !miniAppId.isBlank()) {
            Map<String, Object> mini = new LinkedHashMap<>();
            mini.put("appid", miniAppId);
            mini.put("pagepath", context.extString("miniprogramPagePath", "pages/index/index"));
            body.put("miniprogram", mini);
        }

        Object mappingRaw = context.getExtConfig().get("fieldMapping");
        Map<String, Object> mapping = mappingRaw instanceof Map ? (Map<String, Object>) mappingRaw : Map.of();

        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : context.getVariables().entrySet()) {
            String fieldName = mapping.get(entry.getKey()) == null
                    ? entry.getKey()
                    : String.valueOf(mapping.get(entry.getKey()));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
            Object color = context.getExtConfig().get("color");
            if (color != null) {
                item.put("color", String.valueOf(color));
            }
            data.put(fieldName, item);
        }
        // 微信要求 data 非空
        if (data.isEmpty()) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("value", context.getContent() == null ? "" : context.getContent());
            data.put("first", fallback);
        }
        body.put("data", data);
        return JsonUtils.toJson(body);
    }

    private SendResult mapError(int errcode, String errmsg, long cost, String raw) {
        WechatErrorMapper.Classification c = WechatErrorMapper.classify(errcode);
        String msg = "[" + errcode + "] " + errmsg + "；" + c.hint();
        SendResult result = c.retryable()
                ? SendResult.retryable(c.errorCode(), msg, cost)
                : SendResult.failed(c.errorCode(), msg, cost);
        return result.withRaw(null, raw);
    }

    private String maskBody(String body) {
        return body.replaceAll("\"touser\":\"[^\"]*\"", "\"touser\":\"***\"");
    }

    private long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }
}
