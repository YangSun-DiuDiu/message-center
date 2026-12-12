package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.common.SensitiveMasker;
import com.enterprise.messagecenter.core.query.MessageQuery;
import com.enterprise.messagecenter.core.query.MessageQueryService;
import com.enterprise.messagecenter.domain.entity.CallbackTask;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;
import com.enterprise.messagecenter.domain.entity.MessageOpLog;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.MessageStatus;
import com.enterprise.messagecenter.domain.mapper.CallbackTaskMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.MessageOpLogMapper;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发送日志与死信处理。
 *
 * <p>管理端查询不受 appKey 限制（运营需要跨接入方排查），因此这一层必须由角色控制：
 * 列表与详情 VIEWER 可见，但 receive_value 仍按脱敏返回，
 * 只有显式传 {@code revealReceiver=true} 且角色 ≥ OPERATOR 时才返回明文。
 */
@RestController
@RequestMapping("/admin/v1/messages")
@RequireRole(AdminRole.VIEWER)
public class MessageAdminController {

    private final MessageQueryService queryService;
    private final MessageMapper messageMapper;
    private final MessageOpLogMapper opLogMapper;
    private final CallbackTaskMapper callbackTaskMapper;
    private final AuditService auditService;

    public MessageAdminController(MessageQueryService queryService, MessageMapper messageMapper,
                                  MessageOpLogMapper opLogMapper, CallbackTaskMapper callbackTaskMapper,
                                  AuditService auditService) {
        this.queryService = queryService;
        this.messageMapper = messageMapper;
        this.opLogMapper = opLogMapper;
        this.callbackTaskMapper = callbackTaskMapper;
        this.auditService = auditService;
    }

    /**
     * 多维筛选。时间范围默认近 1 天、最大 90 天，避免全表扫描打挂库。
     */
    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String appKey,
            @RequestParam(required = false) String sceneCode,
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String bizId,
            @RequestParam(required = false) String receiveValue,
            @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) String channelType,
            @RequestParam(required = false) Integer mock,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        MessageQuery query = new MessageQuery();
        query.setAppKey(appKey);
        query.setSceneCode(sceneCode);
        query.setTenantId(tenantId);
        query.setBizId(bizId);
        query.setReceiveValue(receiveValue);
        query.setChannelType(channelType);
        query.setStatusList(status);
        if (startDate != null) {
            query.setStartTime(startDate.atStartOfDay());
        }
        if (endDate != null) {
            query.setEndTime(endDate.plusDays(1).atStartOfDay().minusNanos(1));
        }
        query.setPage(page);
        query.setSize(size);

        PageResult<Message> result = queryService.query(query);
        // mock 是后置过滤：t_message.mock 不在 MessageQuery 的索引组合里，
        // 强行加进 WHERE 会破坏 idx_scene_time 的选择性。数据量增长后应单独建索引再下推。
        List<Map<String, Object>> records = new ArrayList<>();
        for (Message message : result.getRecords()) {
            if (mock != null && (message.getMock() != null && message.getMock() == 1) != (mock == 1)) {
                continue;
            }
            records.add(toListView(message));
        }
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @GetMapping("/{messageId}")
    public ApiResult<Map<String, Object>> detail(@PathVariable String messageId,
                                                 @RequestParam(defaultValue = "false") boolean revealReceiver) {
        Message message = queryService.get(messageId);
        Map<String, Object> view = toListView(message);
        view.put("variablesJson", message.getVariablesJson());
        view.put("renderedTitle", message.getRenderedTitle());
        view.put("renderedContent", message.getRenderedContent());
        view.put("requestId", message.getRequestId());
        view.put("clientIp", message.getClientIp());
        view.put("workerId", message.getWorkerId());
        view.put("dispatchAt", message.getDispatchAt());
        view.put("finishedAt", message.getFinishedAt());
        view.put("attempts", queryService.listAttempts(messageId));

        if (revealReceiver) {
            requireOperator();
            view.put("receiveValuePlain", message.getReceiveValue());
            view.put("revealNotice", "明文接收人仅用于故障排查，该次查看已记入审计");
            auditService.record("MESSAGE", "REVEAL_RECEIVER", messageId, null);
        }

        List<CallbackTask> callbacks = callbackTaskMapper.selectList(new LambdaQueryWrapper<CallbackTask>()
                .eq(CallbackTask::getMessageId, messageId)
                .orderByDesc(CallbackTask::getId));
        view.put("callbacks", callbacks.stream().map(callback -> {
            Map<String, Object> cb = new LinkedHashMap<>();
            cb.put("id", callback.getId());
            cb.put("status", callback.getStatus());
            cb.put("retryCount", callback.getRetryCount());
            cb.put("httpStatus", callback.getHttpStatus());
            cb.put("nextRetryAt", callback.getNextRetryAt());
            cb.put("lastError", callback.getLastError());
            cb.put("finishedAt", callback.getUpdatedAt());
            return cb;
        }).toList());
        return ApiResult.ok(view);
    }

    @GetMapping("/{messageId}/attempts")
    public ApiResult<List<MessageAttempt>> attempts(@PathVariable String messageId) {
        queryService.get(messageId);
        return ApiResult.ok(queryService.listAttempts(messageId));
    }

    @GetMapping("/{messageId}/ops")
    public ApiResult<List<MessageOpLog>> ops(@PathVariable String messageId) {
        return ApiResult.ok(opLogMapper.selectList(new LambdaQueryWrapper<MessageOpLog>()
                .eq(MessageOpLog::getMessageId, messageId)
                .orderByDesc(MessageOpLog::getId)));
    }

    /** 死信/失败重投。必须填原因，重投动作会进 op_log 与 audit_log 双份留痕 */
    @PostMapping("/{messageId}/redeliver")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> redeliver(@PathVariable String messageId,
                                                    @RequestBody ReasonRequest request) {
        String operator = AdminContext.currentUsername();
        queryService.redeliver(messageId, operator, request.getReason());
        auditService.record("MESSAGE", "REDELIVER", messageId, request.getReason());
        return ApiResult.ok(resultOf(messageId, "re-submitted to dispatch queue"));
    }

    @PostMapping("/{messageId}/cancel")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> cancel(@PathVariable String messageId,
                                                 @RequestBody ReasonRequest request) {
        queryService.cancel(null, messageId, request.getReason());
        auditService.record("MESSAGE", "CANCEL", messageId, request.getReason());
        return ApiResult.ok(resultOf(messageId, "cancelled"));
    }

    /** 标记成功：仅用于第三方侧已确认送达但平台没拿到回执的场景 */
    @PostMapping("/{messageId}/mark-success")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> markSuccess(@PathVariable String messageId,
                                                      @RequestBody ReasonRequest request) {
        if (request.getReason() == null || request.getReason().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING,
                    "标记成功会掩盖真实失败，必须填写依据（如第三方后台的 msgId 与投递记录）");
        }
        queryService.markSuccess(messageId, AdminContext.currentUsername(), request.getReason());
        auditService.record("MESSAGE", "MARK_SUCCESS", messageId, request.getReason());
        return ApiResult.ok(resultOf(messageId, "marked as SUCCESS"));
    }

    /** 更换接收人并重投（用户换号、坐席录错号码） */
    @PostMapping("/{messageId}/change-receiver")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> changeReceiver(@PathVariable String messageId,
                                                         @RequestBody ChangeReceiverRequest request) {
        String masked = SensitiveMasker.maskByReceiveType(
                queryService.get(messageId).getReceiveType(), request.getNewReceiveValue());
        queryService.changeReceiver(messageId, request.getNewReceiveValue(),
                AdminContext.currentUsername(), request.getReason(), value -> masked);
        auditService.record("MESSAGE", "CHANGE_RECEIVER", messageId,
                "newMasked=" + masked + ", reason=" + request.getReason());
        return ApiResult.ok(resultOf(messageId, "receiver changed, re-submitted"));
    }

    /**
     * 死信列表。死信是"平台已经尽力但仍失败"的消息，需要人工判断是补发还是联系业务方。
     */
    @GetMapping("/dead-letters")
    public ApiResult<PageResult<Map<String, Object>>> deadLetters(
            @RequestParam(required = false) String sceneCode,
            @RequestParam(required = false) String channelType,
            @RequestParam(required = false) String appKey,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        MessageQuery query = new MessageQuery();
        query.setSceneCode(sceneCode);
        query.setChannelType(channelType);
        query.setAppKey(appKey);
        query.setStatusList(List.of(MessageStatus.DEAD_LETTER.name()));
        query.setStartTime(LocalDateTime.now().minusDays(7));
        query.setEndTime(LocalDateTime.now());
        query.setPage(page);
        query.setSize(size);

        PageResult<Message> result = queryService.query(query);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toListView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    /** 近 7 天各状态量，用于后台首页概览卡片 */
    @GetMapping("/summary")
    public ApiResult<Map<String, Object>> summary() {
        LocalDateTime from = LocalDateTime.now().minusDays(7);
        List<Map<String, Object>> rows = messageMapper.countByStatus(from);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        long total = 0;
        for (Map<String, Object> row : rows) {
            Object status = row.get("status");
            Object cnt = row.get("cnt");
            long value = cnt == null ? 0 : ((Number) cnt).longValue();
            byStatus.put(status == null ? "UNKNOWN" : String.valueOf(status), value);
            total += value;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rangeFrom", from);
        result.put("rangeTo", LocalDateTime.now());
        result.put("total", total);
        result.put("byStatus", byStatus);
        return ApiResult.ok(result);
    }

    /* ------------------------------------------------------------------ */

    private void requireOperator() {
        AdminContext context = AdminContext.current();
        if (context == null || !context.getRole().atLeast(AdminRole.OPERATOR)) {
            throw new BizException(ErrorCode.ADMIN_FORBIDDEN,
                    "查看明文接收人需要 OPERATOR 及以上角色");
        }
    }

    private Map<String, Object> resultOf(String messageId, String message) {
        Message latest = queryService.get(messageId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("messageId", messageId);
        result.put("status", latest.getStatus());
        result.put("message", message);
        return result;
    }

    private Map<String, Object> toListView(Message message) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("messageId", message.getMessageId());
        view.put("appKey", message.getAppKey());
        view.put("sceneCode", message.getSceneCode());
        view.put("tenantId", message.getTenantId());
        view.put("bizId", message.getBizId());
        view.put("receiveType", message.getReceiveType());
        view.put("receiveMasked", message.getReceiveMasked());
        view.put("channelType", message.getChannelType());
        view.put("channelInstanceCode", message.getChannelInstanceCode());
        view.put("templateVersion", message.getTemplateVersion());
        view.put("status", message.getStatus());
        view.put("retryCount", message.getRetryCount());
        view.put("maxRetry", message.getMaxRetry());
        view.put("nextRetryAt", message.getNextRetryAt());
        view.put("errorCode", message.getErrorCode());
        view.put("errorMsg", message.getErrorMsg());
        view.put("costMs", message.getCostMs());
        view.put("mock", message.getMock() != null && message.getMock() == 1);
        view.put("forceSend", message.getForceSend() != null && message.getForceSend() == 1);
        view.put("callbackUrl", message.getCallbackUrl());
        view.put("callbackStatus", message.getCallbackStatus());
        view.put("createdAt", message.getCreatedAt());
        view.put("finishedAt", message.getFinishedAt());
        return view;
    }

    @Data
    public static class ReasonRequest {
        private String reason;
    }

    @Data
    public static class ChangeReceiverRequest {
        private String newReceiveValue;
        private String reason;
    }
}
