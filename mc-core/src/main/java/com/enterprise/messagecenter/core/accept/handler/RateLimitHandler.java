package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.auth.AppContext;
import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.guard.RateLimitGuard;
import com.enterprise.messagecenter.core.model.AcceptContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 5：接入方级 + 场景级限流。
 * <p>渠道级限流需要先知道路由结果，因此拆到 {@link ChannelRateLimitHandler}。
 */
@Component
@Order(50)
public class RateLimitHandler implements AcceptHandler {

    private final RateLimitGuard rateLimitGuard;

    public RateLimitHandler(RateLimitGuard rateLimitGuard) {
        this.rateLimitGuard = rateLimitGuard;
    }

    @Override
    public void handle(AcceptContext context) {
        AppContext appContext = AppContext.current();
        int defaultQps = appContext == null ? 0 : appContext.getQpsLimit();
        rateLimitGuard.checkApp(context.appKey(), defaultQps);
        rateLimitGuard.checkScene(context.sceneCode());
    }
}
