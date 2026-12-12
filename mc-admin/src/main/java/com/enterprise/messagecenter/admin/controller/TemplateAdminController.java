package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.admin.service.TemplateValidator;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.core.template.RenderEngine;
import com.enterprise.messagecenter.core.template.VariableSpec;
import com.enterprise.messagecenter.core.template.VariableSpecParser;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.entity.TemplateHistory;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.TemplateStatus;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateHistoryMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模板管理（版本化 + 发布/灰度/下线/回滚）。
 *
 * <p>核心约束：
 * <ul>
 *   <li>同一 (sceneCode, channelType) 下同时只有一个 ACTIVE 版本——发送侧按 ACTIVE 取用，
 *       多版本并存会让"这封信到底用的哪版模板"变成不可回答的问题</li>
 *   <li>已发布版本不可编辑，只能新建版本再发；这样历史消息与模板内容永远可对应</li>
 *   <li>每次状态变更都写 t_template_history 全量快照，回滚有据可依</li>
 * </ul>
 */
@RestController
@RequestMapping("/admin/v1/templates")
@RequireRole(AdminRole.VIEWER)
public class TemplateAdminController {

    private final TemplateMapper templateMapper;
    private final TemplateHistoryMapper historyMapper;
    private final SceneMapper sceneMapper;
    private final TemplateValidator validator;
    private final RenderEngine renderEngine;
    private final CacheEvictBus evictBus;
    private final AuditService auditService;

    public TemplateAdminController(TemplateMapper templateMapper, TemplateHistoryMapper historyMapper,
                                   SceneMapper sceneMapper, TemplateValidator validator,
                                   RenderEngine renderEngine, CacheEvictBus evictBus,
                                   AuditService auditService) {
        this.templateMapper = templateMapper;
        this.historyMapper = historyMapper;
        this.sceneMapper = sceneMapper;
        this.validator = validator;
        this.renderEngine = renderEngine;
        this.evictBus = evictBus;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String sceneCode,
            @RequestParam(required = false) String channelType,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<Template> wrapper = new LambdaQueryWrapper<>();
        if (sceneCode != null && !sceneCode.isBlank()) {
            wrapper.eq(Template::getSceneCode, sceneCode);
        }
        if (channelType != null && !channelType.isBlank()) {
            wrapper.eq(Template::getChannelType, channelType);
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(Template::getStatus, status.toUpperCase());
        }
        wrapper.orderByAsc(Template::getSceneCode)
                .orderByAsc(Template::getChannelType)
                .orderByDesc(Template::getVersion);
        IPage<Template> result = templateMapper.selectPage(Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @GetMapping("/{id}")
    public ApiResult<Map<String, Object>> detail(@PathVariable Long id) {
        return ApiResult.ok(toView(requireTemplate(id)));
    }

    /**
     * 新建草稿。version 在 (sceneCode, channelType) 分组内自增。
     */
    @PostMapping
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> create(@RequestBody TemplateRequest request) {
        if (request.getSceneCode() == null || request.getSceneCode().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "sceneCode 不能为空");
        }
        if (request.getChannelType() == null || request.getChannelType().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "channelType 不能为空");
        }
        Scene scene = sceneMapper.selectOne(new LambdaQueryWrapper<Scene>()
                .eq(Scene::getSceneCode, request.getSceneCode()).last("LIMIT 1"));
        if (scene == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "场景不存在: " + request.getSceneCode());
        }

        Template template = new Template();
        template.setSceneCode(request.getSceneCode());
        template.setChannelType(request.getChannelType().toUpperCase());
        template.setVersion(nextVersion(request.getSceneCode(), template.getChannelType()));
        template.setStatus(TemplateStatus.DRAFT.name());
        template.setTitle(request.getTitle());
        template.setContent(request.getContent());
        template.setThirdPartyTemplateId(request.getThirdPartyTemplateId());
        template.setSignName(request.getSignName());
        template.setVariablesJson(request.getVariablesJson() == null ? "[]" : request.getVariablesJson());
        template.setStrictVariables(Boolean.TRUE.equals(request.getStrictVariables()) ? 1 : 0);
        template.setExtJson(request.getExtJson());
        template.setChangeSummary(request.getChangeSummary());
        template.setCreatedBy(AdminContext.currentUsername());

        try {
            templateMapper.insert(template);
        } catch (DuplicateKeyException e) {
            // uk_scene_channel_version 冲突：并发建版，让调用方重试即可
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "并发创建版本冲突，请重试（同场景同渠道版本号已存在）");
        }

        recordHistory(template, "CREATE", request.getChangeSummary());
        auditService.record("TEMPLATE", "CREATE", String.valueOf(template.getId()), request);
        return ApiResult.ok(toView(template));
    }

    /**
     * 编辑草稿。已发布版本禁止改内容——改了就无法解释"上周那条消息为什么长这样"。
     */
    @PutMapping("/{id}")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> update(@PathVariable Long id, @RequestBody TemplateRequest request) {
        Template template = requireTemplate(id);
        if (TemplateStatus.of(template.getStatus()) != TemplateStatus.DRAFT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有 DRAFT 状态可编辑，当前 " + template.getStatus()
                            + "；请基于该版本回滚/新建一个草稿再改");
        }
        if (request.getTitle() != null) {
            template.setTitle(request.getTitle());
        }
        if (request.getContent() != null) {
            template.setContent(request.getContent());
        }
        if (request.getThirdPartyTemplateId() != null) {
            template.setThirdPartyTemplateId(request.getThirdPartyTemplateId());
        }
        if (request.getSignName() != null) {
            template.setSignName(request.getSignName());
        }
        if (request.getVariablesJson() != null) {
            template.setVariablesJson(request.getVariablesJson());
        }
        if (request.getStrictVariables() != null) {
            template.setStrictVariables(request.getStrictVariables() ? 1 : 0);
        }
        if (request.getExtJson() != null) {
            template.setExtJson(request.getExtJson());
        }
        if (request.getChangeSummary() != null) {
            template.setChangeSummary(request.getChangeSummary());
        }
        template.setUpdatedBy(AdminContext.currentUsername());
        templateMapper.updateById(template);

        recordHistory(template, "UPDATE", request.getChangeSummary());
        auditService.record("TEMPLATE", "UPDATE", String.valueOf(id), request);
        return ApiResult.ok(toView(template));
    }

    /** 静态校验：保存前/发布前都可以调，返回全部问题而不是遇到第一个就抛 */
    @PostMapping("/{id}/validate")
    public ApiResult<Map<String, Object>> validate(@PathVariable Long id) {
        Template template = requireTemplate(id);
        TemplateValidator.Outcome outcome = validator.validate(template);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("passed", outcome.passed());
        result.put("errors", outcome.errors());
        result.put("warnings", outcome.warnings());
        return ApiResult.ok(result);
    }

    /** 用给定变量渲染一遍，供运营在发布前肉眼确认 */
    @PostMapping("/{id}/preview")
    public ApiResult<Map<String, Object>> preview(@PathVariable Long id,
                                                  @RequestBody(required = false) PreviewRequest request) {
        Template template = requireTemplate(id);
        Map<String, Object> variables = request == null || request.getVariables() == null
                ? new LinkedHashMap<>() : request.getVariables();

        List<VariableSpec> specs = VariableSpecParser.parse(template.getVariablesJson());
        List<String> missing = new ArrayList<>();
        for (VariableSpec spec : specs) {
            Object value = variables.get(spec.getName());
            if (spec.isRequired() && (value == null || "".equals(value))) {
                missing.add(spec.getName());
            }
        }
        String content = renderEngine.render(template.getContent(), variables);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("templateId", id);
        result.put("version", template.getVersion());
        result.put("channelType", template.getChannelType());
        result.put("renderedTitle", renderEngine.render(template.getTitle(), variables));
        result.put("renderedContent", content);
        result.put("charCount", content == null ? 0 : content.length());
        result.put("smsSegments", content == null ? 0 : (int) Math.ceil(content.length() / 70.0));
        result.put("missingVariables", missing);
        result.put("placeholders", renderEngine.extractPlaceholders(template.getContent()));
        return ApiResult.ok(result);
    }

    /**
     * 发布为 ACTIVE。同组内其他 ACTIVE / GRAY 版本自动置为 OFFLINE。
     */
    @PostMapping("/{id}/publish")
    @RequireRole(AdminRole.OPERATOR)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Map<String, Object>> publish(@PathVariable Long id, @RequestBody PublishRequest request) {
        Template template = requireTemplate(id);
        TemplateStatus status = TemplateStatus.of(template.getStatus());
        if (status == TemplateStatus.ACTIVE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该版本已是 ACTIVE，无需重复发布");
        }
        if (status == TemplateStatus.GRAY) {
            throw new BizException(ErrorCode.PARAM_INVALID, "灰度中的版本请使用 /promote 转正");
        }
        if (request.getChangeSummary() == null || request.getChangeSummary().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "发布必须填写变更说明（changeSummary）");
        }

        TemplateValidator.Outcome outcome = validator.validate(template);
        if (!outcome.passed()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "模板校验未通过，无法发布：" + String.join("；", outcome.errors()));
        }

        offlineOthers(template, TemplateStatus.GRAY);
        template.setStatus(TemplateStatus.ACTIVE.name());
        template.setEffectiveAt(request.getEffectiveAt() == null ? LocalDateTime.now() : request.getEffectiveAt());
        template.setChangeSummary(request.getChangeSummary());
        template.setUpdatedBy(AdminContext.currentUsername());
        templateMapper.updateById(template);

        recordHistory(template, "PUBLISH", request.getChangeSummary());
        evictTemplate(template);
        auditService.record("TEMPLATE", "PUBLISH", String.valueOf(id), request.getChangeSummary());
        return ApiResult.ok(toView(template));
    }

    /** 进入灰度：保留既有 ACTIVE 继续承载主流量，本版本按 grayRuleJson 命中部分流量 */
    @PostMapping("/{id}/gray")
    @RequireRole(AdminRole.OPERATOR)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Map<String, Object>> gray(@PathVariable Long id, @RequestBody GrayRequest request) {
        Template template = requireTemplate(id);
        if (request.getGrayRuleJson() == null || request.getGrayRuleJson().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "灰度必须提供 grayRuleJson");
        }
        TemplateValidator.Outcome outcome = validator.validate(template);
        if (!outcome.passed()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "模板校验未通过，无法进入灰度：" + String.join("；", outcome.errors()));
        }
        template.setStatus(TemplateStatus.GRAY.name());
        template.setGrayRuleJson(request.getGrayRuleJson());
        template.setChangeSummary(request.getChangeSummary());
        template.setEffectiveAt(LocalDateTime.now());
        template.setUpdatedBy(AdminContext.currentUsername());
        templateMapper.updateById(template);

        recordHistory(template, "GRAY", request.getChangeSummary());
        evictTemplate(template);
        auditService.record("TEMPLATE", "GRAY", String.valueOf(id), request);
        return ApiResult.ok(toView(template));
    }

    /** 灰度转正 */
    @PostMapping("/{id}/promote")
    @RequireRole(AdminRole.OPERATOR)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Map<String, Object>> promote(@PathVariable Long id, @RequestBody(required = false) PublishRequest request) {
        Template template = requireTemplate(id);
        if (TemplateStatus.of(template.getStatus()) != TemplateStatus.GRAY) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有 GRAY 状态可转正，当前 " + template.getStatus());
        }
        offlineOthers(template, TemplateStatus.GRAY);
        template.setStatus(TemplateStatus.ACTIVE.name());
        template.setGrayRuleJson(null);
        template.setEffectiveAt(LocalDateTime.now());
        if (request != null && request.getChangeSummary() != null) {
            template.setChangeSummary(request.getChangeSummary());
        }
        template.setUpdatedBy(AdminContext.currentUsername());
        templateMapper.updateById(template);

        recordHistory(template, "PROMOTE", template.getChangeSummary());
        evictTemplate(template);
        auditService.record("TEMPLATE", "PROMOTE", String.valueOf(id), null);
        return ApiResult.ok(toView(template));
    }

    @PostMapping("/{id}/offline")
    @RequireRole(AdminRole.OPERATOR)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Map<String, Object>> offline(@PathVariable Long id,
                                                  @RequestBody(required = false) OfflineRequest request) {
        Template template = requireTemplate(id);
        TemplateStatus status = TemplateStatus.of(template.getStatus());
        if (status == TemplateStatus.OFFLINE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该版本已下线");
        }
        // 下线当前 ACTIVE 后若同组无其他可用版本，场景会直接不可发——必须提前预警
        if (status == TemplateStatus.ACTIVE) {
            Long remaining = templateMapper.selectCount(new LambdaQueryWrapper<Template>()
                    .eq(Template::getSceneCode, template.getSceneCode())
                    .eq(Template::getChannelType, template.getChannelType())
                    .eq(Template::getStatus, TemplateStatus.GRAY.name())
                    .ne(Template::getId, template.getId()));
            if ((remaining == null || remaining == 0) && !Boolean.TRUE.equals(request == null ? null : request.getConfirm())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "下线后场景 [" + template.getSceneCode() + "] 渠道 [" + template.getChannelType()
                                + "] 将没有可用模板，该场景消息会被拒绝；确认请传 confirm=true");
            }
        }
        template.setStatus(TemplateStatus.OFFLINE.name());
        template.setChangeSummary(request == null ? null : request.getChangeSummary());
        template.setUpdatedBy(AdminContext.currentUsername());
        templateMapper.updateById(template);

        recordHistory(template, "OFFLINE", template.getChangeSummary());
        evictTemplate(template);
        auditService.record("TEMPLATE", "OFFLINE", String.valueOf(id), template.getChangeSummary());
        return ApiResult.ok(toView(template));
    }

    /**
     * 回滚：以历史版本内容生成一个新版本（version+1），默认立即发布。
     *
     * <p>不直接把老版本状态改回 ACTIVE——版本号只增不减，才能保证
     * "任何时间点的生效版本"都能被唯一确定。
     */
    @PostMapping("/{id}/rollback")
    @RequireRole(AdminRole.ADMIN)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Map<String, Object>> rollback(@PathVariable Long id, @RequestBody RollbackRequest request) {
        Template current = requireTemplate(id);
        if (request.getTargetVersion() == null) {
            throw new BizException(ErrorCode.PARAM_MISSING, "targetVersion 不能为空");
        }
        Template target = templateMapper.selectOne(new LambdaQueryWrapper<Template>()
                .eq(Template::getSceneCode, current.getSceneCode())
                .eq(Template::getChannelType, current.getChannelType())
                .eq(Template::getVersion, request.getTargetVersion())
                .last("LIMIT 1"));
        if (target == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                    "目标版本不存在: v" + request.getTargetVersion());
        }
        if (target.getId().equals(current.getId())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标版本与当前版本相同，无需回滚");
        }

        TemplateValidator.Outcome outcome = validator.validate(target);
        if (!outcome.passed()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "目标版本 v" + request.getTargetVersion() + " 已不满足当前校验规则，无法回滚："
                            + String.join("；", outcome.errors()));
        }

        Template restored = new Template();
        restored.setSceneCode(target.getSceneCode());
        restored.setChannelType(target.getChannelType());
        restored.setSceneGroupCode(target.getSceneGroupCode());
        restored.setVersion(nextVersion(target.getSceneCode(), target.getChannelType()));
        restored.setTitle(target.getTitle());
        restored.setContent(target.getContent());
        restored.setThirdPartyTemplateId(target.getThirdPartyTemplateId());
        restored.setSignName(target.getSignName());
        restored.setVariablesJson(target.getVariablesJson());
        restored.setStrictVariables(target.getStrictVariables());
        restored.setExtJson(target.getExtJson());
        restored.setGrayRuleJson(null);
        restored.setStatus(TemplateStatus.DRAFT.name());
        restored.setChangeSummary("回滚自 v" + target.getVersion()
                + (request.getChangeSummary() == null ? "" : "：" + request.getChangeSummary()));
        restored.setCreatedBy(AdminContext.currentUsername());
        templateMapper.insert(restored);

        boolean immediate = request.getImmediate() == null || request.getImmediate();
        if (immediate) {
            offlineOthers(restored, TemplateStatus.GRAY);
            restored.setStatus(TemplateStatus.ACTIVE.name());
            restored.setEffectiveAt(LocalDateTime.now());
            restored.setUpdatedBy(AdminContext.currentUsername());
            templateMapper.updateById(restored);
        }

        recordHistory(restored, "ROLLBACK", restored.getChangeSummary()
                + " ← v" + target.getVersion());
        evictTemplate(restored);
        auditService.record("TEMPLATE", "ROLLBACK", String.valueOf(id),
                "targetVersion=" + request.getTargetVersion() + ", newVersion=" + restored.getVersion()
                        + ", immediate=" + immediate);
        return ApiResult.ok(toView(restored));
    }

    @GetMapping("/{id}/history")
    public ApiResult<List<Map<String, Object>>> history(@PathVariable Long id) {
        requireTemplate(id);
        List<TemplateHistory> rows = historyMapper.selectList(new LambdaQueryWrapper<TemplateHistory>()
                .eq(TemplateHistory::getTemplateId, id)
                .orderByDesc(TemplateHistory::getId));
        return ApiResult.ok(rows.stream().map(row -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("version", row.getVersion());
            view.put("action", row.getAction());
            view.put("changeSummary", row.getChangeSummary());
            view.put("operator", row.getOperator());
            view.put("createdAt", row.getCreatedAt());
            view.put("snapshotJson", row.getSnapshotJson());
            return view;
        }).toList());
    }

    /* ------------------------------------------------------------------ */

    private void offlineOthers(Template template, TemplateStatus... alsoOffline) {
        List<String> statuses = new ArrayList<>();
        statuses.add(TemplateStatus.ACTIVE.name());
        for (TemplateStatus extra : alsoOffline) {
            statuses.add(extra.name());
        }
        templateMapper.update(null, new LambdaUpdateWrapper<Template>()
                .eq(Template::getSceneCode, template.getSceneCode())
                .eq(Template::getChannelType, template.getChannelType())
                .ne(Template::getId, template.getId())
                .in(Template::getStatus, statuses)
                .set(Template::getStatus, TemplateStatus.OFFLINE.name())
                .set(Template::getUpdatedAt, LocalDateTime.now()));
    }

    private int nextVersion(String sceneCode, String channelType) {
        Template latest = templateMapper.selectOne(new LambdaQueryWrapper<Template>()
                .eq(Template::getSceneCode, sceneCode)
                .eq(Template::getChannelType, channelType)
                .orderByDesc(Template::getVersion)
                .last("LIMIT 1"));
        return latest == null || latest.getVersion() == null ? 1 : latest.getVersion() + 1;
    }

    private void recordHistory(Template template, String action, String changeSummary) {
        TemplateHistory history = new TemplateHistory();
        history.setTemplateId(template.getId());
        history.setSceneCode(template.getSceneCode());
        history.setChannelType(template.getChannelType());
        history.setVersion(template.getVersion());
        history.setAction(action);
        history.setSnapshotJson(JsonUtils.toJson(template));
        history.setChangeSummary(changeSummary);
        history.setOperator(AdminContext.currentUsername());
        AdminContext context = AdminContext.current();
        history.setOperatorIp(context == null ? null : context.getClientIp());
        historyMapper.insert(history);
    }

    private void evictTemplate(Template template) {
        evictBus.publish("template", template.getSceneCode() + ":" + template.getChannelType());
        evictBus.publish("scene", template.getSceneCode());
    }

    private Template requireTemplate(Long id) {
        Template template = templateMapper.selectById(id);
        if (template == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "模板不存在: " + id);
        }
        return template;
    }

    private Map<String, Object> toView(Template template) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", template.getId());
        view.put("sceneCode", template.getSceneCode());
        view.put("channelType", template.getChannelType());
        view.put("version", template.getVersion());
        view.put("status", template.getStatus());
        view.put("title", template.getTitle());
        view.put("content", template.getContent());
        view.put("thirdPartyTemplateId", template.getThirdPartyTemplateId());
        view.put("signName", template.getSignName());
        view.put("variables", VariableSpecParser.parse(template.getVariablesJson()));
        view.put("strictVariables", template.getStrictVariables() != null && template.getStrictVariables() == 1);
        view.put("extJson", template.getExtJson());
        view.put("grayRuleJson", template.getGrayRuleJson());
        view.put("changeSummary", template.getChangeSummary());
        view.put("effectiveAt", template.getEffectiveAt());
        view.put("createdBy", template.getCreatedBy());
        view.put("createdAt", template.getCreatedAt());
        view.put("updatedAt", template.getUpdatedAt());
        return view;
    }

    @Data
    public static class TemplateRequest {
        private String sceneCode;
        private String channelType;
        private String title;
        private String content;
        private String thirdPartyTemplateId;
        private String signName;
        private String variablesJson;
        private Boolean strictVariables;
        private String extJson;
        private String changeSummary;
    }

    @Data
    public static class PublishRequest {
        private String changeSummary;
        private LocalDateTime effectiveAt;
    }

    @Data
    public static class GrayRequest {
        private String grayRuleJson;
        private String changeSummary;
    }

    @Data
    public static class OfflineRequest {
        private String changeSummary;
        private Boolean confirm;
    }

    @Data
    public static class RollbackRequest {
        private Integer targetVersion;
        private String changeSummary;
        /** 默认 true：回滚通常用于止血，需要立即生效 */
        private Boolean immediate;
    }

    @Data
    public static class PreviewRequest {
        private Map<String, Object> variables;
    }
}
