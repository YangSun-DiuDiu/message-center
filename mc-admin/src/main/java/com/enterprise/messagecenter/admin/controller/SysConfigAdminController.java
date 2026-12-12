package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.entity.SysConfig;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.mapper.SysConfigMapper;
import com.enterprise.messagecenter.infrastructure.config.SysConfigService;
import lombok.Data;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 运行期系统配置。
 *
 * <p>两条硬规则：
 * <ol>
 *   <li>{@code editable=0} 的配置是代码级开关，接口一律拒绝修改——它们改了会让程序行为与代码假设不一致</li>
 *   <li>高危开关（全局 MOCK、拒绝日志等）必须二次确认：第一次调用返回确认令牌，
 *       第二次带上令牌才真正生效。防的是"手滑点错把全公司消息变成不发送"</li>
 * </ol>
 */
@RestController
@RequestMapping("/admin/v1/configs")
@RequireRole(AdminRole.VIEWER)
public class SysConfigAdminController {

    /** 需要二次确认的高危配置 */
    private static final Set<String> HIGH_RISK_KEYS = Set.of(
            SysConfigService.MOCK_GLOBAL_ENABLED,
            SysConfigService.REJECT_LOG_ENABLED);

    private static final Duration CONFIRM_TTL = Duration.ofMinutes(5);
    private static final String CONFIRM_KEY_PREFIX = "mc:confirm:config:";

    private final SysConfigMapper configMapper;
    private final SysConfigService configService;
    private final StringRedisTemplate redis;
    private final AuditService auditService;

    public SysConfigAdminController(SysConfigMapper configMapper, SysConfigService configService,
                                    StringRedisTemplate redis, AuditService auditService) {
        this.configMapper = configMapper;
        this.configService = configService;
        this.redis = redis;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<List<Map<String, Object>>> list() {
        List<SysConfig> rows = configMapper.selectList(new LambdaQueryWrapper<SysConfig>()
                .orderByAsc(SysConfig::getConfigKey));
        return ApiResult.ok(rows.stream().map(this::toView).toList());
    }

    @GetMapping("/{key}")
    public ApiResult<Map<String, Object>> detail(@PathVariable String key) {
        return ApiResult.ok(toView(requireConfig(key)));
    }

    /**
     * 修改配置。高危项第一次调用返回 {@code needConfirm=true} 与令牌，需再调一次。
     */
    @PutMapping("/{key}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> update(@PathVariable String key,
                                                 @RequestBody ConfigUpdateRequest request) {
        SysConfig config = requireConfig(key);
        if (config.getEditable() != null && config.getEditable() == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "配置 [" + key + "] 是代码级开关（editable=0），不支持运行期修改，请改配置后重启");
        }
        if (request.getValue() == null) {
            throw new BizException(ErrorCode.PARAM_MISSING, "value 不能为空");
        }
        String newValue = request.getValue().trim();
        validateValue(config.getValueType(), newValue);

        boolean highRisk = HIGH_RISK_KEYS.contains(key)
                && !newValue.equalsIgnoreCase(String.valueOf(config.getConfigValue()));
        if (highRisk) {
            String expected = redis.opsForValue().get(CONFIRM_KEY_PREFIX + key);
            if (request.getConfirmToken() == null || request.getConfirmToken().isBlank()) {
                String token = UUID.randomUUID().toString().replace("-", "");
                redis.opsForValue().set(CONFIRM_KEY_PREFIX + key, token, CONFIRM_TTL);
                Map<String, Object> pending = new LinkedHashMap<>();
                pending.put("needConfirm", true);
                pending.put("configKey", key);
                pending.put("currentValue", config.getConfigValue());
                pending.put("newValue", newValue);
                pending.put("confirmToken", token);
                pending.put("expiresInSeconds", CONFIRM_TTL.toSeconds());
                pending.put("warning", warningOf(key, newValue));
                return ApiResult.ok(pending);
            }
            if (!request.getConfirmToken().equals(expected)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "确认令牌无效或已过期，请重新发起修改");
            }
            redis.delete(CONFIRM_KEY_PREFIX + key);
        }

        String before = config.getConfigValue();
        config.setConfigValue(newValue);
        config.setUpdatedBy(AdminContext.currentUsername());
        configMapper.updateById(config);

        configService.invalidate(key);
        auditService.record("CONFIG", "UPDATE", key,
                "before=" + before + ", after=" + newValue
                        + (request.getReason() == null ? "" : ", reason=" + request.getReason()));

        Map<String, Object> result = toView(config);
        result.put("needConfirm", false);
        result.put("beforeValue", before);
        result.put("notice", "本机已立即生效，其他实例最多 30 秒后生效（配置本地缓存 TTL）");
        return ApiResult.ok(result);
    }

    /* ------------------------------------------------------------------ */

    private void validateValue(String valueType, String value) {
        if (valueType == null) {
            return;
        }
        switch (valueType.toUpperCase()) {
            case "INT" -> {
                try {
                    Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "该配置为 INT 类型，值 [" + value + "] 不合法");
                }
            }
            case "BOOL" -> {
                if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "该配置为 BOOL 类型，只能是 true 或 false");
                }
            }
            case "JSON" -> {
                try {
                    JsonUtils.parse(value, Object.class);
                } catch (Exception e) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "该配置为 JSON 类型，解析失败: " + e.getMessage());
                }
            }
            default -> {
                // STRING 不校验
            }
        }
    }

    private String warningOf(String key, String newValue) {
        if (SysConfigService.MOCK_GLOBAL_ENABLED.equals(key)) {
            return "true".equalsIgnoreCase(newValue)
                    ? "开启后全平台所有消息将不再真实投递（只写日志），生产环境请仅在演练时开启"
                    : "关闭后所有渠道恢复真实投递，请确认渠道凭证与模板均已就绪";
        }
        return "该配置影响面较大，请确认后提交";
    }

    private SysConfig requireConfig(String key) {
        SysConfig config = configMapper.selectOne(new LambdaQueryWrapper<SysConfig>()
                .eq(SysConfig::getConfigKey, key).last("LIMIT 1"));
        if (config == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "配置项不存在: " + key);
        }
        return config;
    }

    private Map<String, Object> toView(SysConfig config) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("configKey", config.getConfigKey());
        view.put("configValue", config.getConfigValue());
        view.put("valueType", config.getValueType());
        view.put("description", config.getDescription());
        view.put("editable", config.getEditable() != null && config.getEditable() == 1);
        view.put("highRisk", HIGH_RISK_KEYS.contains(config.getConfigKey()));
        view.put("updatedBy", config.getUpdatedBy());
        view.put("updatedAt", config.getUpdatedAt());
        return view;
    }

    @Data
    public static class ConfigUpdateRequest {
        private String value;
        private String confirmToken;
        private String reason;
    }
}
