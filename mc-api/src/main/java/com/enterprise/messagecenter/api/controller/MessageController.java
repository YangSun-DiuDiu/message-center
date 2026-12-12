package com.enterprise.messagecenter.api.controller;

import com.enterprise.messagecenter.api.dto.MessageDetailResponse;
import com.enterprise.messagecenter.api.dto.SendMessageRequest;
import com.enterprise.messagecenter.api.dto.SendMessageResponse;
import com.enterprise.messagecenter.auth.AppContext;
import com.enterprise.messagecenter.auth.web.SignatureInterceptor;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.core.accept.MessageAcceptService;
import com.enterprise.messagecenter.core.accept.PreviewService;
import com.enterprise.messagecenter.core.model.AcceptResult;
import com.enterprise.messagecenter.core.model.MessageCommand;
import com.enterprise.messagecenter.core.model.PreviewResult;
import com.enterprise.messagecenter.core.query.MessageQuery;
import com.enterprise.messagecenter.core.query.MessageQueryService;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.enums.ReceiveType;
import com.enterprise.messagecenter.domain.enums.SendMode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 对外消息接口。
 */
@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {

    private final MessageAcceptService acceptService;
    private final PreviewService previewService;
    private final MessageQueryService queryService;

    public MessageController(MessageAcceptService acceptService,
                             PreviewService previewService,
                             MessageQueryService queryService) {
        this.acceptService = acceptService;
        this.previewService = previewService;
        this.queryService = queryService;
    }

    /**
     * 发送消息。默认同步模式；请求头 X-MC-Send-Mode: ASYNC 时立即返回 202 语义的受理结果。
     */
    @PostMapping
    public ApiResult<SendMessageResponse> send(@Valid @RequestBody SendMessageRequest request,
                                               HttpServletRequest httpRequest) {
        assertAppKeyMatches(request.getAppKey());
        MessageCommand command = toCommand(request, httpRequest);
        AcceptResult result = acceptService.accept(command);
        return ApiResult.ok(describe(result), SendMessageResponse.from(result));
    }

    /**
     * 响应 message 需要让调用方一眼看出「已受理但会在后台重试」——
     * 否则容易误判为失败而自行重发，造成双发。
     */
    private String describe(AcceptResult result) {
        if (result.isDuplicated()) {
            return "duplicated request, return original message";
        }
        if (result.getStatus() == null) {
            return "success";
        }
        return switch (result.getStatus()) {
            case SUCCESS -> "success";
            case ACCEPTED -> "accepted";
            case FAILED_RETRYABLE -> "accepted, will retry";
            case FAILED, DEAD_LETTER -> "accepted but delivery failed, see errorMsg";
            default -> "success";
        };
    }

    /**
     * 查询消息状态。只能查自己 appKey 下的消息。
     */
    @GetMapping("/{messageId}")
    public ApiResult<MessageDetailResponse> get(@PathVariable String messageId) {
        Message message = queryService.getOwned(AppContext.currentAppKey(), messageId);
        MessageDetailResponse response = MessageDetailResponse.from(message);
        response.setAttempts(queryService.listAttempts(messageId).stream()
                .map(MessageDetailResponse.AttemptView::from).toList());
        return ApiResult.ok(response);
    }

    /**
     * 渲染预览：不落库、不发送、不消耗配额。
     */
    @PostMapping("/preview")
    public ApiResult<PreviewResult> preview(@Valid @RequestBody SendMessageRequest request,
                                            HttpServletRequest httpRequest) {
        assertAppKeyMatches(request.getAppKey());
        MessageCommand command = toCommand(request, httpRequest);
        return ApiResult.ok(previewService.preview(command));
    }

    /**
     * 取消消息：仅 ACCEPTED / FAILED_RETRYABLE 可取消。
     */
    @PostMapping("/{messageId}/cancel")
    public ApiResult<Void> cancel(@PathVariable String messageId,
                                  @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        queryService.cancel(AppContext.currentAppKey(), messageId, reason);
        return ApiResult.ok(null);
    }

    /**
     * 按条件查询自己的消息。时间范围默认最近 24 小时，最长 90 天。
     */
    @GetMapping
    public ApiResult<PageResult<MessageDetailResponse>> list(
            @RequestParam(required = false) String sceneCode,
            @RequestParam(required = false) String bizId,
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {

        MessageQuery query = new MessageQuery();
        query.setAppKey(AppContext.currentAppKey());
        query.setSceneCode(sceneCode);
        query.setBizId(bizId);
        query.setTenantId(tenantId);
        query.setStartTime(startTime);
        query.setEndTime(endTime);
        query.setPage(page);
        query.setSize(size);
        if (status != null && !status.isBlank()) {
            query.setStatusList(Arrays.stream(status.split(",")).map(String::trim).toList());
        }

        PageResult<Message> result = queryService.query(query);
        List<MessageDetailResponse> records = result.getRecords().stream()
                .map(MessageDetailResponse::from).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), result.getPage(), result.getSize()));
    }

    private void assertAppKeyMatches(String bodyAppKey) {
        String contextAppKey = AppContext.currentAppKey();
        if (contextAppKey == null || !contextAppKey.equals(bodyAppKey)) {
            throw new BizException(ErrorCode.ACCESS_KEY_INVALID,
                    "请求体 appKey 与签名头 X-MC-Access-Key 不一致");
        }
    }

    private MessageCommand toCommand(SendMessageRequest request, HttpServletRequest httpRequest) {
        MessageCommand command = new MessageCommand();
        command.setAppKey(request.getAppKey());
        command.setSceneCode(request.getSceneCode());
        command.setBizId(request.getBizId());
        command.setTenantId(request.getTenantId());

        ReceiveType receiveType = ReceiveType.of(request.getReceiveType());
        if (receiveType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "receiveType 非法，取值 MOBILE/OPENID/EMAIL/USER_ID");
        }
        command.setReceiveType(receiveType);
        command.setReceiveValue(request.getReceiveValue());
        command.setVariables(request.getVariables());
        command.setForceSend(Boolean.TRUE.equals(request.getForceSend()));
        command.setCallbackUrl(request.getCallbackUrl());
        command.setSendMode(SendMode.of(httpRequest.getHeader(SignatureInterceptor.HEADER_SEND_MODE)));
        command.setClientIp(AppContext.current() == null ? null : AppContext.current().getClientIp());
        command.setRequestId(AppContext.current() == null ? null : AppContext.current().getRequestId());
        return command;
    }
}
