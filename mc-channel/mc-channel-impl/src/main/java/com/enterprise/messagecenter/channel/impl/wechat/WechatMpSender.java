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
        String token = tokenManager.getToken(appId, appSecret);
        if (token == null) {
            return SendResult.failed(ChannelErrorCodes.AUTH_ERROR,
                    "获取微信 access_token 失败，请检查 appId/appSecret 与 IP 白名单", elapsed(start));
        }

        SendResult first = doSend(token, body, context, start);
        if (first.isSuccess() || first.getErrorCode() == null
                || !first.getErrorCode().equals(ChannelErrorCodes.TOKEN_EXPIRED)) {
            return first;
        }

        // token 失效：作废缓存后重试一次。这是唯一允许在 sender 内部重试的场景——
        // 重试成本低且几乎必然成功，上抛给调度层会浪费一个 1 分钟的重试窗口。
        tokenManager.invalidate(appId);
        String refreshed = tokenManager.getToken(appId, appSecret);
        if (refreshed == null) {
            return first;
        }
        return doSend(refreshed, body, context, start);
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
            String errorCode = status >= 500 ? ChannelErrorCodes.SERVER_5XX : ChannelErrorCodes.PARAM_ERROR;
            return SendResult.retryable(errorCode, "微信 HTTP " + status, elapsed(start));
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
        String errorCode;
        boolean retryable;
        switch (errcode) {
            case 40001, 40014, 42001 -> {
                errorCode = ChannelErrorCodes.TOKEN_EXPIRED;
                retryable = true;
            }
            case 45009, 45011 -> {
                errorCode = ChannelErrorCodes.RATE_LIMITED;
                retryable = true;
            }
            case -1, 50001, 50002 -> {
                errorCode = ChannelErrorCodes.SERVER_5XX;
                retryable = true;
            }
            case 40003, 43004, 40032 -> {
                errorCode = ChannelErrorCodes.INVALID_RECEIVER;
                retryable = false;
            }
            case 40037, 41028, 41029, 41030 -> {
                errorCode = ChannelErrorCodes.TEMPLATE_DISABLED;
                retryable = false;
            }
            case 40013, 40125, 40164 -> {
                errorCode = ChannelErrorCodes.AUTH_ERROR;
                retryable = false;
            }
            default -> {
                errorCode = ChannelErrorCodes.PARAM_ERROR;
                retryable = false;
            }
        }
        String msg = "[" + errcode + "] " + errmsg;
        SendResult result = retryable
                ? SendResult.retryable(errorCode, msg, cost)
                : SendResult.failed(errorCode, msg, cost);
        return result.withRaw(null, raw);
    }

    private String maskBody(String body) {
        return body.replaceAll("\"touser\":\"[^\"]*\"", "\"touser\":\"***\"");
    }

    private long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }
}
