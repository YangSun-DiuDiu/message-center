package com.enterprise.messagecenter.core.accept;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.core.model.MessageCommand;
import com.enterprise.messagecenter.core.model.PreviewResult;
import com.enterprise.messagecenter.core.route.ChannelBinding;
import com.enterprise.messagecenter.core.route.SceneRouter;
import com.enterprise.messagecenter.core.route.SceneService;
import com.enterprise.messagecenter.core.template.RenderEngine;
import com.enterprise.messagecenter.core.template.TemplateResolver;
import com.enterprise.messagecenter.core.template.VariableSpec;
import com.enterprise.messagecenter.core.template.VariableSpecParser;
import com.enterprise.messagecenter.core.template.VariableValidator;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.entity.Template;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模板渲染预览。
 *
 * <p>这是降低接入方对接成本最有效的手段：让业务方在上线前就能看到"我的变量填对了吗、
 * 渲染出来是什么、短信会不会超长计费"，而不是等到线上发送失败才发现。
 */
@Service
public class PreviewService {

    private final SceneService sceneService;
    private final SceneRouter sceneRouter;
    private final TemplateResolver templateResolver;
    private final RenderEngine renderEngine;
    private final VariableValidator validator = new VariableValidator();

    public PreviewService(SceneService sceneService, SceneRouter sceneRouter,
                          TemplateResolver templateResolver, RenderEngine renderEngine) {
        this.sceneService = sceneService;
        this.sceneRouter = sceneRouter;
        this.templateResolver = templateResolver;
        this.renderEngine = renderEngine;
    }

    public PreviewResult preview(MessageCommand command) {
        Scene scene = sceneService.getScene(command.getSceneCode())
                .orElseThrow(() -> new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                        "场景不存在: " + command.getSceneCode()));

        if (!sceneService.isAuthorized(command.getAppKey(), command.getSceneCode())) {
            throw new BizException(ErrorCode.SCENE_NOT_AUTHORIZED,
                    "场景 [" + command.getSceneCode() + "] 未授权给接入方 [" + command.getAppKey() + "]");
        }

        ChannelBinding binding = sceneRouter.resolvePrimary(
                command.getSceneCode(), command.getReceiveType());
        String channelType = binding.getChannelType().name();

        Template template = templateResolver.resolveFresh(command.getSceneCode(), channelType)
                .orElseThrow(() -> new BizException(ErrorCode.TEMPLATE_NOT_FOUND,
                        "场景 [" + command.getSceneCode() + "] 在渠道 [" + channelType + "] 下没有启用的模板"));

        List<VariableSpec> specs = VariableSpecParser.parse(template.getVariablesJson());
        Map<String, Object> input = command.getVariables() == null
                ? new LinkedHashMap<>() : command.getVariables();

        PreviewResult result = new PreviewResult();
        result.setSceneCode(command.getSceneCode());
        result.setChannelType(channelType);
        result.setChannelInstanceCode(binding.getInstance().getInstanceCode());
        result.setTemplateVersion(template.getVersion());

        List<String> missing = new ArrayList<>();
        for (VariableSpec spec : specs) {
            Object value = input.get(spec.getName());
            if (spec.isRequired() && (value == null || "".equals(value))) {
                missing.add(spec.getName());
            }
        }
        result.setMissingVariables(missing);
        result.setExtraVariables(extraVariables(specs, input));

        List<String> warnings = new ArrayList<>();
        if (!missing.isEmpty()) {
            warnings.add("存在缺失的必填变量，预览使用空值渲染；实际发送会被拒绝");
        }
        if (!result.getExtraVariables().isEmpty()) {
            warnings.add("存在未定义的变量，将被忽略: " + String.join(", ", result.getExtraVariables()));
        }

        // 预览采用宽松模式：缺失变量用空串占位，让接入方看到"结构对不对"而不是直接报错
        Map<String, Object> forRender = new LinkedHashMap<>(input);
        for (VariableSpec spec : specs) {
            if (spec.isRequired() && (forRender.get(spec.getName()) == null
                    || "".equals(forRender.get(spec.getName())))) {
                forRender.put(spec.getName(), "");
            }
        }

        String content = renderEngine.render(template.getContent(), forRender);
        result.setRenderedTitle(renderEngine.render(template.getTitle(), forRender));
        result.setRenderedContent(content);
        result.setCharCount(content == null ? 0 : content.length());
        result.setSmsSegments(estimateSmsSegments(content));

        if ("ALIYUN_SMS".equals(channelType) && result.getCharCount() > 70) {
            warnings.add("短信内容超过 70 字，将按 " + result.getSmsSegments() + " 条计费");
        }
        if (template.getThirdPartyTemplateId() == null || template.getThirdPartyTemplateId().isBlank()) {
            warnings.add("模板未配置第三方模板号，真实发送会失败（MOCK 模式不受影响）");
        }
        result.setWarnings(warnings);
        return result;
    }

    /** 短信按 70 字/条估算，实际以渠道计费为准 */
    private int estimateSmsSegments(String content) {
        if (content == null || content.isEmpty()) {
            return 0;
        }
        return (int) Math.ceil(content.length() / 70.0);
    }

    private List<String> extraVariables(List<VariableSpec> specs, Map<String, Object> input) {
        Set<String> defined = new java.util.HashSet<>();
        specs.forEach(spec -> defined.add(spec.getName()));
        return input.keySet().stream().filter(k -> !defined.contains(k)).toList();
    }
}
