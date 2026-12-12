package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.route.SceneService;
import com.enterprise.messagecenter.domain.entity.Scene;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 环节 2：场景存在性、启用状态与接入方授权。
 * <p>越权请求不应消耗后续的黑名单查询与限流配额。
 */
@Component
@Order(20)
public class ScenePermissionHandler implements AcceptHandler {

    private final SceneService sceneService;

    public ScenePermissionHandler(SceneService sceneService) {
        this.sceneService = sceneService;
    }

    @Override
    public void handle(AcceptContext context) {
        String appKey = context.appKey();
        String sceneCode = context.sceneCode();

        Optional<Scene> sceneOpt = sceneService.getScene(sceneCode);
        if (sceneOpt.isEmpty()) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "场景不存在: " + sceneCode);
        }
        Scene scene = sceneOpt.get();
        if (!scene.isEnabled()) {
            throw new BizException(ErrorCode.SCENE_DISABLED,
                    "场景 [" + sceneCode + "] 已停用，请联系平台管理员");
        }
        if (!sceneService.isAuthorized(appKey, sceneCode)) {
            throw new BizException(ErrorCode.SCENE_NOT_AUTHORIZED,
                    "场景 [" + sceneCode + "] 未授权给接入方 [" + appKey + "]");
        }
        context.setScene(scene);
    }
}
