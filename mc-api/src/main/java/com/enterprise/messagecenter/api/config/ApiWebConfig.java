package com.enterprise.messagecenter.api.config;

import com.enterprise.messagecenter.auth.web.AccessGuardInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 对外 API 的拦截器注册。
 *
 * <p>只拦截 /api/**。已移除签名鉴权，拦截器只负责 requestId、全局 IP 白名单与上下文填充；
 * 管理端 /admin/** 使用独立的 JWT 拦截器，不受影响。
 */
@Configuration
public class ApiWebConfig implements WebMvcConfigurer {

    private final AccessGuardInterceptor accessGuardInterceptor;

    public ApiWebConfig(AccessGuardInterceptor accessGuardInterceptor) {
        this.accessGuardInterceptor = accessGuardInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(accessGuardInterceptor)
                .addPathPatterns("/api/**");
    }
}
