package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 黑名单（三级）。匹配优先级 SCENE > APP > GLOBAL。
 */
@Data
@TableName("t_blacklist")
public class Blacklist {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** GLOBAL/APP/SCENE */
    private String scopeType;

    /** GLOBAL 时为 *；APP 时为 appKey；SCENE 时为 sceneCode */
    private String scopeValue;

    /** RECEIVER/IP */
    private String listType;

    private String targetValue;

    private String reason;

    /** MANUAL/AUTO */
    private String source;

    /** NULL = 永久 */
    private LocalDateTime expireAt;

    private Integer status;

    private String createdBy;

    private LocalDateTime createdAt;

    public boolean isEffective() {
        if (status == null || status != 1) {
            return false;
        }
        return expireAt == null || expireAt.isAfter(LocalDateTime.now());
    }
}
