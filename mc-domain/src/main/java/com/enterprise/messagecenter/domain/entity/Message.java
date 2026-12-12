package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消息主表。一条受理记录 = 一条消息，重试不新增记录（明细在 t_message_attempt）。
 */
@Data
@TableName("t_message")
public class Message {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 对外消息 ID */
    private String messageId;

    private String appKey;

    private String sceneCode;

    /** 仅溯源，不参与路由 */
    private String tenantId;

    private String bizId;

    /** sha256(scene|tenant|biz)，全局唯一 */
    private String dedupKey;

    private String receiveType;

    private String receiveValue;

    private String receiveMasked;

    private String sendMode;

    private String channelType;

    private String channelInstanceCode;

    private Long templateId;

    private Integer templateVersion;

    /** 入参变量快照（敏感项已脱敏） */
    private String variablesJson;

    private String renderedTitle;

    private String renderedContent;

    private String status;

    private Integer retryCount;

    private Integer maxRetry;

    private LocalDateTime nextRetryAt;

    private String errorCode;

    private String errorMsg;

    private Integer costMs;

    private String callbackUrl;

    /** 0 无需 1 待发 2 成功 3 放弃 */
    private Integer callbackStatus;

    private Integer forceSend;

    /** 是否 MOCK 发送，1 表示未真实投递 */
    private Integer mock;

    private String clientIp;

    private String requestId;

    /** 处理实例标识，用于卡死排查 */
    private String workerId;

    /** 抢占时间，用于 SENDING 卡死检测 */
    private LocalDateTime dispatchAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private LocalDateTime finishedAt;

    public boolean hasCallback() {
        return callbackUrl != null && !callbackUrl.isBlank();
    }
}
