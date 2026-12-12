package com.enterprise.messagecenter.core.dispatch;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.messagecenter.channel.api.ChannelErrorCodes;
import com.enterprise.messagecenter.channel.api.MessageChannelSender;
import com.enterprise.messagecenter.channel.api.SendContext;
import com.enterprise.messagecenter.channel.api.SendResult;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.common.SensitiveMasker;
import com.enterprise.messagecenter.core.channel.ChannelSenderResolver;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.model.AcceptResult;
import com.enterprise.messagecenter.core.route.ChannelInstanceResolver;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.MessageStatus;
import com.enterprise.messagecenter.domain.mapper.MessageAttemptMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.crypto.ChannelConfigLoader;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 发送编排。
 *
 * <p>核心流程：原子抢占 → 重建发送上下文 → 调用渠道 → 落 attempt → 更新状态 → 触发回调。
 *
 * <p>两个关键设计：
 * <ol>
 *   <li><b>不在事务中调用渠道</b>：渠道 HTTP 耗时不可控，长事务会拖垮连接池。
 *       消息先以 ACCEPTED 提交，再发送，再单独更新。</li>
 *   <li><b>抢占而非锁行</b>：{@code UPDATE ... WHERE status=? } 判断影响行数，
 *       单语句原子、无长事务、多实例天然安全。</li>
 * </ol>
 */
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final MessageMapper messageMapper;
    private final MessageAttemptMapper attemptMapper;
    private final TemplateMapper templateMapper;
    private final ChannelInstanceResolver instanceResolver;
    private final ChannelSenderResolver senderResolver;
    private final ChannelConfigLoader configLoader;
    private final CallbackService callbackService;
    private final com.enterprise.messagecenter.core.route.SceneService sceneService;
    private final MessageCenterMetrics metrics;
    private final MessageCenterProperties properties;

    public DispatchService(MessageMapper messageMapper,
                           MessageAttemptMapper attemptMapper,
                           TemplateMapper templateMapper,
                           ChannelInstanceResolver instanceResolver,
                           ChannelSenderResolver senderResolver,
                           ChannelConfigLoader configLoader,
                           CallbackService callbackService,
                           com.enterprise.messagecenter.core.route.SceneService sceneService,
                           MessageCenterMetrics metrics,
                           MessageCenterProperties properties) {
        this.messageMapper = messageMapper;
        this.attemptMapper = attemptMapper;
        this.templateMapper = templateMapper;
        this.instanceResolver = instanceResolver;
        this.senderResolver = senderResolver;
        this.configLoader = configLoader;
        this.callbackService = callbackService;
        this.sceneService = sceneService;
        this.metrics = metrics;
        this.properties = properties;
    }

    /**
     * 同步发送：受理完成后立即调用渠道，返回本次结果。
     */
    public AcceptResult dispatchSync(Message message, AcceptContext context) {
        DispatchOutcome outcome = dispatch(message);

        AcceptResult result = AcceptResult.accepted(message.getMessageId(), outcome.getStatus());
        result.setChannelType(context.getChannelType());
        result.setChannelInstanceCode(context.getChannelInstance().getInstanceCode());
        result.setThirdPartyMsgId(outcome.getThirdPartyMsgId());
        result.setErrorCode(outcome.getErrorCode());
        result.setErrorMsg(outcome.getErrorMsg());
        result.setCostMs((int) outcome.getCostMs());
        if (outcome.getNextRetryAt() != null) {
            result.setNextRetryAt(outcome.getNextRetryAt().toString());
        }
        return result;
    }

    /**
     * 执行一次发送。可从同步链路、异步队列、重试调度三个入口调用。
     */
    public DispatchOutcome dispatch(Message message) {
        int stuckSec = properties.getDispatch().getStuckTimeoutSec();
        int claimed = messageMapper.tryClaim(message.getId(), properties.getInstanceId(), stuckSec);
        if (claimed == 0) {
            Message latest = messageMapper.selectById(message.getId());
            log.debug("message {} is not claimable, current status={}",
                    message.getMessageId(), latest == null ? "null" : latest.getStatus());
            return latest == null
                    ? DispatchOutcome.of(message)
                    : DispatchOutcome.of(latest);
        }

        Message current = messageMapper.selectById(message.getId());
        if (current == null) {
            return DispatchOutcome.of(message);
        }

        long start = System.currentTimeMillis();
        SendResult sendResult = doSend(current);
        long cost = System.currentTimeMillis() - start;

        saveAttempt(current, sendResult, cost);
        DispatchOutcome outcome = applyResult(current, sendResult, cost);

        metrics.recordSend(current.getChannelType(), current.getChannelInstanceCode(),
                current.getSceneCode(), sendResult.isSuccess(), cost);
        if (!sendResult.isSuccess()) {
            metrics.recordSendError(current.getChannelType(), sendResult.getErrorCode());
        }
        return outcome;
    }

    private SendResult doSend(Message message) {
        ChannelType channelType = ChannelType.of(message.getChannelType());
        if (channelType == null) {
            return SendResult.failed(ChannelErrorCodes.PARAM_ERROR,
                    "未知渠道类型: " + message.getChannelType(), 0);
        }

        Optional<ChannelInstance> instanceOpt = instanceResolver.get(message.getChannelInstanceCode());
        if (instanceOpt.isEmpty()) {
            return SendResult.failed(ChannelErrorCodes.AUTH_ERROR,
                    "渠道实例不存在: " + message.getChannelInstanceCode(), 0);
        }
        ChannelInstance instance = instanceOpt.get();
        if (!instance.isEnabled()) {
            return SendResult.failed(ChannelErrorCodes.AUTH_ERROR,
                    "渠道实例已停用: " + instance.getInstanceCode(), 0);
        }

        Template template = message.getTemplateId() == null
                ? null : templateMapper.selectById(message.getTemplateId());
        if (template == null) {
            return SendResult.failed(ChannelErrorCodes.TEMPLATE_DISABLED,
                    "消息关联的模板已被删除，无法重试", 0);
        }

        SendContext context = buildContext(message, template, instance);
        try {
            MessageChannelSender sender = senderResolver.resolve(channelType, context.isMock());
            return sender.send(context);
        } catch (Exception e) {
            // sender 约定不抛异常，这里是最后一道兜底，避免单条消息把调度线程带崩
            log.error("channel sender threw unexpectedly, messageId={}", message.getMessageId(), e);
            return SendResult.retryable(ChannelErrorCodes.UNKNOWN,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), 0);
        }
    }

    @SuppressWarnings("unchecked")
    private SendContext buildContext(Message message, Template template, ChannelInstance instance) {
        SendContext context = new SendContext();
        context.setMessageId(message.getMessageId());
        context.setSceneCode(message.getSceneCode());
        context.setTenantId(message.getTenantId());
        context.setChannelType(message.getChannelType());
        context.setChannelInstanceCode(instance.getInstanceCode());
        context.setReceiveType(message.getReceiveType());
        context.setReceiveValue(message.getReceiveValue());
        context.setTitle(message.getRenderedTitle());
        context.setContent(message.getRenderedContent());
        context.setThirdPartyTemplateId(template.getThirdPartyTemplateId());
        context.setSignName(template.getSignName());
        context.setAttemptNo(message.getRetryCount() == null ? 1 : message.getRetryCount() + 1);
        context.setTimeoutMs(instance.getTimeoutMs() == null ? 5000 : instance.getTimeoutMs());

        Map<String, Object> variables = JsonUtils.parse(message.getVariablesJson(),
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        context.setVariables(variables == null ? new LinkedHashMap<>() : variables);

        Map<String, Object> ext = JsonUtils.parse(template.getExtJson(),
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        context.setExtConfig(ext == null ? new LinkedHashMap<>() : ext);

        context.setInstanceConfig(configLoader.load(instance.getConfigJson()));
        context.setMock(message.getMock() != null && message.getMock() == 1);
        return context;
    }

    private void saveAttempt(Message message, SendResult result, long cost) {
        try {
            MessageAttempt attempt = new MessageAttempt();
            attempt.setMessageId(message.getMessageId());
            attempt.setAttemptNo(nextAttemptNo(message));
            attempt.setChannelType(message.getChannelType());
            attempt.setChannelInstanceCode(message.getChannelInstanceCode());
            attempt.setRequestPayload(SensitiveMasker.maskAll(result.getRawRequest()));
            attempt.setResponsePayload(SensitiveMasker.maskAll(result.getRawResponse()));
            attempt.setThirdPartyMsgId(result.getThirdPartyMsgId());
            attempt.setSuccess(result.isSuccess() ? 1 : 0);
            attempt.setRetryable(result.isRetryable() ? 1 : 0);
            attempt.setErrorCode(result.getErrorCode());
            attempt.setErrorMsg(truncate(result.getErrorMsg(), 480));
            attempt.setCostMs((int) cost);
            attempt.setMock(message.getMock() != null && message.getMock() == 1 ? 1 : 0);
            attemptMapper.insert(attempt);
        } catch (Exception e) {
            // attempt 落库失败不能阻断主流程，否则消息会卡在 SENDING
            log.error("save attempt failed, messageId={}", message.getMessageId(), e);
        }
    }

    /**
     * 计算本次尝试序号。
     *
     * <p>不能用 {@code retryCount + 1}：人工重投会把 {@code retry_count} 重置为 0，
     * 这样重投后第一条尝试又变成 1，撞上 {@code uk_message_attempt} 唯一索引，
     * 导致重投后的发送明细全部丢失（只报错不落库，排查时看不到现场）。
     *
     * <p>尝试序号必须由历史最大值决定——它是"第几次真实调用渠道"的物理事实，
     * 与应用层的重试计数是两回事。
     */
    private int nextAttemptNo(Message message) {
        MessageAttempt latest = attemptMapper.selectOne(new LambdaQueryWrapper<MessageAttempt>()
                .eq(MessageAttempt::getMessageId, message.getMessageId())
                .orderByDesc(MessageAttempt::getAttemptNo)
                .last("LIMIT 1"));
        return latest == null || latest.getAttemptNo() == null ? 1 : latest.getAttemptNo() + 1;
    }

    private DispatchOutcome applyResult(Message message, SendResult result, long cost) {
        DispatchOutcome outcome = new DispatchOutcome();
        outcome.setCostMs(cost);
        outcome.setThirdPartyMsgId(result.getThirdPartyMsgId());
        outcome.setErrorCode(result.getErrorCode());
        outcome.setErrorMsg(result.getErrorMsg());

        int retryCount = message.getRetryCount() == null ? 0 : message.getRetryCount();
        int maxRetry = message.getMaxRetry() == null ? properties.getRetry().getMaxRetry() : message.getMaxRetry();

        if (result.isSuccess()) {
            updateTerminal(message, MessageStatus.SUCCESS, cost, null, null);
            outcome.setStatus(MessageStatus.SUCCESS);
            metrics.recordFinal(message.getSceneCode(), MessageStatus.SUCCESS.name());
            triggerCallback(message);
            return outcome;
        }

        boolean bestEffort = isBestEffort(message.getChannelInstanceCode());
        boolean canRetry = result.isRetryable() && !bestEffort && retryCount < maxRetry;

        if (canRetry) {
            LocalDateTime nextRetryAt = LocalDateTime.now()
                    .plusSeconds(nextDelaySeconds(message.getSceneCode(), retryCount));
            int nextRetryCount = retryCount + 1;
            messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                    .eq(Message::getId, message.getId())
                    .set(Message::getStatus, MessageStatus.FAILED_RETRYABLE.name())
                    .set(Message::getRetryCount, nextRetryCount)
                    .set(Message::getNextRetryAt, nextRetryAt)
                    .set(Message::getErrorCode, result.getErrorCode())
                    .set(Message::getErrorMsg, truncate(result.getErrorMsg(), 480))
                    .set(Message::getCostMs, (int) cost)
                    .set(Message::getUpdatedAt, LocalDateTime.now()));
            outcome.setStatus(MessageStatus.FAILED_RETRYABLE);
            outcome.setNextRetryAt(nextRetryAt);
            metrics.recordRetry(message.getChannelType(), nextRetryCount);
            log.warn("send failed, will retry, messageId={}, attempt={}/{}, retryAt={}, error={}",
                    message.getMessageId(), nextRetryCount, maxRetry, nextRetryAt, result.getErrorCode());
            return outcome;
        }

        MessageStatus terminal = (result.isRetryable() && !bestEffort)
                ? MessageStatus.DEAD_LETTER
                : MessageStatus.FAILED;
        updateTerminal(message, terminal, cost, result.getErrorCode(), result.getErrorMsg());
        outcome.setStatus(terminal);
        metrics.recordFinal(message.getSceneCode(), terminal.name());
        if (terminal == MessageStatus.DEAD_LETTER) {
            metrics.recordDeadLetter(message.getChannelType(), result.getErrorCode());
        }
        log.error("send finally failed, messageId={}, status={}, error={}, msg={}",
                message.getMessageId(), terminal, result.getErrorCode(), result.getErrorMsg());
        triggerCallback(message);
        return outcome;
    }

    private void updateTerminal(Message message, MessageStatus status, long cost,
                                String errorCode, String errorMsg) {
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getId, message.getId())
                .set(Message::getStatus, status.name())
                .set(Message::getCostMs, (int) cost)
                .set(Message::getErrorCode, errorCode)
                .set(Message::getErrorMsg, truncate(errorMsg, 480))
                .set(Message::getFinishedAt, LocalDateTime.now())
                .set(Message::getUpdatedAt, LocalDateTime.now()));
        message.setStatus(status.name());
        message.setCostMs((int) cost);
        message.setErrorCode(errorCode);
        message.setErrorMsg(errorMsg);
    }

    private void triggerCallback(Message message) {
        if (message.getCallbackUrl() == null || message.getCallbackUrl().isBlank()) {
            return;
        }
        try {
            callbackService.enqueue(message);
        } catch (Exception e) {
            log.error("enqueue callback failed, messageId={}", message.getMessageId(), e);
        }
    }

    private boolean isBestEffort(String instanceCode) {
        return instanceResolver.get(instanceCode)
                .map(ChannelInstance::isBestEffort)
                .orElse(false);
    }

    private int nextDelaySeconds(String sceneCode, int retryCount) {
        java.util.List<Integer> ladder = sceneService.getScene(sceneCode)
                .map(scene -> {
                    String json = scene.getRetryPolicyJson();
                    if (json == null || json.isBlank()) {
                        return null;
                    }
                    try {
                        return JsonUtils.parse(json, new TypeReference<java.util.List<Integer>>() {
                        });
                    } catch (Exception e) {
                        log.error("parse retry policy failed, scene={}, value={}", sceneCode, json, e);
                        return null;
                    }
                })
                .filter(list -> list != null && !list.isEmpty())
                .orElse(properties.getRetry().getDefaultLadder());

        if (ladder == null || ladder.isEmpty()) {
            return 60;
        }
        int idx = Math.min(retryCount, ladder.size() - 1);
        return ladder.get(idx);
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
