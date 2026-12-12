package com.enterprise.messagecenter.admin.config;

import com.enterprise.messagecenter.admin.security.AdminAuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 管理端 Web 配置：/admin/** 全部走 JWT 鉴权拦截器。
 *
 * <p>不做路径白名单式的"放行清单"，而是让拦截器内部只跳过登录接口——
 * 少一个放行分支就少一个可能被遗忘的越权入口。
 */
@Configuration
public class AdminWebConfig implements WebMvcConfigurer {

    private final AdminAuthInterceptor adminAuthInterceptor;

    public AdminWebConfig(AdminAuthInterceptor adminAuthInterceptor) {
        this.adminAuthInterceptor = adminAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminAuthInterceptor)
                .addPathPatterns("/admin/**")
                .order(10);
    }
}
