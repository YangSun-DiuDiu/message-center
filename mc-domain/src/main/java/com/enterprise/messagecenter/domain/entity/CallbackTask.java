package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 回执回调任务。一条消息只有一条任务，重试是状态变化而非新记录。
 */
@Data
@TableName("t_callback_task")
public class CallbackTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String messageId;

    private String appKey;

    private String callbackUrl;

    private String payloadJson;

    /** 0 待发 1 成功 2 失败待重试 3 放弃 */
    private Integer status;

    private Integer retryCount;

    private LocalDateTime nextRetryAt;

    private Integer httpStatus;

    private String lastError;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
