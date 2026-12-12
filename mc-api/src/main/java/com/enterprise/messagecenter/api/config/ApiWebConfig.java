package com.enterprise.messagecenter.api.config;

import com.enterprise.messagecenter.auth.web.SignatureInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 对外 API 的拦截器注册。
 * <p>只拦截 /api/**，管理端 /admin/** 使用独立的 JWT 拦截器。
 */
@Configuration
public class ApiWebConfig implements WebMvcConfigurer {

    private final SignatureInterceptor signatureInterceptor;

    public ApiWebConfig(SignatureInterceptor signatureInterceptor) {
        this.signatureInterceptor = signatureInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(signatureInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/v1/debug/**");
    }
}
