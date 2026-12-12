package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 渠道实例（全局）。凭证以 ENC(...) 密文存于 configJson。
 */
@Data
@TableName("t_channel_instance")
public class ChannelInstance {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String instanceCode;

    /** ALIYUN_SMS/WECHAT_MP/WECOM_APP/EMAIL/PUSHPLUS/SITE_INBOX/MQTT/WEBSOCKET */
    private String channelType;

    private String instanceName;

    /** 渠道配置 JSON，敏感值以 ENC(v2:aesgcm:...) 包裹 */
    private String configJson;

    /** RELIABLE / BEST_EFFORT */
    private String reliability;

    private Integer mockEnabled;

    private Integer qpsLimit;

    private Integer weight;

    private Integer timeoutMs;

    private Integer status;

    private String remark;

    private String createdBy;

    private LocalDateTime createdAt;

    private String updatedBy;

    private LocalDateTime updatedAt;

    public boolean isEnabled() {
        return status != null && status == 1;
    }

    public boolean isMockEnabled() {
        return mockEnabled != null && mockEnabled == 1;
    }

    public boolean isBestEffort() {
        return "BEST_EFFORT".equalsIgnoreCase(reliability);
    }
}
