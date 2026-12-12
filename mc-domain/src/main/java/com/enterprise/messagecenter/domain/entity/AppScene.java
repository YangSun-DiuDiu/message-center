package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 接入方-场景授权。这是平台唯一的权限边界。
 */
@Data
@TableName("t_app_scene")
public class AppScene {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String appKey;

    private String sceneCode;

    /** 0 撤销 1 授权 */
    private Integer status;

    private String remark;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
