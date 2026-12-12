package com.enterprise.messagecenter.channel.impl.aliyun;

import com.aliyuncs.DefaultAcsClient;
import com.aliyuncs.IAcsClient;
import com.aliyuncs.dysmsapi.model.v20170525.SendSmsRequest;
import com.aliyuncs.dysmsapi.model.v20170525.SendSmsResponse;
import com.aliyuncs.exceptions.ClientException;
import com.aliyuncs.exceptions.ServerException;
import com.aliyuncs.profile.DefaultProfile;
import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import com.enterprise.messagecenter.channel.api.MessageChannelSender;
import com.enterprise.messagecenter.channel.api.SendContext;
import com.enterprise.messagecenter.channel.api.SendResult;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.SocketTimeoutException;
import java.time.Duration;

/**
 * 阿里云短信。
 *
 * <p>关键约定：
 * <ul>
 *   <li>模板变量按键名映射（阿里云 TemplateParam 是 JSON 对象），顺序不影响结果，
 *       但平台仍按 variablesJson.order 保序传入，兼容其他位置参数的供应商。</li>
 *   <li>签名优先取模板上的 signName，回退到渠道实例的默认签名——支持同账号多签名。</li>
 *   <li>失败分类按阿里云 errorCode 精确判定，不做"所有异常都重试"。</li>
 * </ul>
 */
@Component
public class AliyunSmsSender implements MessageChannelSender {

    private static final Logger log = LoggerFactory.getLogger(AliyunSmsSender.class);

    /** IAcsClient 内部持有 HTTP 连接池，按实例缓存避免每次重建 */
    private final Cache<String, IAcsClient> clientCache = Caffeine.newBuilder()
            .maximumSize(50)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();

    @Override
    public ChannelType type() {
        return ChannelType.ALIYUN_SMS;
    }

    @Override
    public SendResult send(SendContext context) {
        long start = System.currentTimeMillis();
        String accessKeyId = context.configString("accessKeyId", null);
        String accessKeySecret = context.configString("accessKeySecret", null);
        String regionId = context.configString("regionId", "cn-hangzhou");
        String signName = context.getSignName() != null && !context.getSignName().isBlank()
                ? context.getSignName()
                : context.configString("signName", null);
        String templateCode = context.getThirdPartyTemplateId();

        if (accessKeyId == null || accessKeySecret == null) {
            return SendResult.failed(ChannelErrorCodes.AUTH_ERROR,
                    "渠道实例缺少 accessKeyId / accessKeySecret 配置", elapsed(start));
        }
        if (templateCode == null || templateCode.isBlank()) {
            return SendResult.failed(ChannelErrorCodes.TEMPLATE_DISABLED,
                    "模板未配置第三方模板号（thirdPartyTemplateId）", elapsed(start));
        }
        if (signName == null || signName.isBlank()) {
            return SendResult.failed(ChannelErrorCodes.PARAM_ERROR,
                    "模板与渠道实例均未配置短信签名", elapsed(start));
        }

        try {
            SendSmsRequest request = new SendSmsRequest();
            request.setPhoneNumbers(context.getReceiveValue());
            request.setSignName(signName);
            request.setTemplateCode(templateCode);
            request.setTemplateParam(JsonUtils.toJson(context.getVariables()));
            request.setSysConnectTimeout(Math.min(3000, context.getTimeoutMs()));
            request.setSysReadTimeout(context.getTimeoutMs());

            IAcsClient client = clientCache.get(
                    context.getChannelInstanceCode() + ":" + accessKeyId,
                    key -> new DefaultAcsClient(DefaultProfile.getProfile(regionId, accessKeyId, accessKeySecret)));

            SendSmsResponse response = client.getAcsResponse(request);
            long cost = elapsed(start);

            if ("OK".equalsIgnoreCase(response.getCode())) {
                return SendResult.success(response.getBizId(), cost)
                        .withRaw(maskRequest(request), JsonUtils.toJson(response));
            }
            return mapError(response.getCode(), response.getMessage(), cost, JsonUtils.toJson(response));

        } catch (ServerException e) {
            // ServerException 是 ClientException 的子类，必须放在前面捕获
            long cost = elapsed(start);
            return mapError(e.getErrCode(), e.getErrMsg(), cost,
                    "{\"serverException\":\"" + e.getErrCode() + "\"}");
        } catch (ClientException e) {
            long cost = elapsed(start);
            boolean timeout = e.getCause() instanceof SocketTimeoutException;
            return SendResult
                    .retryable(timeout ? ChannelErrorCodes.TIMEOUT : ChannelErrorCodes.NETWORK,
                            e.getErrMsg() == null ? e.getMessage() : e.getErrMsg(), cost)
                    .withRaw(null, "{\"clientException\":\"" + e.getErrCode() + "\"}");
        } catch (Exception e) {
            log.error("aliyun sms send failed unexpectedly, messageId={}", context.getMessageId(), e);
            return SendResult.retryable(ChannelErrorCodes.UNKNOWN,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), elapsed(start));
        }
    }

    /**
     * 阿里云错误码 → 平台归一类错误码，具体映射表见 {@link AliyunErrorMapper}。
     * <p>原则：只有"过一会儿可能恢复"的错误才标可重试；账号、模板、号码类问题重试无意义且会放大故障。
     */
    private SendResult mapError(String code, String message, long cost, String raw) {
        AliyunErrorMapper.Classification c = AliyunErrorMapper.classify(code);
        String detail = "[" + code + "] " + message + "；" + c.hint();
        SendResult result = c.retryable()
                ? SendResult.retryable(c.errorCode(), detail, cost)
                : SendResult.failed(c.errorCode(), detail, cost);
        return result.withRaw(null, raw);
    }

    private String maskRequest(SendSmsRequest request) {
        return "{\"phoneNumbers\":\"***\",\"signName\":\"" + request.getSignName()
                + "\",\"templateCode\":\"" + request.getTemplateCode() + "\"}";
    }

    private long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }
}
