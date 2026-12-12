package com.enterprise.messagecenter.admin.service;

import com.enterprise.messagecenter.core.template.RenderEngine;
import com.enterprise.messagecenter.core.template.VariableSpec;
import com.enterprise.messagecenter.core.template.VariableSpecParser;
import com.enterprise.messagecenter.domain.entity.Template;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模板静态校验。
 *
 * <p>模板是"配置即代码"的典型：一个占位符写错、一个 order 排乱，线上就是整批短信发错内容。
 * 因此保存与发布前必须做一次完整的一致性检查，把错误挡在配置阶段而不是发送阶段。
 *
 * <p>检查项（对应接口文档 §4.2 /templates/{id}/validate）：
 * <ol>
 *   <li>占位符合法性：content 中出现的 {@code ${x}} 必须都在 variablesJson 中定义</li>
 *   <li>必填项成对：required=true 的变量必须真的出现在 content 中（定义了却没用 = 白让业务方传）</li>
 *   <li>格式函数白名单：{@code ${x:fmt}} 的 fmt 必须是引擎支持的有限集合</li>
 *   <li>位置参数顺序：content 中占位符出现顺序必须与 order 升序一致（短信按位置传参，错位即发错）</li>
 *   <li>契约自洽：order 连续唯一、必填项无默认值、ENUM 有可选值（由 VariableSpecParser 负责）</li>
 *   <li>渠道约束：短信/微信必须有第三方模板号；短信正文长度上限</li>
 * </ol>
 */
@Component
public class TemplateValidator {

    /** 阿里云短信单条上限 500 字（按 67 字/条计费，超出需拆分） */
    private static final int SMS_MAX_CHARS = 500;

    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?::([a-zA-Z]+))?}");

    private final RenderEngine renderEngine;

    public TemplateValidator(RenderEngine renderEngine) {
        this.renderEngine = renderEngine;
    }

    /**
     * 校验结果。errors 非空即不可发布；warnings 只提示不阻断。
     */
    public record Outcome(List<String> errors, List<String> warnings) {

        public boolean passed() {
            return errors.isEmpty();
        }
    }

    public Outcome validate(Template template) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (template.getChannelType() == null || template.getChannelType().isBlank()) {
            errors.add("channelType 不能为空");
            return new Outcome(errors, warnings);
        }
        if (template.getContent() == null || template.getContent().isBlank()) {
            errors.add("模板内容不能为空");
            return new Outcome(errors, warnings);
        }

        // 1. 变量契约自洽性
        List<VariableSpec> specs = VariableSpecParser.parse(template.getVariablesJson());
        errors.addAll(VariableSpecParser.validateSpecs(specs));

        Set<String> defined = new LinkedHashSet<>();
        specs.forEach(spec -> defined.add(spec.getName()));

        // 2. 占位符与定义的一致性
        List<String> orderedPlaceholders = new ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(template.getContent());
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!orderedPlaceholders.contains(name)) {
                orderedPlaceholders.add(name);
            }
        }

        for (String name : orderedPlaceholders) {
            if (!defined.contains(name)) {
                String msg = "模板内容使用了未定义的变量 ${" + name + "}";
                if (template.isStrict()) {
                    errors.add(msg + "（strictVariables=1，发送时会被拒绝，必须修正）");
                } else {
                    warnings.add(msg + "（strictVariables=0 时将被渲染为空串，建议补定义）");
                }
            }
        }

        // 3. 必填项必须真的被用到
        for (VariableSpec spec : specs) {
            if (spec.isRequired() && !orderedPlaceholders.contains(spec.getName())) {
                errors.add("变量 [" + spec.getName() + "] 标记为必填，但模板内容中未引用——"
                        + "这会让业务方必须传一个用不上的值，请二选一修改");
            }
        }

        // 4. 格式函数白名单
        for (String format : renderEngine.extractFormats(template.getContent())) {
            if (!renderEngine.isFormatAllowed(format)) {
                errors.add("不支持的格式化函数 :" + format + "，可用：" + String.join("/",
                        "date", "datetime", "number", "percent", "mask", "upper", "lower"));
            }
        }

        // 5. 位置参数顺序：content 出现顺序须与 order 升序一致
        List<VariableSpec> ordered = specs.stream()
                .filter(s -> s.getOrder() != null && orderedPlaceholders.contains(s.getName()))
                .sorted((a, b) -> Integer.compare(a.getOrder(), b.getOrder()))
                .toList();
        List<String> byOrder = ordered.stream().map(VariableSpec::getName).toList();
        List<String> byContent = orderedPlaceholders.stream()
                .filter(n -> byOrder.contains(n)).toList();
        if (!byOrder.equals(byContent)) {
            errors.add("变量在模板内容中的出现顺序 " + byContent
                    + " 与 order 升序 " + byOrder + " 不一致；"
                    + "短信等按位置传参的渠道会发错内容");
        }

        // 6. 渠道级约束
        String channelType = template.getChannelType();
        boolean needsThirdPartyId = "ALIYUN_SMS".equals(channelType) || "WECHAT_MP".equals(channelType);
        if (needsThirdPartyId
                && (template.getThirdPartyTemplateId() == null || template.getThirdPartyTemplateId().isBlank())) {
            errors.add(channelType + " 渠道必须配置第三方模板号"
                    + ("ALIYUN_SMS".equals(channelType) ? "（如 SMS_468123456）" : "（微信模板消息 template_id）"));
        }
        if ("WECHAT_MP".equals(channelType) && orderedPlaceholders.size() > 10) {
            errors.add("微信模板消息变量数量上限为 10，当前 " + orderedPlaceholders.size() + " 个");
        }
        if ("ALIYUN_SMS".equals(channelType)) {
            int charCount = template.getContent().length();
            if (charCount > SMS_MAX_CHARS) {
                errors.add("短信内容长度 " + charCount + " 超过上限 " + SMS_MAX_CHARS);
            } else if (charCount > 70) {
                warnings.add("短信内容 " + charCount + " 字，超过 70 字将按多条计费（约 "
                        + (int) Math.ceil(charCount / 70.0) + " 条）");
            }
            if (template.getSignName() == null || template.getSignName().isBlank()) {
                warnings.add("未配置短信签名，将使用渠道实例默认签名");
            }
        }

        if ("EMAIL".equals(channelType) && (template.getTitle() == null || template.getTitle().isBlank())) {
            warnings.add("邮件模板未配置主题（title），收件人看到的主题将为空");
        }

        return new Outcome(errors, warnings);
    }
}
