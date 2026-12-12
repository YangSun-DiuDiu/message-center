package com.enterprise.messagecenter.infrastructure.config;

import com.enterprise.messagecenter.common.SnowflakeIdGenerator;
import com.enterprise.messagecenter.infrastructure.crypto.AesGcmCipher;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MessageCenterProperties.class)
public class InfrastructureConfig {

    /**
     * 主密钥缺失时直接抛异常阻止启动，而不是用默认值降级——
     * 降级等于把加密变成了混淆，比不加密更危险。
     */
    @Bean
    public AesGcmCipher aesGcmCipher(MessageCenterProperties properties) {
        return new AesGcmCipher(properties.getMasterKey());
    }

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(MessageCenterProperties properties) {
        return new SnowflakeIdGenerator(
                properties.getSnowflake().getWorkerId(),
                properties.getSnowflake().getDatacenterId());
    }
}
