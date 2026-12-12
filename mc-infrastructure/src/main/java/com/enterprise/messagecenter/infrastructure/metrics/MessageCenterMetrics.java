package com.enterprise.messagecenter.infrastructure.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自定义业务指标。
 * <p>全部带 {@code mc.} 前缀，Prometheus 输出为 {@code mc_xxx}。
 * <p>三层指标缺一不可：受理层（业务方是否受影响）、发送层（是否送达）、
 * 渠道层（哪里卡住，见 ChannelHealthTracker）。
 */
@Component
public class MessageCenterMetrics {

    private static final String UNKNOWN = "unknown";

    private final MeterRegistry registry;
    private final AtomicLong lastSchedulerRun = new AtomicLong(System.currentTimeMillis());
    private final AtomicLong queueSize = new AtomicLong(0);
    private final AtomicLong activeWorkers = new AtomicLong(0);

    public MessageCenterMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("mc.scheduler.last.run.seconds", lastSchedulerRun,
                        v -> (System.currentTimeMillis() - v.get()) / 1000.0)
                .description("秒数，距上次调度执行的时间，>60s 说明调度器异常")
                .register(registry);
        Gauge.builder("mc.dispatch.queue.size", queueSize, AtomicLong::get).register(registry);
        Gauge.builder("mc.dispatch.worker.active", activeWorkers, AtomicLong::get).register(registry);
    }

    public void markSchedulerRun() {
        lastSchedulerRun.set(System.currentTimeMillis());
    }

    public void updateQueueSize(int size) {
        queueSize.set(size);
    }

    public void updateActiveWorkers(int size) {
        activeWorkers.set(size);
    }

    public void recordAccept(String appKey, String sceneCode, String result, long costMs) {
        registry.counter("mc.accept",
                        "app_key", nz(appKey), "scene_code", nz(sceneCode), "result", result)
                .increment();
        registry.timer("mc.accept.duration",
                        "app_key", nz(appKey), "scene_code", nz(sceneCode))
                .record(Duration.ofMillis(Math.max(0, costMs)));
    }

    public void recordReject(String appKey, String sceneCode, String errorCode) {
        registry.counter("mc.reject",
                        "app_key", nz(appKey), "scene_code", nz(sceneCode), "error_code", nz(errorCode))
                .increment();
    }

    public void recordSignatureFail(String appKey, String errorCode) {
        registry.counter("mc.signature.fail", "app_key", nz(appKey), "error_code", nz(errorCode)).increment();
    }

    public void recordIdempotentHit(String appKey, String sceneCode) {
        registry.counter("mc.idempotent.hit", "app_key", nz(appKey), "scene_code", nz(sceneCode)).increment();
    }

    public void recordRateLimitHit(String scope, String scopeValue) {
        registry.counter("mc.ratelimit.hit", "scope", scope, "scope_value", nz(scopeValue)).increment();
    }

    public void recordSend(String channelType, String instanceCode, String sceneCode,
                           boolean success, long costMs) {
        registry.counter("mc.send",
                        "channel_type", nz(channelType), "instance_code", nz(instanceCode),
                        "scene_code", nz(sceneCode), "result", success ? "success" : "fail")
                .increment();
        registry.timer("mc.send.duration",
                        "channel_type", nz(channelType), "instance_code", nz(instanceCode))
                .record(Duration.ofMillis(Math.max(0, costMs)));
    }

    public void recordSendError(String channelType, String errorCode) {
        registry.counter("mc.send.error", "channel_type", nz(channelType), "error_code", nz(errorCode))
                .increment();
    }

    public void recordRetry(String channelType, int attemptNo) {
        registry.counter("mc.retry", "channel_type", nz(channelType), "attempt_no", String.valueOf(attemptNo))
                .increment();
    }

    public void recordDeadLetter(String channelType, String errorCode) {
        registry.counter("mc.dead.letter", "channel_type", nz(channelType), "error_code", nz(errorCode))
                .increment();
    }

    public void recordFinal(String sceneCode, String status) {
        registry.counter("mc.message.final", "scene_code", nz(sceneCode), "status", status).increment();
    }

    public void recordCallback(boolean success) {
        registry.counter("mc.callback", "result", success ? "success" : "fail").increment();
    }

    private static String nz(String value) {
        return value == null || value.isBlank() ? UNKNOWN : value;
    }
}
