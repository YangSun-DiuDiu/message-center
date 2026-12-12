package com.enterprise.messagecenter.channel.impl.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 渠道 HTTP 客户端。微信等渠道直接走 HTTP API，不引入额外 SDK，便于控制超时与错误处理。
 */
@Configuration
public class ChannelHttpClientConfig {

    public static final String WECHAT_REST_TEMPLATE = "wechatRestTemplate";

    @Bean(name = WECHAT_REST_TEMPLATE)
    public RestTemplate wechatRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(6000);
        return new RestTemplate(factory);
    }
}
