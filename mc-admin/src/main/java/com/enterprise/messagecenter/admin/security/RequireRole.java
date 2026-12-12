package com.enterprise.messagecenter.admin.security;

import com.enterprise.messagecenter.domain.enums.AdminRole;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明接口所需的最低角色。由 {@link AdminAuthInterceptor} 校验。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireRole {

    AdminRole value() default AdminRole.VIEWER;
}
