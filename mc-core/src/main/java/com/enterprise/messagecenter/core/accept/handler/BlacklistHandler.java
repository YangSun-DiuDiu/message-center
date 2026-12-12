package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.guard.BlacklistGuard;
import com.enterprise.messagecenter.core.model.AcceptContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 3：黑名单。
 * <p>放在幂等之前：被拉黑的接收人不应占用幂等键，否则后续解禁后同一 bizId 无法重发。
 * <p>forceSend 可跳过（仅运维应急，且已按接入方授权）。
 */
@Component
@Order(30)
public class BlacklistHandler implements AcceptHandler {

    private final BlacklistGuard blacklistGuard;

    public BlacklistHandler(BlacklistGuard blacklistGuard) {
        this.blacklistGuard = blacklistGuard;
    }

    @Override
    public void handle(AcceptContext context) {
        if (context.isForced()) {
            return;
        }
        String hit = blacklistGuard.check(
                context.appKey(),
                context.sceneCode(),
                context.receiveValue(),
                context.getCommand().getClientIp());
        if (hit != null) {
            throw new BizException(ErrorCode.BLACKLIST_HIT, hit);
        }
    }
}
