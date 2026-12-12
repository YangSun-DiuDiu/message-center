package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 接入方。appKey 是外部契约的一部分，删除后不复用。
 */
@Data
@TableName("t_app")
public class App {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String appKey;

    /** AES-256-GCM 密文，验签时解密到内存 */
    private String appSecretCipher;

    /** 轮换过渡期的上一代密钥密文 */
    private String appSecretPrevCipher;

    private LocalDateTime secretRotateAt;

    private String appName;

    /** 0 禁用 1 启用 */
    private Integer status;

    /** 逗号分隔，支持 CIDR；NULL 表示不限 */
    private String ipWhitelist;

    /** 是否记录被拒绝的请求 */
    private Integer recordRejectLog;

    /** 是否允许使用 forceSend */
    private Integer forceSendEnabled;

    /** 接入方级 MOCK */
    private Integer mockEnabled;

    private Integer qpsLimit;

    private String contact;

    private String remark;

    private String createdBy;

    private LocalDateTime createdAt;

    private String updatedBy;

    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    public boolean isEnabled() {
        return status != null && status == 1;
    }

    public boolean isMockEnabled() {
        return mockEnabled != null && mockEnabled == 1;
    }

    public boolean canForceSend() {
        return forceSendEnabled != null && forceSendEnabled == 1;
    }
}
