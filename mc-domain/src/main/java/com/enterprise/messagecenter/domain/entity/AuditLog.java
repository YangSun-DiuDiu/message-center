package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理操作审计。该表只允许 INSERT，应用账号不授予 UPDATE/DELETE。
 */
@Data
@TableName("t_audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** APP/SCENE/TEMPLATE/CHANNEL/BLACKLIST/RATE_LIMIT/CONFIG */
    private String module;

    /** CREATE/UPDATE/DELETE/PUBLISH/ROLLBACK/ENABLE/DISABLE */
    private String action;

    private String targetId;

    private String detailJson;

    private String operator;

    private String operatorIp;

    private Integer success;

    private String errorMsg;

    private LocalDateTime createdAt;
}
