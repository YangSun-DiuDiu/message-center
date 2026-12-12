package com.enterprise.messagecenter.core.dispatch;

import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.config.SysConfigService;
import com.enterprise.messagecenter.infrastructure.metrics.MessageCenterMetrics;
import com.enterprise.messagecenter.infrastructure.redis.RedisDistributedLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 重试与补偿调度。
 *
 * <p>承担三件事，都是 DB 队列必须自己补的能力（这也是不用 MQ 的代价）：
 * <ol>
 *   <li><b>重试</b>：捞取到达 next_retry_at 的 FAILED_RETRYABLE 消息</li>
 *   <li><b>补偿</b>：捞取长时间停在 ACCEPTED 的消息（进程重启、队列满）</li>
 *   <li><b>卡死恢复</b>：捞取 SENDING 超时的消息（发送中进程被 kill）</li>
 * </ol>
 *
 * <p><b>锁的范围</b>：只有前两件事（一次 DB 查询 + 提交线程池，毫秒级）在锁内，
 * 保证多实例只有一个在扫描；回调投递是慢操作（单条 readTimeout 5s，批量 50 条
 * 最坏 250s），必须放在锁外——放进 30s TTL 的锁里，锁必然提前过期，
 * 第二个实例就会开始重复投递。回调的多实例互斥由 {@code callback_task.status}
 * 的任务级抢占保证，不依赖这把锁。
 */
@Component
public class RetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RetryScheduler.class);
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);

    private final MessageMapper messageMapper;
    private final DispatchWorkerPool workerPool;
    private final CallbackService callbackService;
    private final RedisDistributedLock lock;
    private final MessageCenterProperties properties;
    private final SysConfigService sysConfigService;
    private final MessageCenterMetrics metrics;

    public RetryScheduler(MessageMapper messageMapper,
                          DispatchWorkerPool workerPool,
                          CallbackService callbackService,
                          RedisDistributedLock lock,
                          MessageCenterProperties properties,
                          SysConfigService sysConfigService,
                          MessageCenterMetrics metrics) {
        this.messageMapper = messageMapper;
        this.workerPool = workerPool;
        this.callbackService = callbackService;
        this.lock = lock;
        this.properties = properties;
        this.sysConfigService = sysConfigService;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${mc.dispatch.scan-interval-ms:10000}", initialDelay = 15000)
    public void scan() {
        metrics.markSchedulerRun();
        dispatchDueMessagesUnderLock();
        // 锁外：带任务级抢占，多实例安全
        processCallbacks();
    }

    private void dispatchDueMessagesUnderLock() {
        String token = lock.tryLock("retry-scheduler", LOCK_TTL);
        if (token == null) {
            return;
        }
        try {
            dispatchDueMessages();
        } catch (Exception e) {
            log.error("retry scheduler scan failed", e);
        } finally {
            lock.unlock("retry-scheduler", token);
        }
    }

    private void dispatchDueMessages() {
        int batch = sysConfigService.getInt(SysConfigService.DISPATCH_SCAN_BATCH,
                properties.getDispatch().getScanBatch());
        int acceptedDelay = properties.getDispatch().getAcceptedDelaySec();
        int stuckSec = sysConfigService.getInt(SysConfigService.DISPATCH_STUCK_TIMEOUT_SEC,
                properties.getDispatch().getStuckTimeoutSec());

        List<Message> messages = messageMapper.selectDispatchable(acceptedDelay, stuckSec, batch);
        if (messages.isEmpty()) {
            return;
        }
        log.info("scheduler picked {} message(s) to dispatch", messages.size());
        for (Message message : messages) {
            workerPool.submit(message.getId());
        }
    }

    private void processCallbacks() {
        try {
            callbackService.processPending();
        } catch (Exception e) {
            log.error("callback scan failed", e);
        }
    }
}
