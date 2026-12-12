package com.enterprise.messagecenter.core.accept;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.auth.AppContext;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.HashUtils;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.common.SensitiveMasker;
import com.enterprise.messagecenter.common.SnowflakeIdGenerator;
import com.enterprise.messagecenter.core.dispatch.DispatchService;
import com.enterprise.messagecenter.core.dispatch.DispatchWorkerPool;
import com.enterprise.messagecenter.core.guard.IdempotentService;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.model.AcceptResult;
import com.enterprise.messagecenter.core.model.MessageCommand;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.MessageStatus;
import com.enterprise.messagecenter.domain.enums.SendMode;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.config.SysConfigService;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 消息受理编排。
 *
 * <p>职责：构造上下文 → 驱动责任链 → 落库 → 分派同步/异步发送。
 * <p>业务规则（模板、路由、渲染、校验）全部在责任链各环节中，本类只负责编排与结果装配。
 */
@Service
public class MessageAcceptService {

    private static final Logger log = LoggerFactory.getLogger(MessageAcceptService.class);

    private final List<AcceptHandler> handlers;
    private final MessageMapper messageMapper;
    private final IdempotentService idempotentService;
    private final DispatchService dispatchService;
    private final DispatchWorkerPool workerPool;
    private final SnowflakeIdGenerator idGenerator;
    private final SysConfigService sysConfigService;
    private final MessageCenterMetrics metrics;
    private final MessageCenterProperties properties;

    public MessageAcceptService(List<AcceptHandler> handlers,
                                MessageMapper messageMapper,
                                IdempotentService idempotentService,
                                DispatchService dispatchService,
                                DispatchWorkerPool workerPool,
                                SnowflakeIdGenerator idGenerator,
                                SysConfigService sysConfigService,
                                MessageCenterMetrics metrics,
                                MessageCenterProperties properties) {
        this.handlers = handlers;
        this.messageMapper = messageMapper;
        this.idempotentService = idempotentService;
        this.dispatchService = dispatchService;
        this.workerPool = workerPool;
        this.idGenerator = idGenerator;
        this.sysConfigService = sysConfigService;
        this.metrics = metrics;
        this.properties = properties;
    }

    public AcceptResult accept(MessageCommand command) {
        long start = System.currentTimeMillis();
        AcceptContext context = new AcceptContext();
        context.setCommand(command);
        context.setMessageId(generateMessageId());
        context.setDedupKey(HashUtils.dedupKey(
                command.getSceneCode(), command.getTenantId(), command.getBizId()));

        AppContext appContext = AppContext.current();
        context.setForced(resolveForceSend(command, appContext));

        try {
            for (AcceptHandler handler : handlers) {
                handler.handle(context);
            }
        } catch (IdempotentHitException hit) {
            AcceptResult result = buildDuplicateResult(hit.getMessageId());
            metrics.recordAccept(command.getAppKey(), command.getSceneCode(), "duplicated",
                    System.currentTimeMillis() - start);
            return result;
        } catch (BizException e) {
            idempotentService.release(context.getDedupKey(), context.getMessageId());
            metrics.recordReject(command.getAppKey(), command.getSceneCode(), e.getErrorCode().getCode());
            metrics.recordAccept(command.getAppKey(), command.getSceneCode(), "reject",
                    System.currentTimeMillis() - start);
            throw e;
        } catch (RuntimeException e) {
            idempotentService.release(context.getDedupKey(), context.getMessageId());
            metrics.recordAccept(command.getAppKey(), command.getSceneCode(), "error",
                    System.currentTimeMillis() - start);
            throw e;
        }

        applyMockFlag(context, appContext);
        resolveRetryPolicy(context);

        Message message;
        AcceptResult result;
        try {
            message = persist(context);
        } catch (IdempotentHitException hit) {
            AcceptResult duplicate = buildDuplicateResult(hit.getMessageId());
            metrics.recordAccept(command.getAppKey(), command.getSceneCode(), "duplicated",
                    System.currentTimeMillis() - start);
            return duplicate;
        }

        if (command.getSendMode() == SendMode.ASYNC) {
            workerPool.submit(message.getId());
            result = AcceptResult.accepted(message.getMessageId(), MessageStatus.ACCEPTED);
        } else {
            result = dispatchService.dispatchSync(message, context);
        }

        result.setDuplicated(false);
        result.setForced(context.isForced());
        result.setMock(context.isMock());
        if (result.getChannelType() == null) {
            result.setChannelType(context.getChannelType());
        }
        if (result.getChannelInstanceCode() == null) {
            result.setChannelInstanceCode(context.getChannelInstance().getInstanceCode());
        }

        metrics.recordAccept(command.getAppKey(), command.getSceneCode(), "success",
                System.currentTimeMillis() - start);
        return result;
    }

    /**
     * forceSend 必须由接入方显式授权。未授权时直接拒绝，而不是静默降级为普通发送——
     * 静默降级会让运维误判"绕过成功"，掩盖真实的拦截原因。
     */
    private boolean resolveForceSend(MessageCommand command, AppContext appContext) {
        if (!command.isForceSend()) {
            return false;
        }
        if (appContext == null || !appContext.isForceSendAllowed()) {
            throw new BizException(ErrorCode.ADMIN_FORBIDDEN,
                    "接入方未获得 forceSend 授权，无法绕过幂等与黑名单");
        }
        log.warn("forceSend used, appKey={}, scene={}, bizId={}",
                command.getAppKey(), command.getSceneCode(), command.getBizId());
        return true;
    }

    private void applyMockFlag(AcceptContext context, AppContext appContext) {
        boolean globalMock = sysConfigService.getBool(SysConfigService.MOCK_GLOBAL_ENABLED, false);
        boolean appMock = appContext != null && appContext.isMockEnabled();
        boolean sceneMock = context.getScene() != null && context.getScene().isMockOn();
        boolean instanceMock = context.getChannelInstance() != null
                && context.getChannelInstance().isMockOn();
        context.setMock(globalMock || appMock || sceneMock || instanceMock);
    }

    private void resolveRetryPolicy(AcceptContext context) {
        List<Integer> ladder = null;
        String policyJson = context.getScene() == null ? null : context.getScene().getRetryPolicyJson();
        if (policyJson != null && !policyJson.isBlank()) {
            try {
                ladder = JsonUtils.parse(policyJson, new TypeReference<List<Integer>>() {
                });
            } catch (Exception e) {
                log.error("scene retry policy parse failed, scene={}, value={}",
                        context.sceneCode(), policyJson, e);
            }
        }
        if (ladder == null || ladder.isEmpty()) {
            ladder = properties.getRetry().getDefaultLadder();
        }
        int maxRetry = context.getScene() != null && context.getScene().getMaxRetry() != null
                ? context.getScene().getMaxRetry()
                : properties.getRetry().getMaxRetry();
        maxRetry = Math.min(maxRetry, ladder.size());

        context.setMaxRetry(maxRetry);
        context.setRetryLadder(ladder.stream().mapToInt(Integer::intValue).toArray());
    }

    private Message persist(AcceptContext context) {
        MessageCommand cmd = context.getCommand();
        Message message = new Message();
        message.setMessageId(context.getMessageId());
        message.setAppKey(cmd.getAppKey());
        message.setSceneCode(cmd.getSceneCode());
        message.setTenantId(cmd.getTenantId());
        message.setBizId(cmd.getBizId());
        message.setDedupKey(context.getDedupKey());
        message.setReceiveType(cmd.getReceiveType().name());
        message.setReceiveValue(cmd.getReceiveValue());
        message.setReceiveMasked(SensitiveMasker.maskByReceiveType(
                cmd.getReceiveType().name(), cmd.getReceiveValue()));
        message.setSendMode(cmd.getSendMode().name());
        message.setChannelType(context.getChannelType().name());
        message.setChannelInstanceCode(context.getChannelInstance().getInstanceCode());
        message.setTemplateId(context.getTemplate().getId());
        message.setTemplateVersion(context.getTemplate().getVersion());
        // 变量与渲染内容存原文：重试必须发送与首次完全一致的内容。
        // 脱敏只在展示层与日志层做，不在存储层做，否则重试会发错内容。
        message.setVariablesJson(JsonUtils.toJson(context.getConvertedVariables()));
        message.setRenderedTitle(context.getRenderedTitle());
        message.setRenderedContent(context.getRenderedContent());
        message.setStatus(MessageStatus.ACCEPTED.name());
        message.setRetryCount(0);
        message.setMaxRetry(context.getMaxRetry());
        message.setCallbackUrl(cmd.getCallbackUrl());
        message.setCallbackStatus(cmd.getCallbackUrl() == null || cmd.getCallbackUrl().isBlank() ? 0 : 1);
        message.setForceSend(context.isForced() ? 1 : 0);
        message.setMock(context.isMock() ? 1 : 0);
        message.setClientIp(cmd.getClientIp());
        message.setRequestId(cmd.getRequestId());

        try {
            messageMapper.insert(message);
            return message;
        } catch (DuplicateKeyException e) {
            // DB 唯一索引是幂等的最终防线：并发的另一个请求已经落库
            Message existing = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                    .eq(Message::getDedupKey, context.getDedupKey())
                    .last("LIMIT 1"));
            if (existing == null) {
                throw e;
            }
            int ttl = context.getScene() != null && context.getScene().getDedupWindowSeconds() != null
                    ? context.getScene().getDedupWindowSeconds() : 86400;
            idempotentService.overwrite(context.getDedupKey(), existing.getMessageId(), ttl);
            throw new IdempotentHitException(existing.getMessageId());
        }
    }

    private AcceptResult buildDuplicateResult(String messageId) {
        Message existing = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getMessageId, messageId)
                .last("LIMIT 1"));
        if (existing == null) {
            AcceptResult result = AcceptResult.accepted(messageId, MessageStatus.ACCEPTED);
            result.setDuplicated(true);
            return result;
        }
        AcceptResult result = AcceptResult.accepted(existing.getMessageId(),
                MessageStatus.of(existing.getStatus()));
        result.setDuplicated(true);
        result.setChannelType(existing.getChannelType() == null
                ? null : ChannelType.of(existing.getChannelType()));
        result.setChannelInstanceCode(existing.getChannelInstanceCode());
        result.setCostMs(existing.getCostMs());
        result.setForced(existing.getForceSend() != null && existing.getForceSend() == 1);
        result.setErrorCode(existing.getErrorCode());
        result.setErrorMsg(existing.getErrorMsg());
        return result;
    }

    private String generateMessageId() {
        return "MSG" + idGenerator.nextIdStr();
    }
}
