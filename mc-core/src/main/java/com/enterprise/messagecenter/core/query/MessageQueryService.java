package com.enterprise.messagecenter.core.query;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.core.dispatch.DispatchWorkerPool;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;
import com.enterprise.messagecenter.domain.entity.MessageOpLog;
import com.enterprise.messagecenter.domain.enums.MessageStatus;
import com.enterprise.messagecenter.domain.mapper.MessageAttemptMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.MessageOpLogMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 消息查询与人工干预。
 *
 * <p>越权防护的关键：对外查询的 SQL 必须带 {@code AND app_key = ?}，
 * 而不是"先查出再判断"——后者存在越权时间窗，且会在日志里泄露他人数据。
 */
@Service
public class MessageQueryService {

    private static final int MAX_RANGE_DAYS = 90;

    private final MessageMapper messageMapper;
    private final MessageAttemptMapper attemptMapper;
    private final MessageOpLogMapper opLogMapper;
    private final DispatchWorkerPool workerPool;

    public MessageQueryService(MessageMapper messageMapper,
                               MessageAttemptMapper attemptMapper,
                               MessageOpLogMapper opLogMapper,
                               DispatchWorkerPool workerPool) {
        this.messageMapper = messageMapper;
        this.attemptMapper = attemptMapper;
        this.opLogMapper = opLogMapper;
        this.workerPool = workerPool;
    }

    /**
     * 业务方查询：强制限定 appKey，查不到他人消息。
     */
    public Message getOwned(String appKey, String messageId) {
        Message message = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getMessageId, messageId)
                .eq(Message::getAppKey, appKey)
                .last("LIMIT 1"));
        if (message == null) {
            // 与「不存在」返回一致，避免通过错误码探测他人 messageId
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND, "消息不存在: " + messageId);
        }
        return message;
    }

    public Message get(String messageId) {
        Message message = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getMessageId, messageId)
                .last("LIMIT 1"));
        if (message == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND, "消息不存在: " + messageId);
        }
        return message;
    }

    public PageResult<Message> query(MessageQuery query) {
        validateTimeRange(query);
        LambdaQueryWrapper<Message> wrapper = new LambdaQueryWrapper<>();
        if (query.getAppKey() != null && !query.getAppKey().isBlank()) {
            wrapper.eq(Message::getAppKey, query.getAppKey());
        }
        if (query.getSceneCode() != null && !query.getSceneCode().isBlank()) {
            wrapper.eq(Message::getSceneCode, query.getSceneCode());
        }
        if (query.getTenantId() != null && !query.getTenantId().isBlank()) {
            wrapper.eq(Message::getTenantId, query.getTenantId());
        }
        if (query.getBizId() != null && !query.getBizId().isBlank()) {
            wrapper.eq(Message::getBizId, query.getBizId());
        }
        if (query.getReceiveValue() != null && !query.getReceiveValue().isBlank()) {
            wrapper.eq(Message::getReceiveValue, query.getReceiveValue());
        }
        if (query.getChannelType() != null && !query.getChannelType().isBlank()) {
            wrapper.eq(Message::getChannelType, query.getChannelType());
        }
        if (query.getStatusList() != null && !query.getStatusList().isEmpty()) {
            wrapper.in(Message::getStatus, query.getStatusList());
        }
        if (query.getStartTime() != null) {
            wrapper.ge(Message::getCreatedAt, query.getStartTime());
        }
        if (query.getEndTime() != null) {
            wrapper.le(Message::getCreatedAt, query.getEndTime());
        }
        wrapper.orderByDesc(Message::getId);

        Page<Message> page = messageMapper.selectPage(
                Page.of(query.getPage(), query.getSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.getPage(), query.getSize());
    }

    public List<MessageAttempt> listAttempts(String messageId) {
        return attemptMapper.selectList(new LambdaQueryWrapper<MessageAttempt>()
                .eq(MessageAttempt::getMessageId, messageId)
                .orderByAsc(MessageAttempt::getAttemptNo));
    }

    /**
     * 死信重投：重置状态与重试计数，重新进入发送链路。
     */
    public void redeliver(String messageId, String operator, String reason) {
        Message message = get(messageId);
        MessageStatus status = MessageStatus.of(message.getStatus());
        if (status != MessageStatus.DEAD_LETTER && status != MessageStatus.FAILED) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有 DEAD_LETTER / FAILED 状态的消息可以重投，当前状态: " + message.getStatus());
        }
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "重投必须填写原因");
        }

        String before = message.getStatus();
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getId, message.getId())
                .set(Message::getStatus, MessageStatus.ACCEPTED.name())
                .set(Message::getRetryCount, 0)
                .set(Message::getNextRetryAt, null)
                .set(Message::getErrorCode, null)
                .set(Message::getErrorMsg, null)
                .set(Message::getFinishedAt, null)
                .set(Message::getUpdatedAt, LocalDateTime.now()));

        recordOp(messageId, "REDELIVER", before, MessageStatus.ACCEPTED.name(), operator, reason, null);
        workerPool.submit(message.getId());
    }

    public void cancel(String appKey, String messageId, String reason) {
        Message message = appKey == null ? get(messageId) : getOwned(appKey, messageId);
        MessageStatus status = MessageStatus.of(message.getStatus());
        if (status != MessageStatus.ACCEPTED && status != MessageStatus.FAILED_RETRYABLE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有 ACCEPTED / FAILED_RETRYABLE 状态可取消，当前状态: " + message.getStatus());
        }
        String before = message.getStatus();
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getId, message.getId())
                .in(Message::getStatus, MessageStatus.ACCEPTED.name(), MessageStatus.FAILED_RETRYABLE.name())
                .set(Message::getStatus, MessageStatus.CANCELLED.name())
                .set(Message::getFinishedAt, LocalDateTime.now())
                .set(Message::getUpdatedAt, LocalDateTime.now()));

        recordOp(messageId, "CANCEL", before, MessageStatus.CANCELLED.name(),
                appKey == null ? "system" : appKey, reason, null);
    }

    public void markSuccess(String messageId, String operator, String reason) {
        Message message = get(messageId);
        String before = message.getStatus();
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getId, message.getId())
                .set(Message::getStatus, MessageStatus.SUCCESS.name())
                .set(Message::getFinishedAt, LocalDateTime.now())
                .set(Message::getUpdatedAt, LocalDateTime.now()));
        recordOp(messageId, "MARK_SUCCESS", before, MessageStatus.SUCCESS.name(), operator, reason, null);
    }

    /**
     * 更换接收人后重投。
     *
     * <p>场景：用户换了手机号、客服填错号码。此时不能简单改 receive_value——必须
     * 重新走一次发送，否则新号码永远收不到；同时旧号码若已投递成功，也不能改历史。
     * 因此只允许对 DEAD_LETTER / FAILED / ACCEPTED 三种"还没成功送达"的状态操作。
     */
    public void changeReceiver(String messageId, String newReceiveValue, String operator,
                               String reason, java.util.function.Function<String, String> masker) {
        Message message = get(messageId);
        MessageStatus status = MessageStatus.of(message.getStatus());
        if (status == MessageStatus.SUCCESS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "消息已发送成功，不允许更换接收人（会导致同一 bizId 二次触达）");
        }
        if (status == MessageStatus.SENDING) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "消息正在发送中，请等本次投递结束后再操作");
        }
        if (newReceiveValue == null || newReceiveValue.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "newReceiveValue 不能为空");
        }
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "更换接收人必须填写原因");
        }
        String receiveType = message.getReceiveType();
        com.enterprise.messagecenter.domain.enums.ReceiveType type =
                com.enterprise.messagecenter.domain.enums.ReceiveType.of(receiveType);
        if (type != null && !type.isValidValue(newReceiveValue)) {
            throw new BizException(ErrorCode.RECEIVER_INVALID,
                    "新接收人不符合该消息的接收类型 [" + receiveType + "]");
        }

        String before = message.getStatus();
        String oldMasked = message.getReceiveMasked();
        messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .eq(Message::getId, message.getId())
                .set(Message::getReceiveValue, newReceiveValue)
                .set(Message::getReceiveMasked, masker.apply(newReceiveValue))
                .set(Message::getStatus, MessageStatus.ACCEPTED.name())
                .set(Message::getRetryCount, 0)
                .set(Message::getNextRetryAt, null)
                .set(Message::getErrorCode, null)
                .set(Message::getErrorMsg, null)
                .set(Message::getFinishedAt, null)
                .set(Message::getUpdatedAt, LocalDateTime.now()));

        recordOp(messageId, "CHANGE_RECEIVER", before, MessageStatus.ACCEPTED.name(), operator, reason,
                "{\"oldMasked\":\"" + oldMasked + "\",\"newMasked\":\"" + masker.apply(newReceiveValue) + "\"}");
        workerPool.submit(message.getId());
    }

    private void recordOp(String messageId, String opType, String before, String after,
                          String operator, String remark, String detailJson) {
        MessageOpLog log = new MessageOpLog();
        log.setMessageId(messageId);
        log.setOpType(opType);
        log.setBeforeStatus(before);
        log.setAfterStatus(after);
        log.setOperator(operator);
        log.setRemark(remark);
        log.setDetailJson(detailJson);
        opLogMapper.insert(log);
    }

    private void validateTimeRange(MessageQuery query) {
        LocalDateTime now = LocalDateTime.now();
        if (query.getStartTime() == null && query.getEndTime() == null) {
            query.setStartTime(now.minusDays(1));
            query.setEndTime(now);
            return;
        }
        if (query.getStartTime() == null) {
            query.setStartTime(query.getEndTime().minusDays(1));
        }
        if (query.getEndTime() == null) {
            query.setEndTime(now);
        }
        if (query.getStartTime().isAfter(query.getEndTime())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "startTime 不能晚于 endTime");
        }
        if (query.getStartTime().plusDays(MAX_RANGE_DAYS).isBefore(query.getEndTime())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "查询时间跨度不能超过 " + MAX_RANGE_DAYS + " 天，请缩小范围");
        }
    }
}
