package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.domain.entity.AppScene;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.entity.SceneChannel;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.TemplateStatus;
import com.enterprise.messagecenter.domain.mapper.AppSceneMapper;
import com.enterprise.messagecenter.domain.mapper.ChannelInstanceMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.SceneChannelMapper;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * 场景管理与渠道绑定。
 */
@RestController
@RequestMapping("/admin/v1/scenes")
@RequireRole(AdminRole.VIEWER)
public class SceneAdminController {

    private final SceneMapper sceneMapper;
    private final SceneChannelMapper sceneChannelMapper;
    private final ChannelInstanceMapper channelInstanceMapper;
    private final TemplateMapper templateMapper;
    private final AppSceneMapper appSceneMapper;
    private final MessageMapper messageMapper;
    private final CacheEvictBus evictBus;
    private final AuditService auditService;

    public SceneAdminController(SceneMapper sceneMapper, SceneChannelMapper sceneChannelMapper,
                                ChannelInstanceMapper channelInstanceMapper,
                                TemplateMapper templateMapper, AppSceneMapper appSceneMapper,
                                MessageMapper messageMapper, CacheEvictBus evictBus,
                                AuditService auditService) {
        this.sceneMapper = sceneMapper;
        this.sceneChannelMapper = sceneChannelMapper;
        this.channelInstanceMapper = channelInstanceMapper;
        this.templateMapper = templateMapper;
        this.appSceneMapper = appSceneMapper;
        this.messageMapper = messageMapper;
        this.evictBus = evictBus;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String bizDomain,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<Scene> wrapper = new LambdaQueryWrapper<>();
        if (bizDomain != null && !bizDomain.isBlank()) {
            wrapper.eq(Scene::getBizDomain, bizDomain);
        }
        if (status != null) {
            wrapper.eq(Scene::getStatus, status);
        }
        if (keyword != null && !keyword.isBlank()) {
            wrapper.and(w -> w.like(Scene::getSceneCode, keyword).or().like(Scene::getSceneName, keyword));
        }
        wrapper.orderByDesc(Scene::getId);
        IPage<Scene> result = sceneMapper.selectPage(Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @GetMapping("/{sceneCode}")
    public ApiResult<Map<String, Object>> detail(@PathVariable String sceneCode) {
        return ApiResult.ok(toView(requireScene(sceneCode)));
    }

    @PostMapping
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> create(@RequestBody SceneRequest request) {
        if (request.getSceneCode() == null || !request.getSceneCode().matches("^[A-Z][A-Z0-9_]{2,63}$")) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sceneCode 需匹配 ^[A-Z][A-Z0-9_]{2,63}$，创建后不可修改");
        }
        if (sceneMapper.selectCount(new LambdaQueryWrapper<Scene>()
                .eq(Scene::getSceneCode, request.getSceneCode())) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "sceneCode 已存在: " + request.getSceneCode());
        }

        Scene scene = new Scene();
        scene.setSceneCode(request.getSceneCode());
        scene.setSceneName(request.getSceneName() == null ? request.getSceneCode() : request.getSceneName());
        scene.setBizDomain(request.getBizDomain());
        scene.setAllowFallback(Boolean.TRUE.equals(request.getAllowFallback()) ? 1 : 0);
        scene.setFallbackDelayMs(0);
        scene.setDedupWindowSeconds(request.getDedupWindowSeconds() == null ? 86400 : request.getDedupWindowSeconds());
        scene.setRetryPolicyJson(request.getRetryPolicyJson());
        scene.setMaxRetry(request.getMaxRetry() == null ? 3 : request.getMaxRetry());
        scene.setMockEnabled(Boolean.TRUE.equals(request.getMockEnabled()) ? 1 : 0);
        scene.setStatus(1);
        scene.setDescription(request.getDescription());
        scene.setCreatedBy("admin");
        sceneMapper.insert(scene);

        evictBus.publish("scene", scene.getSceneCode());
        auditService.record("SCENE", "CREATE", scene.getSceneCode(), request);
        return ApiResult.ok(toView(scene));
    }

    @PutMapping("/{sceneCode}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> update(@PathVariable String sceneCode,
                                                 @RequestBody SceneRequest request) {
        Scene scene = requireScene(sceneCode);
        if (request.getSceneName() != null) {
            scene.setSceneName(request.getSceneName());
        }
        if (request.getBizDomain() != null) {
            scene.setBizDomain(request.getBizDomain());
        }
        if (request.getAllowFallback() != null) {
            scene.setAllowFallback(request.getAllowFallback() ? 1 : 0);
        }
        if (request.getDedupWindowSeconds() != null) {
            scene.setDedupWindowSeconds(request.getDedupWindowSeconds());
        }
        if (request.getRetryPolicyJson() != null) {
            scene.setRetryPolicyJson(request.getRetryPolicyJson());
        }
        if (request.getMaxRetry() != null) {
            scene.setMaxRetry(request.getMaxRetry());
        }
        if (request.getMockEnabled() != null) {
            scene.setMockEnabled(request.getMockEnabled() ? 1 : 0);
        }
        if (request.getStatus() != null) {
            scene.setStatus(request.getStatus());
        }
        if (request.getDescription() != null) {
            scene.setDescription(request.getDescription());
        }
        scene.setUpdatedBy("admin");
        sceneMapper.updateById(scene);

        evictBus.publish("scene", sceneCode);
        auditService.record("SCENE", "UPDATE", sceneCode, request);
        return ApiResult.ok(toView(scene));
    }

    @DeleteMapping("/{sceneCode}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Void> delete(@PathVariable String sceneCode) {
        Scene scene = requireScene(sceneCode);
        Long activeTemplates = templateMapper.selectCount(new LambdaQueryWrapper<Template>()
                .eq(Template::getSceneCode, sceneCode)
                .eq(Template::getStatus, TemplateStatus.ACTIVE.name()));
        if (activeTemplates != null && activeTemplates > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "场景下仍有启用的模板，请先下线模板再删除场景");
        }
        Long bindings = sceneChannelMapper.selectCount(new LambdaQueryWrapper<SceneChannel>()
                .eq(SceneChannel::getSceneCode, sceneCode));
        if (bindings != null && bindings > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "场景仍绑定渠道，请先解除绑定再删除");
        }
        sceneMapper.deleteById(scene.getId());
        appSceneMapper.delete(new LambdaQueryWrapper<AppScene>().eq(AppScene::getSceneCode, sceneCode));
        evictBus.publish("scene", sceneCode);
        auditService.record("SCENE", "DELETE", sceneCode, null);
        return ApiResult.ok(null);
    }

    @GetMapping("/{sceneCode}/channels")
    public ApiResult<List<Map<String, Object>>> listChannels(@PathVariable String sceneCode) {
        requireScene(sceneCode);
        List<SceneChannel> bindings = sceneChannelMapper.selectList(
                new LambdaQueryWrapper<SceneChannel>()
                        .eq(SceneChannel::getSceneCode, sceneCode)
                        .orderByAsc(SceneChannel::getPriority));
        List<Map<String, Object>> views = new ArrayList<>();
        for (SceneChannel binding : bindings) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("channelInstanceCode", binding.getChannelInstanceCode());
            view.put("priority", binding.getPriority());
            view.put("fallbackEnabled", binding.getFallbackEnabled() != null && binding.getFallbackEnabled() == 1);
            view.put("status", binding.getStatus());
            ChannelInstance instance = channelInstanceMapper.selectOne(
                    new LambdaQueryWrapper<ChannelInstance>()
                            .eq(ChannelInstance::getInstanceCode, binding.getChannelInstanceCode())
                            .last("LIMIT 1"));
            if (instance != null) {
                view.put("channelType", instance.getChannelType());
                view.put("instanceName", instance.getInstanceName());
                view.put("mockEnabled", instance.isMockOn());
            }
            views.add(view);
        }
        return ApiResult.ok(views);
    }

    /**
     * 整体覆盖渠道绑定。
     * <p>用整体覆盖而非单条增删：主渠道唯一性约束下，单条操作容易产生
     * 「删了主渠道但新主渠道还没插入」的中间态。整体覆盖在一个事务内完成，天然满足约束。
     */
    @PutMapping("/{sceneCode}/channels")
    @RequireRole(AdminRole.ADMIN)
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<List<Map<String, Object>>> bindChannels(@PathVariable String sceneCode,
                                                             @RequestBody ChannelBindRequest request) {
        Scene scene = requireScene(sceneCode);
        if (request.getChannels() == null || request.getChannels().isEmpty()) {
            // 空列表 = 解绑该场景下全部渠道。
            //
            // 为什么需要这个分支：渠道实例删除要求「先解绑」，场景删除要求「先解绑」，
            // 而绑定只能整体覆盖且原实现要求至少一个主渠道——于是「只剩一个渠道的场景」
            // 和「被唯一绑定的实例」互相卡死，任何一方都删不掉，只能改库。
            // 解绑后场景不可发（发送返回 404003），这是下线流程中的正常中间状态，
            // 所以用 confirm=true 做二次确认，避免误传空数组把线上配置清空。
            if (!Boolean.TRUE.equals(request.getConfirm())) {
                throw new BizException(ErrorCode.PARAM_MISSING,
                        "channels 为空表示解绑该场景下的全部渠道，解绑后该场景将不可发送；"
                                + "确认请传 confirm=true");
            }
            sceneChannelMapper.delete(new LambdaQueryWrapper<SceneChannel>()
                    .eq(SceneChannel::getSceneCode, sceneCode));
            scene.setAllowFallback(0);
            sceneMapper.updateById(scene);
            evictBus.publish("scene", sceneCode);
            auditService.record("SCENE", "UNBIND_ALL_CHANNELS", sceneCode, null);
            return listChannels(sceneCode);
        }

        long primaryCount = request.getChannels().stream()
                .filter(c -> c.getPriority() != null && c.getPriority() == 1).count();
        if (primaryCount != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "必须且只能有一个 priority=1 的主渠道，当前 " + primaryCount + " 个");
        }

        // 校验渠道实例存在、启用，且该渠道有启用模板
        for (ChannelBindingRequest item : request.getChannels()) {
            ChannelInstance instance = channelInstanceMapper.selectOne(
                    new LambdaQueryWrapper<ChannelInstance>()
                            .eq(ChannelInstance::getInstanceCode, item.getChannelInstanceCode())
                            .last("LIMIT 1"));
            if (instance == null) {
                throw new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                        "渠道实例不存在: " + item.getChannelInstanceCode());
            }
            if (!instance.isEnabled()) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "渠道实例已停用: " + item.getChannelInstanceCode());
            }
            Long activeTemplates = templateMapper.selectCount(new LambdaQueryWrapper<Template>()
                    .eq(Template::getSceneCode, sceneCode)
                    .eq(Template::getChannelType, instance.getChannelType())
                    .eq(Template::getStatus, TemplateStatus.ACTIVE.name()));
            if (activeTemplates == null || activeTemplates == 0) {
                throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND,
                        "场景 [" + sceneCode + "] 在渠道 [" + instance.getChannelType()
                                + "] 下没有启用的模板，请先发布模板再绑定渠道");
            }
        }

        sceneChannelMapper.delete(new LambdaQueryWrapper<SceneChannel>()
                .eq(SceneChannel::getSceneCode, sceneCode));
        for (ChannelBindingRequest item : request.getChannels()) {
            SceneChannel binding = new SceneChannel();
            binding.setSceneCode(sceneCode);
            binding.setChannelInstanceCode(item.getChannelInstanceCode());
            binding.setPriority(item.getPriority());
            binding.setFallbackEnabled(Boolean.TRUE.equals(item.getFallbackEnabled()) ? 1 : 0);
            binding.setStatus(1);
            binding.setRemark(item.getRemark());
            binding.setCreatedBy("admin");
            sceneChannelMapper.insert(binding);
        }
        scene.setAllowFallback(request.getChannels().size() > 1 && Boolean.TRUE.equals(request.getAllowFallback())
                ? 1 : 0);
        sceneMapper.updateById(scene);

        evictBus.publish("scene", sceneCode);
        auditService.record("SCENE", "BIND_CHANNEL", sceneCode, request.getChannels());
        return listChannels(sceneCode);
    }

    /** 影响面分析：下线场景前先看有多少接入方在用、近 7 天发了多少 */
    @GetMapping("/{sceneCode}/impact")
    public ApiResult<Map<String, Object>> impact(@PathVariable String sceneCode) {
        requireScene(sceneCode);
        Long appCount = appSceneMapper.selectCount(new LambdaQueryWrapper<AppScene>()
                .eq(AppScene::getSceneCode, sceneCode).eq(AppScene::getStatus, 1));
        Long messageCount = messageMapper.selectCount(new LambdaQueryWrapper<Message>()
                .eq(Message::getSceneCode, sceneCode)
                .ge(Message::getCreatedAt, LocalDateTime.now().minusDays(7)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sceneCode", sceneCode);
        result.put("authorizedApps", appCount);
        result.put("messagesLast7Days", messageCount);
        return ApiResult.ok(result);
    }

    private Scene requireScene(String sceneCode) {
        Scene scene = sceneMapper.selectOne(new LambdaQueryWrapper<Scene>()
                .eq(Scene::getSceneCode, sceneCode).last("LIMIT 1"));
        if (scene == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "场景不存在: " + sceneCode);
        }
        return scene;
    }

    private Map<String, Object> toView(Scene scene) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("sceneCode", scene.getSceneCode());
        view.put("sceneName", scene.getSceneName());
        view.put("bizDomain", scene.getBizDomain());
        view.put("allowFallback", scene.getAllowFallback() != null && scene.getAllowFallback() == 1);
        view.put("dedupWindowSeconds", scene.getDedupWindowSeconds());
        view.put("retryPolicyJson", scene.getRetryPolicyJson());
        view.put("maxRetry", scene.getMaxRetry());
        view.put("mockEnabled", scene.getMockEnabled() != null && scene.getMockEnabled() == 1);
        view.put("status", scene.getStatus());
        view.put("description", scene.getDescription());
        view.put("createdAt", scene.getCreatedAt());
        return view;
    }

    public static class SceneRequest {
        private String sceneCode;
        private String sceneName;
        private String bizDomain;
        private Boolean allowFallback;
        private Integer dedupWindowSeconds;
        private String retryPolicyJson;
        private Integer maxRetry;
        private Boolean mockEnabled;
        private Integer status;
        private String description;

        public String getSceneCode() {
            return sceneCode;
        }

        public void setSceneCode(String sceneCode) {
            this.sceneCode = sceneCode;
        }

        public String getSceneName() {
            return sceneName;
        }

        public void setSceneName(String sceneName) {
            this.sceneName = sceneName;
        }

        public String getBizDomain() {
            return bizDomain;
        }

        public void setBizDomain(String bizDomain) {
            this.bizDomain = bizDomain;
        }

        public Boolean getAllowFallback() {
            return allowFallback;
        }

        public void setAllowFallback(Boolean allowFallback) {
            this.allowFallback = allowFallback;
        }

        public Integer getDedupWindowSeconds() {
            return dedupWindowSeconds;
        }

        public void setDedupWindowSeconds(Integer dedupWindowSeconds) {
            this.dedupWindowSeconds = dedupWindowSeconds;
        }

        public String getRetryPolicyJson() {
            return retryPolicyJson;
        }

        public void setRetryPolicyJson(String retryPolicyJson) {
            this.retryPolicyJson = retryPolicyJson;
        }

        public Integer getMaxRetry() {
            return maxRetry;
        }

        public void setMaxRetry(Integer maxRetry) {
            this.maxRetry = maxRetry;
        }

        public Boolean getMockEnabled() {
            return mockEnabled;
        }

        public void setMockEnabled(Boolean mockEnabled) {
            this.mockEnabled = mockEnabled;
        }

        public Integer getStatus() {
            return status;
        }

        public void setStatus(Integer status) {
            this.status = status;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
        }
    }

    public static class ChannelBindRequest {
        private List<ChannelBindingRequest> channels;
        private Boolean allowFallback;
        /** 仅当 channels 为空时使用：确认解绑全部渠道 */
        private Boolean confirm;

        public Boolean getConfirm() {
            return confirm;
        }

        public void setConfirm(Boolean confirm) {
            this.confirm = confirm;
        }

        public List<ChannelBindingRequest> getChannels() {
            return channels;
        }

        public void setChannels(List<ChannelBindingRequest> channels) {
            this.channels = channels;
        }

        public Boolean getAllowFallback() {
            return allowFallback;
        }

        public void setAllowFallback(Boolean allowFallback) {
            this.allowFallback = allowFallback;
        }
    }

    public static class ChannelBindingRequest {
        private String channelInstanceCode;
        private Integer priority = 1;
        private Boolean fallbackEnabled;
        private String remark;

        public String getChannelInstanceCode() {
            return channelInstanceCode;
        }

        public void setChannelInstanceCode(String channelInstanceCode) {
            this.channelInstanceCode = channelInstanceCode;
        }

        public Integer getPriority() {
            return priority;
        }

        public void setPriority(Integer priority) {
            this.priority = priority;
        }

        public Boolean getFallbackEnabled() {
            return fallbackEnabled;
        }

        public void setFallbackEnabled(Boolean fallbackEnabled) {
            this.fallbackEnabled = fallbackEnabled;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }
    }
}
