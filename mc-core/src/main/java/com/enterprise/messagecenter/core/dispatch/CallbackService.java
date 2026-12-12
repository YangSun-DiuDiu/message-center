package com.enterprise.messagecenter.core.dispatch;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.messagecenter.auth.AppCredential;
import com.enterprise.messagecenter.auth.CredentialCache;
import com.enterprise.messagecenter.common.HashUtils;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.core.guard.CallbackUrlValidator;
import com.enterprise.messagecenter.domain.entity.CallbackTask;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;
import com.enterprise.messagecenter.domain.mapper.CallbackTaskMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.MessageAttemptMapper;
import com.enterprise.messagecenter.infrastructure.config.CallbackHttpConfig;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 回执回调。
 *
 * <p>只在终态（SUCCESS / FAILED / DEAD_LETTER）触发。回调必须带 HMAC 签名，
 * 让业务方能验证报文确实来自平台，防止伪造回执触发业务动作。
 *
 * <p>回调幂等由业务方按 messageId 去重；平台侧重试是同一任务的状态变化，
 * 不会产生多条记录（uk_message 唯一）。
 */
@Service
public class CallbackService {

    private static final Logger log = LoggerFactory.getLogger(CallbackService.class);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    private final CallbackTaskMapper callbackTaskMapper;
    private final MessageMapper messageMapper;
    private final MessageAttemptMapper attemptMapper;
    private final CredentialCache credentialCache;
    private final CallbackUrlValidator urlValidator;
    private final MessageCenterMetrics metrics;
    private final MessageCenterProperties properties;
    private final RestTemplate restTemplate;

    public CallbackService(CallbackTaskMapper callbackTaskMapper,
                           MessageMapper messageMapper,
                           MessageAttemptMapper attemptMapper,
                           CredentialCache credentialCache,
                           CallbackUrlValidator urlValidator,
                           MessageCenterMetrics metrics,
                           MessageCenterProperties properties,
                           @Qualifier(CallbackHttpConfig.CALLBACK_REST_TEMPLATE) RestTemplate restTemplate) {
        this.callbackTaskMapper = callbackTaskMapper;
        this.messageMapper = messageMapper;
        this.attemptMapper = attemptMapper;
        this.credentialCache = credentialCache;
        this.urlValidator = urlValidator;
        this.metrics = metrics;
        this.properties = properties;
        this.restTemplate = restTemplate;
    }

    /**
     * 入队。一条消息只有一条回调任务，重复入队被唯一索引拦截后忽略。
     */
    public void enqueue(Message message) {
        if (message.getCallbackUrl() == null || message.getCallbackUrl().isBlank()) {
            return;
        }
        try {
            CallbackTask task = new CallbackTask();
            task.setMessageId(message.getMessageId());
            task.setAppKey(message.getAppKey());
            task.setCallbackUrl(message.getCallbackUrl());
            task.setPayloadJson(buildPayload(message));
            task.setStatus(0);
            task.setRetryCount(0);
            callbackTaskMapper.insert(task);
        } catch (DuplicateKeyException e) {
            log.debug("callback task already exists, messageId={}", message.getMessageId());
        }
    }

    /**
     * 扫描待投递任务。由 RetryScheduler 触发。
     */
    public void processPending() {
        int batch = properties.getCallback().getBatchSize();
        List<CallbackTask> tasks = callbackTaskMapper.selectPending(batch);
        for (CallbackTask task : tasks) {
            deliver(task);
        }
    }

    private void deliver(CallbackTask task) {
        String error = null;
        Integer httpStatus = null;
        try {
            urlValidator.assertSafe(task.getCallbackUrl());

            Optional<AppCredential> credentialOpt = credentialCache.get(task.getAppKey());
            if (credentialOpt.isEmpty()) {
                finish(task, 3, null, "appKey 已不存在，放弃回调");
                return;
            }
            String secret = credentialOpt.get().getAppSecret();
            String timestamp = String.valueOf(System.currentTimeMillis());
            String signature = sign(secret, timestamp, task.getPayloadJson());

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-MC-Timestamp", timestamp);
            headers.set("X-MC-Signature", signature);

            ResponseEntity<String> response = restTemplate.postForEntity(
                    task.getCallbackUrl(),
                    new HttpEntity<>(task.getPayloadJson(), headers),
                    String.class);
            httpStatus = response.getStatusCode().value();

            if (response.getStatusCode().is2xxSuccessful()) {
                finish(task, 1, httpStatus, null);
                metrics.recordCallback(true);
                return;
            }
            error = "HTTP " + httpStatus;
        } catch (com.enterprise.messagecenter.common.BizException e) {
            // 地址本身不合规（内网地址、协议错误）——重试也不会变好，直接放弃
            finish(task, 3, null, truncate(e.getMessage(), 480));
            log.error("callback url rejected permanently, messageId={}, url={}, reason={}",
                    task.getMessageId(), task.getCallbackUrl(), e.getMessage());
            metrics.recordCallback(false);
            return;
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("callback delivery failed, messageId={}, url={}, error={}",
                    task.getMessageId(), task.getCallbackUrl(), error);
        }

        metrics.recordCallback(false);
        int nextRetry = (task.getRetryCount() == null ? 0 : task.getRetryCount()) + 1;
        List<Integer> ladder = properties.getCallback().getRetryLadder();
        if (nextRetry > ladder.size()) {
            finish(task, 3, httpStatus, truncate(error, 480));
            log.error("callback abandoned after {} retries, messageId={}",
                    ladder.size(), task.getMessageId());
            return;
        }
        int delay = ladder.get(nextRetry - 1);
        callbackTaskMapper.update(null, new LambdaUpdateWrapper<CallbackTask>()
                .eq(CallbackTask::getId, task.getId())
                .set(CallbackTask::getStatus, 2)
                .set(CallbackTask::getRetryCount, nextRetry)
                .set(CallbackTask::getNextRetryAt, LocalDateTime.now().plusSeconds(delay))
                .set(CallbackTask::getHttpStatus, httpStatus)
                .set(CallbackTask::getLastError, truncate(error, 480))
                .set(CallbackTask::getUpdatedAt, LocalDateTime.now()));
    }

    private void finish(CallbackTask task, int status, Integer httpStatus, String error) {
        callbackTaskMapper.update(null, new LambdaUpdateWrapper<CallbackTask>()
                .eq(CallbackTask::getId, task.getId())
                .set(CallbackTask::getStatus, status)
                .set(CallbackTask::getHttpStatus, httpStatus)
                .set(CallbackTask::getLastError, truncate(error, 480))
                .set(CallbackTask::getUpdatedAt, LocalDateTime.now()));

        // 同步回写主表的 callback_status：否则消息会永久停在"待发(1)"，
        // 运维看板上的"回调积压"就永远是假的。1=成功 2=失败待重试 3=放弃
        int messageCallbackStatus = switch (status) {
            case 1 -> 2;
            case 3 -> 3;
            default -> 1;
        };
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getMessageId, task.getMessageId())
                .set(Message::getCallbackStatus, messageCallbackStatus)
                .set(Message::getUpdatedAt, LocalDateTime.now()));
    }

    private String buildPayload(Message message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageId", message.getMessageId());
        payload.put("appKey", message.getAppKey());
        payload.put("sceneCode", message.getSceneCode());
        payload.put("bizId", message.getBizId());
        payload.put("tenantId", message.getTenantId());
        payload.put("status", message.getStatus());
        payload.put("channelType", message.getChannelType());
        payload.put("thirdPartyMsgId", latestThirdPartyMsgId(message.getMessageId()));
        payload.put("errorCode", message.getErrorCode());
        payload.put("errorMsg", message.getErrorMsg());
        payload.put("retryCount", message.getRetryCount());
        payload.put("forced", message.getForceSend() != null && message.getForceSend() == 1);
        payload.put("mock", message.getMock() != null && message.getMock() == 1);
        // LocalDateTime 不带时区偏移，必须补上 ZoneId 才能用 XXX 输出 +08:00
        // （直接 format 会抛 UnsupportedTemporalTypeException: OffsetSeconds）
        payload.put("finishedAt", (message.getFinishedAt() == null
                ? LocalDateTime.now() : message.getFinishedAt())
                .atZone(java.time.ZoneId.systemDefault())
                .format(ISO));
        return JsonUtils.toJson(payload);
    }

    private String latestThirdPartyMsgId(String messageId) {
        try {
            MessageAttempt latest = attemptMapper.selectOne(new LambdaQueryWrapper<MessageAttempt>()
                    .eq(MessageAttempt::getMessageId, messageId)
                    .orderByDesc(MessageAttempt::getId)
                    .last("LIMIT 1"));
            return latest == null ? null : latest.getThirdPartyMsgId();
        } catch (Exception e) {
            return null;
        }
    }

    /** 回调签名：Base64(HMAC-SHA256(secret, timestamp + "\n" + sha256(body))) */
    private String sign(String secret, String timestamp, String body) throws Exception {
        String content = timestamp + "\n" + HashUtils.sha256Hex(body);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
