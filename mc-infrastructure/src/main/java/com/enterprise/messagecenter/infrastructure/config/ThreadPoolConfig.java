package com.enterprise.messagecenter.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 发送线程池。
 * <p>拒绝策略用 AbortPolicy：消息此时已落库为 ACCEPTED，入队失败会由定时调度补偿，
 * 不能使用 CallerRunsPolicy（会阻塞 HTTP 线程，把背压传导给调用方）。
 */
@Configuration
public class ThreadPoolConfig {

    public static final String DISPATCH_EXECUTOR = "dispatchExecutor";

    @Bean(name = DISPATCH_EXECUTOR)
    public ThreadPoolTaskExecutor dispatchExecutor(MessageCenterProperties properties) {
        MessageCenterProperties.Dispatch cfg = properties.getDispatch();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(cfg.getCoreSize());
        executor.setMaxPoolSize(cfg.getMaxSize());
        executor.setQueueCapacity(cfg.getQueueCapacity());
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("mc-dispatch-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        executor.initialize();
        return executor;
    }
}
