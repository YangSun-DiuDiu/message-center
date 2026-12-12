package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模板变更快照。存全量快照而非 diff，因为回滚需要完整旧内容。
 */
@Data
@TableName("t_template_history")
public class TemplateHistory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long templateId;

    private String sceneCode;

    private String channelType;

    private Integer version;

    /** CREATE/UPDATE/PUBLISH/GRAY/OFFLINE/ROLLBACK */
    private String action;

    private String snapshotJson;

    private String changeSummary;

    private String operator;

    private String operatorIp;

    private LocalDateTime createdAt;
}
