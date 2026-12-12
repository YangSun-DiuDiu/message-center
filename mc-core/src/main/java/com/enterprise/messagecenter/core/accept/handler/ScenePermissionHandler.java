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
 * 环节 2：场景存在性与启用状态。
 *
 * <p>平台已改为单租户并移除接入方鉴权，「接入方 → 场景」授权校验（原
 * {@code sceneService.isAuthorized}）随之删除，只保留场景本身的存在与启停判断。
 * <p>越权/停用的请求仍应在消耗黑名单查询与限流配额之前被拒。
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
        context.setScene(scene);
    }
}
