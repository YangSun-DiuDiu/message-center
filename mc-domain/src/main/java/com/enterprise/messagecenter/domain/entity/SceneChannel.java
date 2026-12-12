package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 场景-渠道绑定。
 * <p>primary_flag 是数据库生成列，配合 uk_scene_primary 在库层保证"单场景单主渠道"。
 * 该字段只读，不参与写入。
 */
@Data
@TableName("t_scene_channel")
public class SceneChannel {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sceneCode;

    private String channelInstanceCode;

    /** 1 = 主渠道（唯一），2+ = 备用渠道 */
    private Integer priority;

    private Integer fallbackEnabled;

    private Integer status;

    private String remark;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean isPrimary() {
        return priority != null && priority == 1;
    }

    public boolean isEnabled() {
        return status != null && status == 1;
    }
}
