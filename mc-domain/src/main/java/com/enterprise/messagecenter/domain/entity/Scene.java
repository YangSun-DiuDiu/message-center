package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 场景。sceneCode 是全局唯一路由主键，创建后不可修改。
 */
@Data
@TableName("t_scene")
public class Scene {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sceneCode;

    private String sceneName;

    /** OPS/TICKET/ALERT/APPROVAL/AUTH */
    private String bizDomain;

    /** 扩展位：场景分组（租户差异化文案），Phase 1 为 NULL */
    private String sceneGroupCode;

    /** 扩展位：渠道池（独立账号/签名），Phase 1 为 NULL */
    private String channelPoolCode;

    /** 是否允许主渠道失败后切备用渠道 */
    private Integer allowFallback;

    private Integer fallbackDelayMs;

    /** 仅影响 Redis 前置缓存 TTL，不影响 DB 唯一约束 */
    private Integer dedupWindowSeconds;

    /** 覆盖全局重试阶梯，如 [60,300,900] */
    private String retryPolicyJson;

    private Integer maxRetry;

    private String defaultReceiveType;

    private Integer mockEnabled;

    /** 0 停用 1 启用 */
    private Integer status;

    private String description;

    private String createdBy;

    private LocalDateTime createdAt;

    private String updatedBy;

    private LocalDateTime updatedAt;

    public boolean isEnabled() {
        return status != null && status == 1;
    }

    public boolean isFallbackAllowed() {
        return allowFallback != null && allowFallback == 1;
    }

    public boolean isMockEnabled() {
        return mockEnabled != null && mockEnabled == 1;
    }
}
