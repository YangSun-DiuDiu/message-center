package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 系统配置。mock.global.enabled 为最高危开关。
 */
@Data
@TableName("t_sys_config")
public class SysConfig {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String configKey;

    private String configValue;

    /** STRING/INT/BOOL/JSON */
    private String valueType;

    private String description;

    /** 0 = 只读（代码级开关） */
    private Integer editable;

    private String updatedBy;

    private LocalDateTime updatedAt;
}
