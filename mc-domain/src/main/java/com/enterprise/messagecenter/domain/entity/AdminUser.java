package com.enterprise.messagecenter.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理员账号。Phase 1 本地账号 + JWT；Phase 2 对接 SSO 后退化为权限映射。
 */
@Data
@TableName("t_admin_user")
public class AdminUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** BCrypt(cost=10) */
    private String passwordHash;

    private String displayName;

    /** ADMIN/OPERATOR/VIEWER */
    private String role;

    private Integer status;

    private LocalDateTime lastLoginAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean isEnabled() {
        return status != null && status == 1;
    }
}
