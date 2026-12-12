package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.template.RenderEngine;
import com.enterprise.messagecenter.domain.entity.Template;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 环节 10：渲染标题与正文。
 * <p>渲染结果会落库（敏感变量已脱敏），并作为渠道请求的 source of truth。
 */
@Component
@Order(90)
public class RenderHandler implements AcceptHandler {

    private final RenderEngine renderEngine;

    public RenderHandler(RenderEngine renderEngine) {
        this.renderEngine = renderEngine;
    }

    @Override
    public void handle(AcceptContext context) {
        Template template = context.getTemplate();
        String title = renderEngine.render(template.getTitle(), context.getConvertedVariables());
        String content = renderEngine.render(template.getContent(), context.getConvertedVariables());
        context.setRenderedTitle(title);
        context.setRenderedContent(content);
    }
}
