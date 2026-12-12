package com.enterprise.messagecenter.channel.impl;

import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import com.enterprise.messagecenter.channel.api.MockChannelSender;
import com.enterprise.messagecenter.channel.api.SendContext;
import com.enterprise.messagecenter.channel.api.SendResult;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MOCK 渠道。
 *
 * <p><b>不是</b> {@code if (mock) return success} 的短路分支：它走完整的 SendContext 构造与
 * SendResult 返回，只是不发起真实 HTTP。这样链路问题（变量缺失、模板渲染、调度状态机）
 * 依然能被测出来。
 *
 * <p>行为由渠道实例的 configJson 控制：
 * <pre>
 * { "mockResult": "SUCCESS|RETRYABLE|NON_RETRYABLE|TIMEOUT",
 *   "mockDelayMs": 0,
 *   "mockFailTimes": 0 }        // 前 N 次失败，用于验证重试链路
 * </pre>
 */
@Component
public class MockSender implements MockChannelSender {

    private static final Logger log = LoggerFactory.getLogger(MockSender.class);

    private final StringRedisTemplate redis;

    public MockSender(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public ChannelType type() {
        return null;
    }

    @Override
    public SendResult send(SendContext context) {
        long start = System.currentTimeMillis();

        int delayMs = context.configInt("mockDelayMs", 0);
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        String behavior = context.configString("mockResult", "SUCCESS").toUpperCase();
        int failTimes = context.configInt("mockFailTimes", 0);
        if (failTimes > 0 && shouldFailByCounter(context.getMessageId(), failTimes)) {
            behavior = "RETRYABLE";
        }

        long cost = System.currentTimeMillis() - start;
        String mockMsgId = "MOCK-" + context.getMessageId() + "-" + context.getAttemptNo();

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("mock", true);
        raw.put("behavior", behavior);
        raw.put("receiveValue", context.getReceiveValue());
        raw.put("thirdPartyTemplateId", context.getThirdPartyTemplateId());
        raw.put("variables", context.getVariables());
        String rawJson = JsonUtils.toJson(raw);

        log.info("mock send, messageId={}, behavior={}, costMs={}",
                context.getMessageId(), behavior, cost);

        return switch (behavior) {
            case "RETRYABLE" -> SendResult
                    .retryable(ChannelErrorCodes.TIMEOUT, "mock simulated retryable failure", cost)
                    .withRaw(rawJson, "{\"mockError\":\"retryable\"}");
            case "NON_RETRYABLE" -> SendResult
                    .failed(ChannelErrorCodes.INVALID_RECEIVER, "mock simulated non-retryable failure", cost)
                    .withRaw(rawJson, "{\"mockError\":\"non_retryable\"}");
            case "TIMEOUT" -> SendResult
                    .retryable(ChannelErrorCodes.TIMEOUT, "mock simulated timeout", cost)
                    .withRaw(rawJson, "{\"mockError\":\"timeout\"}");
            default -> SendResult.success(mockMsgId, cost).withRaw(rawJson, "{\"mockSuccess\":true}");
        };
    }

    private boolean shouldFailByCounter(String messageId, int failTimes) {
        try {
            String key = "mc:mock:attempt:" + messageId;
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofHours(1));
            }
            return count != null && count <= failTimes;
        } catch (Exception e) {
            log.warn("mock counter failed, treat as fail", e);
            return true;
        }
    }
}
