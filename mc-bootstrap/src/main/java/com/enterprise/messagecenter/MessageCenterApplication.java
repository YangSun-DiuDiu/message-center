package com.enterprise.messagecenter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 消息中心启动类。
 *
 * <p>模块装配关系：mc-bootstrap 只做装配，全部业务能力由各模块提供。
 * 一个进程内同时暴露业务 API（/api/**）与管理 API（/admin/**），
 * 上线时也建议同机部署——它们共享同一份缓存与限流状态，拆开反而增加一致性成本。
 */
@SpringBootApplication(scanBasePackages = "com.enterprise.messagecenter")
@EnableScheduling
public class MessageCenterApplication {

    public static void main(String[] args) {
        SpringApplication.run(MessageCenterApplication.class, args);
    }
}
