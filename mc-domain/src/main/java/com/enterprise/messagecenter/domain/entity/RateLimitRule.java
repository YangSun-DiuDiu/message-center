package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 限流规则（三级）。
 */
@Data
@TableName("t_rate_limit_rule")
public class RateLimitRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** APP/SCENE/CHANNEL */
    private String scopeType;

    private String scopeValue;

    /** QPS/QPM/QPD */
    private String limitType;

    private Integer threshold;

    /** 令牌桶容量，0 表示等于 threshold */
    private Integer burst;

    private Integer status;

    private String remark;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean isEnabled() {
        return status != null && status == 1;
    }

    public int effectiveBurst() {
        if (burst == null || burst <= 0) {
            return threshold == null ? 0 : threshold;
        }
        return burst;
    }
}
