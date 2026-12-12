package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 发送尝试明细。每次调用渠道一条，支持按错误码聚合出渠道故障分布。
 */
@Data
@TableName("t_message_attempt")
public class MessageAttempt {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String messageId;

    private Integer attemptNo;

    private String channelType;

    private String channelInstanceCode;

    /** 渠道请求报文（脱敏后） */
    private String requestPayload;

    /** 渠道响应报文（脱敏后） */
    private String responsePayload;

    private String thirdPartyMsgId;

    private Integer success;

    private Integer retryable;

    private String errorCode;

    private String errorMsg;

    private Integer costMs;

    private Integer mock;

    private LocalDateTime createdAt;
}
