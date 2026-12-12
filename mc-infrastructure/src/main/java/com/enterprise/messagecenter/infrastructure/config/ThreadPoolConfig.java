package com.enterprise.messagecenter.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 发送线程池与回调线程池。
 * <p>两者拒绝策略都用 AbortPolicy：任务此时已落库（消息 ACCEPTED / 回调待发），
 * 入队失败会由定时调度补偿，不能使用 CallerRunsPolicy（会阻塞调度线程，
 * 把回调对端的超时传导成整个平台的心跳延迟）。
 */
@Configuration
public class ThreadPoolConfig {

    public static final String DISPATCH_EXECUTOR = "dispatchExecutor";

    public static final String CALLBACK_EXECUTOR = "callbackExecutor";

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

    /**
     * 回调投递专用线程池。
     *
     * <p>回调必须与调度线程解耦：一个对端挂死时 readTimeout=5s，50 条串行投递就是 250s，
     * 会把同一线程上的死信重试补偿一起拖住（历史上这就是分布式锁提前过期的原因）。
     *
     * <p>并发压到 4：回调走的是业务方接口，压太猛等于把平台的补偿风暴转嫁给对端。
     */
    @Bean(name = CALLBACK_EXECUTOR)
    public ThreadPoolTaskExecutor callbackExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("mc-callback-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
