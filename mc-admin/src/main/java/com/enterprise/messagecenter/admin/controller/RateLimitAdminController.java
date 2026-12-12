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
import com.enterprise.messagecenter.core.guard.RateLimitGuard;
import com.enterprise.messagecenter.domain.entity.App;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.RateLimitRule;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.LimitType;
import com.enterprise.messagecenter.domain.enums.ScopeType;
import com.enterprise.messagecenter.domain.mapper.AppMapper;
import com.enterprise.messagecenter.domain.mapper.ChannelInstanceMapper;
import com.enterprise.messagecenter.domain.mapper.RateLimitRuleMapper;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.enterprise.messagecenter.infrastructure.redis.RedisKeys;
import com.enterprise.messagecenter.infrastructure.redis.RedisRateLimiter;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 三级限流规则管理。
 *
 * <p>同一个 scope 同一种 limitType 只保留一条：多条叠加会让"到底限到多少"不可预测，
 * 因此创建时按 (scopeType, scopeValue, limitType) 做覆盖写（upsert）而非插入新记录。
 */
@RestController
@RequestMapping("/admin/v1/rate-limits")
@RequireRole(AdminRole.VIEWER)
public class RateLimitAdminController {

    private final RateLimitRuleMapper ruleMapper;
    private final AppMapper appMapper;
    private final SceneMapper sceneMapper;
    private final ChannelInstanceMapper channelInstanceMapper;
    private final RedisRateLimiter limiter;
    private final RateLimitGuard rateLimitGuard;
    private final CacheEvictBus evictBus;
    private final AuditService auditService;

    public RateLimitAdminController(RateLimitRuleMapper ruleMapper, AppMapper appMapper,
                                    SceneMapper sceneMapper,
                                    ChannelInstanceMapper channelInstanceMapper,
                                    RedisRateLimiter limiter, RateLimitGuard rateLimitGuard,
                                    CacheEvictBus evictBus, AuditService auditService) {
        this.ruleMapper = ruleMapper;
        this.appMapper = appMapper;
        this.sceneMapper = sceneMapper;
        this.channelInstanceMapper = channelInstanceMapper;
        this.limiter = limiter;
        this.rateLimitGuard = rateLimitGuard;
        this.evictBus = evictBus;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) String scopeValue,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<RateLimitRule> wrapper = new LambdaQueryWrapper<>();
        if (scopeType != null && !scopeType.isBlank()) {
            wrapper.eq(RateLimitRule::getScopeType, scopeType.toUpperCase());
        }
        if (scopeValue != null && !scopeValue.isBlank()) {
            wrapper.eq(RateLimitRule::getScopeValue, scopeValue);
        }
        if (status != null) {
            wrapper.eq(RateLimitRule::getStatus, status);
        }
        wrapper.orderByAsc(RateLimitRule::getScopeType)
                .orderByAsc(RateLimitRule::getScopeValue)
                .orderByAsc(RateLimitRule::getId);
        IPage<RateLimitRule> result = ruleMapper.selectPage(Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    /** 新增或覆盖同 (scopeType, scopeValue, limitType) 的规则 */
    @PostMapping
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> upsert(@RequestBody RateLimitRequest request) {
        ScopeType scopeType = parseScope(request.getScopeType());
        if (scopeType == ScopeType.GLOBAL || scopeType == ScopeType.TENANT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "Phase 1 限流只支持 APP / SCENE / CHANNEL 三级");
        }
        LimitType limitType = parseLimitType(request.getLimitType());
        String scopeValue = resolveScopeValue(scopeType, request.getScopeValue());
        int threshold = request.getThreshold() == null ? 0 : request.getThreshold();
        if (threshold <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "threshold 必须大于 0；如需取消限制请直接禁用或删除规则");
        }
        int burst = request.getBurst() == null ? 0 : request.getBurst();
        if (burst < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "burst 不能为负数");
        }
        if (burst > 0 && burst < threshold) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "burst(" + burst + ") 小于 threshold(" + threshold
                            + ") 会导致稳态吞吐被压到 burst 以下，请调大 burst 或降低 threshold");
        }

        RateLimitRule existing = ruleMapper.selectOne(new LambdaQueryWrapper<RateLimitRule>()
                .eq(RateLimitRule::getScopeType, scopeType.name())
                .eq(RateLimitRule::getScopeValue, scopeValue)
                .eq(RateLimitRule::getLimitType, limitType.name())
                .last("LIMIT 1"));

        String action;
        RateLimitRule rule;
        if (existing != null) {
            rule = existing;
            rule.setThreshold(threshold);
            rule.setBurst(burst);
            rule.setStatus(request.getStatus() == null ? 1 : request.getStatus());
            if (request.getRemark() != null) {
                rule.setRemark(request.getRemark());
            }
            ruleMapper.updateById(rule);
            action = "UPDATE";
        } else {
            rule = new RateLimitRule();
            rule.setScopeType(scopeType.name());
            rule.setScopeValue(scopeValue);
            rule.setLimitType(limitType.name());
            rule.setThreshold(threshold);
            rule.setBurst(burst);
            rule.setStatus(request.getStatus() == null ? 1 : request.getStatus());
            rule.setRemark(request.getRemark());
            ruleMapper.insert(rule);
            action = "CREATE";
        }

        invalidate();
        auditService.record("RATE_LIMIT", action, String.valueOf(rule.getId()),
                scopeType + "/" + scopeValue + "/" + limitType + "=" + threshold + "(burst=" + burst + ")");
        return ApiResult.ok(toView(rule));
    }

    @PutMapping("/{id}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> update(@PathVariable Long id, @RequestBody RateLimitRequest request) {
        RateLimitRule rule = requireRule(id);
        if (request.getThreshold() != null) {
            if (request.getThreshold() <= 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "threshold 必须大于 0");
            }
            rule.setThreshold(request.getThreshold());
        }
        if (request.getBurst() != null) {
            rule.setBurst(request.getBurst());
        }
        if (request.getStatus() != null) {
            rule.setStatus(request.getStatus());
        }
        if (request.getRemark() != null) {
            rule.setRemark(request.getRemark());
        }
        ruleMapper.updateById(rule);
        invalidate();
        auditService.record("RATE_LIMIT", "UPDATE", String.valueOf(id), request);
        return ApiResult.ok(toView(rule));
    }

    @DeleteMapping("/{id}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Void> delete(@PathVariable Long id) {
        RateLimitRule rule = requireRule(id);
        ruleMapper.deleteById(id);
        invalidate();
        auditService.record("RATE_LIMIT", "DELETE", String.valueOf(id),
                rule.getScopeType() + "/" + rule.getScopeValue() + "/" + rule.getLimitType());
        return ApiResult.ok(null);
    }

    /**
     * 当前占用情况。限流出问题时第一件事是看"是规则配小了，还是流量真的暴涨"，
     * 这个接口就是为了省掉登 Redis 的步骤。
     */
    @GetMapping("/usage")
    public ApiResult<List<Map<String, Object>>> usage(
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) String scopeValue) {
        LambdaQueryWrapper<RateLimitRule> wrapper = new LambdaQueryWrapper<RateLimitRule>()
                .eq(RateLimitRule::getStatus, 1);
        if (scopeType != null && !scopeType.isBlank()) {
            wrapper.eq(RateLimitRule::getScopeType, scopeType.toUpperCase());
        }
        if (scopeValue != null && !scopeValue.isBlank()) {
            wrapper.eq(RateLimitRule::getScopeValue, scopeValue);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (RateLimitRule rule : ruleMapper.selectList(wrapper)) {
            LimitType limitType = LimitType.of(rule.getLimitType());
            if (limitType == null) {
                continue;
            }
            String key = RedisKeys.rateLimit(
                    rule.getScopeType().toLowerCase() + ":" + limitType.name(), rule.getScopeValue());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("scopeType", rule.getScopeType());
            view.put("scopeValue", rule.getScopeValue());
            view.put("limitType", limitType.name());
            view.put("threshold", rule.getThreshold());
            view.put("burst", rule.effectiveBurst());
            if (limitType == LimitType.QPS) {
                double tokens = limiter.currentTokens(key);
                view.put("remainingTokens", tokens < 0 ? null : Math.round(tokens));
                view.put("used", rule.getThreshold() == null || tokens < 0
                        ? null : Math.max(0, Math.round(rule.effectiveBurst() - tokens)));
            } else {
                long used = limiter.currentWindowUsage(key, limitType.getWindowSeconds());
                view.put("used", used);
                view.put("remaining", Math.max(0, (rule.getThreshold() == null ? 0 : rule.getThreshold()) - used));
                view.put("windowSeconds", limitType.getWindowSeconds());
            }
            list.add(view);
        }
        return ApiResult.ok(list);
    }

    /* ------------------------------------------------------------------ */

    private void invalidate() {
        rateLimitGuard.evictAll();
        evictBus.publish("ratelimit", "*");
    }

    private RateLimitRule requireRule(Long id) {
        RateLimitRule rule = ruleMapper.selectById(id);
        if (rule == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "限流规则不存在: " + id);
        }
        return rule;
    }

    private ScopeType parseScope(String value) {
        try {
            return ScopeType.valueOf(value.trim().toUpperCase());
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "scopeType 只能是 APP / SCENE / CHANNEL");
        }
    }

    private LimitType parseLimitType(String value) {
        try {
            return LimitType.valueOf(value.trim().toUpperCase());
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "limitType 只能是 QPS / QPM / QPD");
        }
    }

    private String resolveScopeValue(ScopeType scopeType, String scopeValue) {
        if (scopeValue == null || scopeValue.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "scopeValue 不能为空");
        }
        String value = scopeValue.trim();
        boolean exists = switch (scopeType) {
            case APP -> appMapper.selectCount(new LambdaQueryWrapper<App>()
                    .eq(App::getAppKey, value)) > 0;
            case SCENE -> sceneMapper.selectCount(new LambdaQueryWrapper<Scene>()
                    .eq(Scene::getSceneCode, value)) > 0;
            case CHANNEL -> channelInstanceMapper.selectCount(new LambdaQueryWrapper<ChannelInstance>()
                    .eq(ChannelInstance::getInstanceCode, value)) > 0;
            default -> false;
        };
        if (!exists) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                    scopeType + " 不存在: " + value);
        }
        return value;
    }

    private Map<String, Object> toView(RateLimitRule rule) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", rule.getId());
        view.put("scopeType", rule.getScopeType());
        view.put("scopeValue", rule.getScopeValue());
        view.put("limitType", rule.getLimitType());
        view.put("threshold", rule.getThreshold());
        view.put("burst", rule.effectiveBurst());
        view.put("status", rule.getStatus());
        view.put("remark", rule.getRemark());
        view.put("createdAt", rule.getCreatedAt());
        view.put("updatedAt", rule.getUpdatedAt());
        return view;
    }

    @Data
    public static class RateLimitRequest {
        private String scopeType;
        private String scopeValue;
        private String limitType;
        private Integer threshold;
        private Integer burst;
        private Integer status;
        private String remark;
    }
}
