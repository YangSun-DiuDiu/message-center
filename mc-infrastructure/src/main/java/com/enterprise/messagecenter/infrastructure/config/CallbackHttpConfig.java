package com.enterprise.messagecenter.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.HttpURLConnection;

/**
 * 回执回调用的 HTTP 客户端。
 * <p><b>必须关闭重定向跟随</b>：否则攻击者可让平台先请求一个公网地址，
 * 再被 302 到内网管理接口，绕过 SSRF 的 IP 段校验。
 */
@Configuration
public class CallbackHttpConfig {

    public static final String CALLBACK_REST_TEMPLATE = "callbackRestTemplate";

    @Bean(name = CALLBACK_REST_TEMPLATE)
    public RestTemplate callbackRestTemplate(MessageCenterProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod)
                    throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(properties.getCallback().getConnectTimeoutMs());
        factory.setReadTimeout(properties.getCallback().getReadTimeoutMs());
        return new RestTemplate(factory);
    }
}
