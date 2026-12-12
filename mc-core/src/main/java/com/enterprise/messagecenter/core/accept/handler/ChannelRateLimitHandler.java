package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.guard.RateLimitGuard;
import com.enterprise.messagecenter.core.model.AcceptContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 7：渠道实例级限流。
 * <p>保护第三方配额——阿里云短信有日限额，微信有调用频次限制。被渠道限流时不允许
 * 把压力透传到第三方，否则会触发账号级封禁。
 */
@Component
@Order(65)
public class ChannelRateLimitHandler implements AcceptHandler {

    private final RateLimitGuard rateLimitGuard;

    public ChannelRateLimitHandler(RateLimitGuard rateLimitGuard) {
        this.rateLimitGuard = rateLimitGuard;
    }

    @Override
    public void handle(AcceptContext context) {
        if (context.getChannelInstance() == null) {
            return;
        }
        rateLimitGuard.checkChannel(context.getChannelInstance().getInstanceCode());
    }
}
