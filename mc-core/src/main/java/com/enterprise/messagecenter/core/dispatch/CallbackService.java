package com.enterprise.messagecenter.core.dispatch;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.enterprise.messagecenter.infrastructure.config.ThreadPoolConfig;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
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
import java.util.concurrent.RejectedExecutionException;

/**
 * 回执回调。
 *
 * <p>只在终态（SUCCESS / FAILED / DEAD_LETTER）触发。回调带 HMAC-SHA256 签名，
 * 让业务方能验证报文确实来自平台，防止伪造回执触发业务动作。单租户模式下签名密钥
 * 取全局配置 {@code mc.callback.signing-secret}（不再有按接入方的 secret）。
 *
 * <p>回调幂等由业务方按 messageId 去重；平台侧重试是同一任务的状态变化，
 * 不会产生多条记录（uk_message 唯一）。
 *
 * <p><b>投递必须抢占</b>：扫描到的任务先用 {@code tryClaim} 原子置为「投递中」再发，
 * 否则两个实例同时扫描到同一条就会各发一次。历史实现是"查出来就发"，且整个投递
 * 过程跑在 30s 固定 TTL 的调度锁里——一旦某条回调的 readTimeout 把锁拖过期，
 * 第二个实例就会开始重复投递。现在投递移出锁、靠状态位互斥。
 */
@Service
public class CallbackService {

    private static final Logger log = LoggerFactory.getLogger(CallbackService.class);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    /** 待发（首次入队） */
    private static final int STATUS_PENDING = 0;
    /** 投递成功 */
    private static final int STATUS_SUCCESS = 1;
    /** 失败待重试 */
    private static final int STATUS_RETRY = 2;
    /** 放弃 */
    private static final int STATUS_ABANDON = 3;
    /** 投递中（抢占后的中间态） */
    private static final int STATUS_DELIVERING = 4;

    private final CallbackTaskMapper callbackTaskMapper;
    private final MessageMapper messageMapper;
    private final MessageAttemptMapper attemptMapper;
    private final CallbackUrlValidator urlValidator;
    private final MessageCenterMetrics metrics;
    private final MessageCenterProperties properties;
    private final RestTemplate restTemplate;
    private final ThreadPoolTaskExecutor callbackExecutor;

    public CallbackService(CallbackTaskMapper callbackTaskMapper,
                           MessageMapper messageMapper,
                           MessageAttemptMapper attemptMapper,
                           CallbackUrlValidator urlValidator,
                           MessageCenterMetrics metrics,
                           MessageCenterProperties properties,
                           @Qualifier(CallbackHttpConfig.CALLBACK_REST_TEMPLATE) RestTemplate restTemplate,
                           @Qualifier(ThreadPoolConfig.CALLBACK_EXECUTOR) ThreadPoolTaskExecutor callbackExecutor) {
        this.callbackTaskMapper = callbackTaskMapper;
        this.messageMapper = messageMapper;
        this.attemptMapper = attemptMapper;
        this.urlValidator = urlValidator;
        this.metrics = metrics;
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.callbackExecutor = callbackExecutor;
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
            task.setStatus(STATUS_PENDING);
            task.setRetryCount(0);
            callbackTaskMapper.insert(task);
        } catch (DuplicateKeyException e) {
            log.debug("callback task already exists, messageId={}", message.getMessageId());
        }
    }

    /**
     * 扫描并投递待发任务。由 RetryScheduler 触发（锁外调用）。
     *
     * <p>两步走：先原子抢占（status → 4），抢到的才提交线程池。
     * 抢占失败说明别的实例正在处理，直接跳过——这是多实例下不重复投递的关键。
     */
    public void processPending() {
        int batch = properties.getCallback().getBatchSize();
        int stuckSec = properties.getCallback().getStuckTimeoutSec();
        List<CallbackTask> tasks = callbackTaskMapper.selectPending(batch, stuckSec);
        for (CallbackTask task : tasks) {
            if (callbackTaskMapper.tryClaim(task.getId(), stuckSec) != 1) {
                log.debug("callback task claimed by another instance, taskId={}", task.getId());
                continue;
            }
            try {
                callbackExecutor.execute(() -> safeDeliver(task));
            } catch (RejectedExecutionException e) {
                // 线程池满：归还抢占，下一轮扫描重新捞取，不能让它卡在「投递中」
                callbackTaskMapper.releaseClaim(task.getId());
                log.warn("callback executor is full, task released for next round, taskId={}, messageId={}",
                        task.getId(), task.getMessageId());
            }
        }
    }

    /**
     * 投递入口的兜底：任何未预期异常都不能让任务停在「投递中」等 120s 回收。
     */
    private void safeDeliver(CallbackTask task) {
        try {
            deliver(task);
        } catch (Exception e) {
            log.error("callback delivery threw unexpectedly, taskId={}, messageId={}",
                    task.getId(), task.getMessageId(), e);
            try {
                callbackTaskMapper.releaseClaim(task.getId());
            } catch (Exception releaseError) {
                log.error("release callback claim failed, taskId={}", task.getId(), releaseError);
            }
        }
    }

    private void deliver(CallbackTask task) {
        String error = null;
        Integer httpStatus = null;
        try {
            urlValidator.assertSafe(task.getCallbackUrl());

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            // 单租户：签名密钥取全局配置，不再按 appKey 查凭证。
            // 未配置则不带签名头——业务方无法验真，生产必须配。
            String secret = properties.getCallback().getSigningSecret();
            if (secret != null && !secret.isBlank()) {
                String timestamp = String.valueOf(System.currentTimeMillis());
                headers.set("X-MC-Timestamp", timestamp);
                headers.set("X-MC-Signature", sign(secret, timestamp, task.getPayloadJson()));
            }

            ResponseEntity<String> response = restTemplate.postForEntity(
                    task.getCallbackUrl(),
                    new HttpEntity<>(task.getPayloadJson(), headers),
                    String.class);
            httpStatus = response.getStatusCode().value();

            if (response.getStatusCode().is2xxSuccessful()) {
                finish(task, STATUS_SUCCESS, httpStatus, null);
                metrics.recordCallback(true);
                return;
            }
            error = "HTTP " + httpStatus;
        } catch (com.enterprise.messagecenter.common.BizException e) {
            // 地址本身不合规（内网地址、协议错误）——重试也不会变好，直接放弃
            finish(task, STATUS_ABANDON, null, truncate(e.getMessage(), 480));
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
            finish(task, STATUS_ABANDON, httpStatus, truncate(error, 480));
            log.error("callback abandoned after {} retries, messageId={}",
                    ladder.size(), task.getMessageId());
            return;
        }
        int delay = ladder.get(nextRetry - 1);
        int rows = callbackTaskMapper.update(null, new LambdaUpdateWrapper<CallbackTask>()
                .eq(CallbackTask::getId, task.getId())
                // 只有仍由本次抢占持有的任务才能改回"待重试"：
                // 抢占有 stuckTimeoutSec 回收，超时后可能已被别的实例接管并投递成功
                .eq(CallbackTask::getStatus, STATUS_DELIVERING)
                .set(CallbackTask::getStatus, STATUS_RETRY)
                .set(CallbackTask::getRetryCount, nextRetry)
                .set(CallbackTask::getNextRetryAt, LocalDateTime.now().plusSeconds(delay))
                .set(CallbackTask::getHttpStatus, httpStatus)
                .set(CallbackTask::getLastError, truncate(error, 480))
                .set(CallbackTask::getUpdatedAt, LocalDateTime.now()));
        if (rows == 0) {
            log.warn("callback claim lost before retry writeback, taskId={}, messageId={}",
                    task.getId(), task.getMessageId());
        }
    }

    private void finish(CallbackTask task, int status, Integer httpStatus, String error) {
        int rows = callbackTaskMapper.update(null, new LambdaUpdateWrapper<CallbackTask>()
                .eq(CallbackTask::getId, task.getId())
                .eq(CallbackTask::getStatus, STATUS_DELIVERING)
                .set(CallbackTask::getStatus, status)
                .set(CallbackTask::getHttpStatus, httpStatus)
                .set(CallbackTask::getLastError, truncate(error, 480))
                .set(CallbackTask::getUpdatedAt, LocalDateTime.now()));
        if (rows == 0) {
            // 抢占已失效（被卡死回收后由别的实例接管）：不回写主表，避免覆盖对方的结论
            log.warn("callback claim lost, skip status writeback, taskId={}, messageId={}",
                    task.getId(), task.getMessageId());
            return;
        }

        // 同步回写主表的 callback_status：否则消息会永久停在"待发(1)"，
        // 运维看板上的"回调积压"就永远是假的。
        // 映射关系见 schema.sql：0 无需 / 1 待发 / 2 成功 / 3 放弃
        int messageCallbackStatus = switch (status) {
            case STATUS_SUCCESS -> 2;
            case STATUS_ABANDON -> 3;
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
