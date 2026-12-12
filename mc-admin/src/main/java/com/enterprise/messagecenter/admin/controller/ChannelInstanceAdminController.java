package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.admin.service.ChannelConfigCodec;
import com.enterprise.messagecenter.channel.api.MessageChannelSender;
import com.enterprise.messagecenter.channel.api.SendContext;
import com.enterprise.messagecenter.channel.api.SendResult;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.core.channel.ChannelSenderResolver;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.SceneChannel;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.ReceiveType;
import com.enterprise.messagecenter.domain.enums.TemplateStatus;
import com.enterprise.messagecenter.domain.mapper.ChannelInstanceMapper;
import com.enterprise.messagecenter.domain.mapper.SceneChannelMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.enterprise.messagecenter.infrastructure.crypto.ChannelConfigLoader;
import lombok.Data;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道实例管理（全局，不区分租户）。
 *
 * <p>渠道实例是"一套第三方凭证"的抽象：同一个 ALIYUN_SMS 可以有多个实例
 * （不同账号、不同配额池），场景绑定到实例而非渠道类型，这样渠道切换与配额隔离都不需要改代码。
 */
@RestController
@RequestMapping("/admin/v1/channel-instances")
@RequireRole(AdminRole.VIEWER)
public class ChannelInstanceAdminController {

    private final ChannelInstanceMapper instanceMapper;
    private final SceneChannelMapper sceneChannelMapper;
    private final TemplateMapper templateMapper;
    private final ChannelConfigCodec configCodec;
    private final ChannelConfigLoader configLoader;
    private final ChannelSenderResolver senderResolver;
    private final CacheEvictBus evictBus;
    private final AuditService auditService;

    public ChannelInstanceAdminController(ChannelInstanceMapper instanceMapper,
                                          SceneChannelMapper sceneChannelMapper,
                                          TemplateMapper templateMapper,
                                          ChannelConfigCodec configCodec,
                                          ChannelConfigLoader configLoader,
                                          ChannelSenderResolver senderResolver,
                                          CacheEvictBus evictBus,
                                          AuditService auditService) {
        this.instanceMapper = instanceMapper;
        this.sceneChannelMapper = sceneChannelMapper;
        this.templateMapper = templateMapper;
        this.configCodec = configCodec;
        this.configLoader = configLoader;
        this.senderResolver = senderResolver;
        this.evictBus = evictBus;
        this.auditService = auditService;
    }

    /** 枚举所有渠道类型及其能力，供前端下拉框与"已实现/未实现"提示 */
    @GetMapping("/types")
    public ApiResult<List<Map<String, Object>>> types() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ChannelType type : ChannelType.values()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("channelType", type.name());
            view.put("displayName", type.getDescription());
            view.put("reliability", type.getReliability().name());
            view.put("supportedReceiveTypes", type.getSupportedReceiveTypes().stream()
                    .map(Enum::name).sorted().toList());
            view.put("implemented", senderResolver.isImplemented(type));
            view.put("instances", instanceMapper.selectCount(new LambdaQueryWrapper<ChannelInstance>()
                    .eq(ChannelInstance::getChannelType, type.name())));
            list.add(view);
        }
        return ApiResult.ok(list);
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String channelType,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<ChannelInstance> wrapper = new LambdaQueryWrapper<>();
        if (channelType != null && !channelType.isBlank()) {
            wrapper.eq(ChannelInstance::getChannelType, channelType.toUpperCase());
        }
        if (status != null) {
            wrapper.eq(ChannelInstance::getStatus, status);
        }
        wrapper.orderByAsc(ChannelInstance::getChannelType).orderByAsc(ChannelInstance::getId);
        IPage<ChannelInstance> result = instanceMapper.selectPage(
                Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @GetMapping("/{instanceCode}")
    public ApiResult<Map<String, Object>> detail(@PathVariable String instanceCode) {
        return ApiResult.ok(toView(requireInstance(instanceCode)));
    }

    @PostMapping
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> create(@RequestBody ChannelInstanceRequest request) {
        if (request.getInstanceCode() == null
                || !request.getInstanceCode().matches("^[a-z0-9][a-z0-9_-]{2,63}$")) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "instanceCode 需匹配 ^[a-z0-9][a-z0-9_-]{2,63}$");
        }
        ChannelType channelType = parseChannelType(request.getChannelType());
        if (instanceMapper.selectCount(new LambdaQueryWrapper<ChannelInstance>()
                .eq(ChannelInstance::getInstanceCode, request.getInstanceCode())) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "instanceCode 已存在: " + request.getInstanceCode());
        }

        ChannelInstance instance = new ChannelInstance();
        instance.setInstanceCode(request.getInstanceCode());
        instance.setChannelType(channelType.name());
        instance.setInstanceName(request.getInstanceName() == null
                ? request.getInstanceCode() : request.getInstanceName());
        instance.setConfigJson(configCodec.encryptForStore(request.getConfig(), null));
        instance.setReliability(channelType.getReliability().name());
        instance.setMockEnabled(Boolean.TRUE.equals(request.getMockEnabled()) ? 1 : 0);
        instance.setQpsLimit(request.getQpsLimit() == null ? 0 : request.getQpsLimit());
        instance.setWeight(request.getWeight() == null ? 100 : request.getWeight());
        instance.setTimeoutMs(request.getTimeoutMs() == null ? 5000 : request.getTimeoutMs());
        instance.setStatus(request.getStatus() == null ? 1 : request.getStatus());
        instance.setRemark(request.getRemark());
        instance.setCreatedBy(AdminContext.currentUsername());
        instanceMapper.insert(instance);

        evictBus.publish("channel", request.getInstanceCode());
        auditService.record("CHANNEL", "CREATE", request.getInstanceCode(),
                configCodec.toMaskedJson(instance.getConfigJson()));
        return ApiResult.ok(toView(instance));
    }

    @PutMapping("/{instanceCode}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> update(@PathVariable String instanceCode,
                                                 @RequestBody ChannelInstanceRequest request) {
        ChannelInstance instance = requireInstance(instanceCode);
        if (request.getChannelType() != null
                && !request.getChannelType().equalsIgnoreCase(instance.getChannelType())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "channelType 不可修改；如需换渠道请新建实例并重新绑定场景");
        }
        if (request.getInstanceName() != null) {
            instance.setInstanceName(request.getInstanceName());
        }
        if (request.getConfig() != null) {
            instance.setConfigJson(configCodec.encryptForStore(request.getConfig(), instance.getConfigJson()));
        }
        if (request.getMockEnabled() != null) {
            instance.setMockEnabled(request.getMockEnabled() ? 1 : 0);
        }
        if (request.getQpsLimit() != null) {
            instance.setQpsLimit(request.getQpsLimit());
        }
        if (request.getWeight() != null) {
            instance.setWeight(request.getWeight());
        }
        if (request.getTimeoutMs() != null) {
            instance.setTimeoutMs(request.getTimeoutMs());
        }
        if (request.getStatus() != null) {
            instance.setStatus(request.getStatus());
        }
        if (request.getRemark() != null) {
            instance.setRemark(request.getRemark());
        }
        instance.setUpdatedBy(AdminContext.currentUsername());
        instanceMapper.updateById(instance);

        evictBus.publish("channel", instanceCode);
        auditService.record("CHANNEL", "UPDATE", instanceCode,
                configCodec.toMaskedJson(instance.getConfigJson()));
        return ApiResult.ok(toView(instance));
    }

    @DeleteMapping("/{instanceCode}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Void> delete(@PathVariable String instanceCode) {
        ChannelInstance instance = requireInstance(instanceCode);
        Long bindings = sceneChannelMapper.selectCount(new LambdaQueryWrapper<SceneChannel>()
                .eq(SceneChannel::getChannelInstanceCode, instanceCode));
        if (bindings != null && bindings > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "该实例仍被 " + bindings + " 个场景绑定，请先解绑；"
                            + "直接删除会让这些场景静默失去渠道");
        }
        instanceMapper.deleteById(instance.getId());
        evictBus.publish("channel", instanceCode);
        auditService.record("CHANNEL", "DELETE", instanceCode, null);
        return ApiResult.ok(null);
    }

    /**
     * 连通性测试。真实发送是不可逆的外部动作，因此默认只做配置完整性检查；
     * 必须显式传 confirmRealSend=true 才会真的发一条。
     */
    @PostMapping("/{instanceCode}/test")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> test(@PathVariable String instanceCode,
                                               @RequestBody TestRequest request) {
        ChannelInstance instance = requireInstance(instanceCode);
        ChannelType channelType = parseChannelType(instance.getChannelType());

        List<String> warnings = new ArrayList<>();
        Map<String, Object> config;
        try {
            config = configLoader.load(instance.getConfigJson());
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "配置解密失败，主密钥可能已更换：" + e.getMessage());
        }

        List<String> missingConfig = missingConfigKeys(channelType, config);
        if (!missingConfig.isEmpty()) {
            warnings.add("配置缺少必填项: " + String.join(", ", missingConfig));
        }
        if (!senderResolver.isImplemented(channelType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "渠道 " + channelType + " 尚未实现发送器，无法测试");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instanceCode", instanceCode);
        result.put("channelType", channelType.name());
        result.put("mockEnabled", instance.isMockOn());
        result.put("missingConfigKeys", missingConfig);
        result.put("warnings", warnings);

        boolean realSend = Boolean.TRUE.equals(request.getConfirmRealSend());
        if (!realSend) {
            result.put("mode", "CONFIG_CHECK");
            result.put("passed", missingConfig.isEmpty());
            result.put("hint", "仅做了配置检查。如需真实投递，请传 confirmRealSend=true 并指定 receiveValue");
            return ApiResult.ok(result);
        }

        if (request.getReceiveValue() == null || request.getReceiveValue().isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "真实测试必须提供 receiveValue");
        }
        ReceiveType receiveType = resolveReceiveType(channelType, request.getReceiveValue());
        if (!receiveType.isValidValue(request.getReceiveValue())) {
            throw new BizException(ErrorCode.RECEIVER_INVALID,
                    "receiveValue 与接收类型 [" + receiveType + "] 不匹配");
        }

        MessageChannelSender sender = senderResolver.resolve(channelType, false);
        SendContext context = new SendContext();
        context.setMessageId("TEST-" + System.currentTimeMillis());
        context.setSceneCode("__CONNECTIVITY_TEST__");
        context.setChannelType(channelType.name());
        context.setChannelInstanceCode(instanceCode);
        context.setReceiveType(receiveType.name());
        context.setReceiveValue(request.getReceiveValue());
        context.setThirdPartyTemplateId(request.getThirdPartyTemplateId());
        context.setSignName(ChannelConfigLoader.getString(config, "signName"));
        context.setContent(request.getContent() == null
                ? "【连通性测试】这是一条来自消息中心的测试消息，收到即表示渠道配置正确。"
                : request.getContent());
        context.setTitle("连通性测试");
        context.setVariables(request.getVariables() == null ? new LinkedHashMap<>() : request.getVariables());
        context.setInstanceConfig(config);
        context.setMock(instance.isMockOn());
        context.setAttemptNo(1);

        long start = System.currentTimeMillis();
        SendResult sendResult = sender.send(context);
        long cost = System.currentTimeMillis() - start;

        result.put("mode", "REAL_SEND");
        result.put("passed", sendResult.isSuccess());
        result.put("costMs", cost);
        result.put("errorCode", sendResult.getErrorCode());
        result.put("errorMsg", sendResult.getErrorMsg());
        result.put("thirdPartyMsgId", sendResult.getThirdPartyMsgId());
        result.put("rawResponse", sendResult.getRawResponse());
        auditService.record("CHANNEL", "TEST", instanceCode,
                "realSend=" + realSend + ", passed=" + sendResult.isSuccess());
        return ApiResult.ok(result);
    }

    /** 快速切换 MOCK。用于在测试环境整体演练而不碰真实用户 */
    @PostMapping("/{instanceCode}/toggle-mock")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> toggleMock(@PathVariable String instanceCode,
                                                     @RequestBody ToggleMockRequest request) {
        ChannelInstance instance = requireInstance(instanceCode);
        if (request.getMockEnabled() == null) {
            throw new BizException(ErrorCode.PARAM_MISSING, "mockEnabled 不能为空");
        }
        instance.setMockEnabled(request.getMockEnabled() ? 1 : 0);
        instance.setUpdatedBy(AdminContext.currentUsername());
        instanceMapper.updateById(instance);
        evictBus.publish("channel", instanceCode);
        auditService.record("CHANNEL", request.getMockEnabled() ? "ENABLE_MOCK" : "DISABLE_MOCK",
                instanceCode, request.getRemark());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instanceCode", instanceCode);
        result.put("mockEnabled", instance.isMockOn());
        result.put("notice", request.getMockEnabled()
                ? "该实例已进入 MOCK，消息不会真实投递，但仍会写发送日志"
                : "该实例已恢复真实投递");
        return ApiResult.ok(result);
    }

    /* ------------------------------------------------------------------ */

    private List<String> missingConfigKeys(ChannelType type, Map<String, Object> config) {
        List<String> required = switch (type) {
            case ALIYUN_SMS -> List.of("accessKeyId", "accessKeySecret");
            case WECHAT_MP -> List.of("appId", "appSecret");
            case WECOM_APP -> List.of("corpId", "corpSecret", "agentId");
            case EMAIL -> List.of("host", "username", "password");
            case PUSHPLUS -> List.of("token");
            default -> List.of();
        };
        return required.stream()
                .filter(key -> {
                    Object value = config.get(key);
                    return value == null || String.valueOf(value).isBlank();
                })
                .toList();
    }

    /** 按渠道支持的接收类型逐个试匹配，都匹配不上时退化为该渠道的首个类型（由后续格式校验兜底） */
    private ReceiveType resolveReceiveType(ChannelType type, String receiveValue) {
        return type.getSupportedReceiveTypes().stream()
                .filter(rt -> rt.isValidValue(receiveValue))
                .findFirst()
                .orElseGet(() -> type.getSupportedReceiveTypes().iterator().next());
    }

    private ChannelType parseChannelType(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "channelType 不能为空");
        }
        try {
            return ChannelType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "未知渠道类型: " + value
                    + "，可选: " + Arrays.toString(ChannelType.values()));
        }
    }

    private ChannelInstance requireInstance(String instanceCode) {
        ChannelInstance instance = instanceMapper.selectOne(new LambdaQueryWrapper<ChannelInstance>()
                .eq(ChannelInstance::getInstanceCode, instanceCode).last("LIMIT 1"));
        if (instance == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "渠道实例不存在: " + instanceCode);
        }
        return instance;
    }

    private Map<String, Object> toView(ChannelInstance instance) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("instanceCode", instance.getInstanceCode());
        view.put("channelType", instance.getChannelType());
        view.put("instanceName", instance.getInstanceName());
        view.put("config", configCodec.toMaskedMap(instance.getConfigJson()));
        view.put("sensitiveKeys", configCodec.sensitiveKeys(instance.getConfigJson()));
        view.put("reliability", instance.getReliability());
        view.put("mockEnabled", instance.isMockOn());
        view.put("qpsLimit", instance.getQpsLimit());
        view.put("weight", instance.getWeight());
        view.put("timeoutMs", instance.getTimeoutMs());
        view.put("status", instance.getStatus());
        view.put("remark", instance.getRemark());
        view.put("implemented", senderResolver.isImplemented(
                parseChannelTypeSafe(instance.getChannelType())));
        view.put("usedByScenes", sceneChannelMapper.selectCount(new LambdaQueryWrapper<SceneChannel>()
                .eq(SceneChannel::getChannelInstanceCode, instance.getInstanceCode())));
        view.put("createdAt", instance.getCreatedAt());
        view.put("updatedAt", instance.getUpdatedAt());
        return view;
    }

    private ChannelType parseChannelTypeSafe(String value) {
        try {
            return ChannelType.valueOf(value);
        } catch (Exception e) {
            return null;
        }
    }

    @Data
    public static class ChannelInstanceRequest {
        private String instanceCode;
        private String channelType;
        private String instanceName;
        /** 敏感字段传明文，服务端加密；回传 __UNCHANGED__ 表示不修改 */
        private Map<String, Object> config;
        private Boolean mockEnabled;
        private Integer qpsLimit;
        private Integer weight;
        private Integer timeoutMs;
        private Integer status;
        private String remark;
    }

    @Data
    public static class TestRequest {
        private Boolean confirmRealSend;
        private String receiveValue;
        private String thirdPartyTemplateId;
        private String content;
        private Map<String, Object> variables;
    }

    @Data
    public static class ToggleMockRequest {
        private Boolean mockEnabled;
        private String remark;
    }
}
