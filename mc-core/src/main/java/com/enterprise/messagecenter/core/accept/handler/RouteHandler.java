package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.route.ChannelBinding;
import com.enterprise.messagecenter.core.route.SceneRouter;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 6：sceneCode 路由到渠道实例。
 * <p>路由只依赖 sceneCode 与接收人类型，不依赖变量，因此可以放在变量校验之前。
 */
@Component
@Order(60)
public class RouteHandler implements AcceptHandler {

    private final SceneRouter sceneRouter;

    public RouteHandler(SceneRouter sceneRouter) {
        this.sceneRouter = sceneRouter;
    }

    @Override
    public void handle(AcceptContext context) {
        ChannelBinding binding = sceneRouter.resolvePrimary(
                context.sceneCode(), context.receiveType());
        context.setChannelInstance(binding.getInstance());
        context.setChannelType(binding.getChannelType());
    }
}
