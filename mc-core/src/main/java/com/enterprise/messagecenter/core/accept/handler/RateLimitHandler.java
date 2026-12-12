package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.guard.RateLimitGuard;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 5：全局 + 场景级限流。
 *
 * <p>已移除接入方鉴权，原来的「接入方级 QPS」改为「全局 QPS」：阈值取
 * {@code mc.security.qps-limit}，Redis key 与 {@code t_rate_limit_rule} 的 APP 维度
 * 统一使用 {@code mc.security.tenant-name}。渠道级限流需要先知道路由结果，
 * 因此拆到 {@link ChannelRateLimitHandler}。
 */
@Component
@Order(50)
public class RateLimitHandler implements AcceptHandler {

    private final RateLimitGuard rateLimitGuard;
    private final MessageCenterProperties properties;

    public RateLimitHandler(RateLimitGuard rateLimitGuard, MessageCenterProperties properties) {
        this.rateLimitGuard = rateLimitGuard;
        this.properties = properties;
    }

    @Override
    public void handle(AcceptContext context) {
        rateLimitGuard.checkApp(properties.getSecurity().getTenantName(),
                properties.getSecurity().getQpsLimit());
        rateLimitGuard.checkScene(context.sceneCode());
    }
}
