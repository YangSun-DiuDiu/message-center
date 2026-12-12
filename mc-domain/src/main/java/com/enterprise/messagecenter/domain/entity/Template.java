package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模板。按 (sceneCode, channelType) 分组做版本序列。
 * <p>内容与第三方物理模板号分离存储：content 供渲染与审核，thirdPartyTemplateId 供调渠道。
 */
@Data
@TableName("t_template")
public class Template {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sceneCode;

    private String sceneGroupCode;

    private String channelType;

    private Integer version;

    /** DRAFT/GRAY/ACTIVE/OFFLINE */
    private String status;

    private String title;

    private String content;

    private String thirdPartyTemplateId;

    private String signName;

    /** 变量契约 JSON 数组 */
    private String variablesJson;

    /** 1 = 出现未定义变量即拒绝；0 = 忽略并告警 */
    private Integer strictVariables;

    private String extJson;

    private String grayRuleJson;

    private String changeSummary;

    private LocalDateTime effectiveAt;

    private String createdBy;

    private LocalDateTime createdAt;

    private String updatedBy;

    private LocalDateTime updatedAt;

    public boolean isActive() {
        return "ACTIVE".equalsIgnoreCase(status);
    }

    public boolean isStrict() {
        return strictVariables != null && strictVariables == 1;
    }
}
