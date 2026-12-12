package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.template.TemplateResolver;
import com.enterprise.messagecenter.domain.entity.Template;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 环节 8：加载场景模板。
 * <p>必须先完成路由才知道用哪个渠道的模板，因此位于 {@link RouteHandler} 之后。
 */
@Component
@Order(70)
public class TemplateResolveHandler implements AcceptHandler {

    private final TemplateResolver templateResolver;

    public TemplateResolveHandler(TemplateResolver templateResolver) {
        this.templateResolver = templateResolver;
    }

    @Override
    public void handle(AcceptContext context) {
        String channelType = context.getChannelType() == null
                ? null
                : context.getChannelType().name();
        Optional<Template> templateOpt = templateResolver.resolve(context.sceneCode(), channelType);
        if (templateOpt.isEmpty()) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND,
                    "场景 [" + context.sceneCode() + "] 在渠道 [" + channelType + "] 下没有启用的模板");
        }
        context.setTemplate(templateOpt.get());
    }
}
