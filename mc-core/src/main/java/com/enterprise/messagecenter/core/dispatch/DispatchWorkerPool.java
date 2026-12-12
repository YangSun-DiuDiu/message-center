package com.enterprise.messagecenter.core.dispatch;

import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.infrastructure.config.ThreadPoolConfig;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.concurrent.RejectedExecutionException;

/**
 * 本地发送线程池。
 *
 * <p>只做「异步提速」不做「可靠投递」：入队失败不丢消息——消息已落库为 ACCEPTED，
 * 由 {@link RetryScheduler} 的补偿扫描兜底。因此拒绝策略用 AbortPolicy 即可，
 * 不能用 CallerRunsPolicy 把背压传导给 HTTP 线程。
 */
@Component
public class DispatchWorkerPool {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorkerPool.class);

    private final ThreadPoolTaskExecutor executor;
    private final DispatchService dispatchService;
    private final MessageMapper messageMapper;
    private final MessageCenterMetrics metrics;

    public DispatchWorkerPool(@Qualifier(ThreadPoolConfig.DISPATCH_EXECUTOR) ThreadPoolTaskExecutor executor,
                              DispatchService dispatchService,
                              MessageMapper messageMapper,
                              MessageCenterMetrics metrics) {
        this.executor = executor;
        this.dispatchService = dispatchService;
        this.messageMapper = messageMapper;
        this.metrics = metrics;
    }

    public void submit(Long messageId) {
        try {
            executor.execute(() -> run(messageId));
        } catch (RejectedExecutionException e) {
            log.warn("dispatch queue is full, message {} left for scheduler compensation", messageId);
        }
        metrics.updateQueueSize(executor.getThreadPoolExecutor().getQueue().size());
    }

    private void run(Long messageId) {
        try {
            Message message = messageMapper.selectById(messageId);
            if (message == null) {
                return;
            }
            metrics.updateActiveWorkers(executor.getActiveCount());
            dispatchService.dispatch(message);
        } catch (Exception e) {
            // 单条消息失败不能影响线程池，状态由调度器的卡死补偿机制兜底
            log.error("async dispatch failed, messageId={}", messageId, e);
        } finally {
            metrics.updateActiveWorkers(executor.getActiveCount());
            metrics.updateQueueSize(executor.getThreadPoolExecutor().getQueue().size());
        }
    }
}
