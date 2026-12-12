package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消息人工操作日志（重投、取消、标记成功）。
 */
@Data
@TableName("t_message_op_log")
public class MessageOpLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String messageId;

    /** REDELIVER/CANCEL/MARK_SUCCESS/CHANGE_RECEIVER */
    private String opType;

    private String beforeStatus;

    private String afterStatus;

    private String operator;

    private String operatorIp;

    private String remark;

    private String detailJson;

    private LocalDateTime createdAt;
}
