package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.common.SensitiveMasker;
import com.enterprise.messagecenter.core.guard.BlacklistGuard;
import com.enterprise.messagecenter.domain.entity.Blacklist;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.BlacklistScope;
import com.enterprise.messagecenter.domain.enums.ListType;
import com.enterprise.messagecenter.domain.mapper.BlacklistMapper;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 黑名单管理（三级：GLOBAL / APP / SCENE）。
 *
 * <p>三级而不是单级的原因：用户投诉退订要全局拦截；某个接入方被恶意刷接口要按 appKey 拦截；
 * 某场景单条线出问题要按场景拦截。只有全局一级会逼着运维用"全局拦截"处理局部问题。
 */
@RestController
@RequestMapping("/admin/v1/blacklist")
@RequireRole(AdminRole.VIEWER)
public class BlacklistAdminController {

    private final BlacklistMapper blacklistMapper;
    private final SceneMapper sceneMapper;
    private final BlacklistGuard blacklistGuard;
    private final CacheEvictBus evictBus;
    private final AuditService auditService;

    public BlacklistAdminController(BlacklistMapper blacklistMapper, SceneMapper sceneMapper,
                                    BlacklistGuard blacklistGuard, CacheEvictBus evictBus,
                                    AuditService auditService) {
        this.blacklistMapper = blacklistMapper;
        this.sceneMapper = sceneMapper;
        this.blacklistGuard = blacklistGuard;
        this.evictBus = evictBus;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) String scopeValue,
            @RequestParam(required = false) String listType,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<Blacklist> wrapper = new LambdaQueryWrapper<>();
        if (scopeType != null && !scopeType.isBlank()) {
            wrapper.eq(Blacklist::getScopeType, scopeType.toUpperCase());
        }
        if (scopeValue != null && !scopeValue.isBlank()) {
            wrapper.eq(Blacklist::getScopeValue, scopeValue);
        }
        if (listType != null && !listType.isBlank()) {
            wrapper.eq(Blacklist::getListType, listType.toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(Blacklist::getTargetValue, keyword);
        }
        wrapper.orderByDesc(Blacklist::getId);
        IPage<Blacklist> result = blacklistMapper.selectPage(Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @PostMapping
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> create(@RequestBody BlacklistRequest request) {
        BlacklistScope scope = parseScope(request.getScopeType());
        ListType type = parseListType(request.getListType());
        String target = request.getTargetValue() == null ? null : request.getTargetValue().trim();
        if (target == null || target.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "targetValue 不能为空");
        }
        validateTarget(type, target);

        String scopeValue = resolveScopeValue(scope, request.getScopeValue());
        if (blacklistMapper.selectCount(new LambdaQueryWrapper<Blacklist>()
                .eq(Blacklist::getScopeType, scope.name())
                .eq(Blacklist::getScopeValue, scopeValue)
                .eq(Blacklist::getListType, type.name())
                .eq(Blacklist::getTargetValue, target)
                .eq(Blacklist::getStatus, 1)) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "该条目已存在: " + scope + "/" + scopeValue + "/" + target);
        }

        Blacklist row = new Blacklist();
        row.setScopeType(scope.name());
        row.setScopeValue(scopeValue);
        row.setListType(type.name());
        row.setTargetValue(target);
        row.setReason(request.getReason());
        row.setSource("MANUAL");
        row.setExpireAt(resolveExpireAt(request));
        row.setStatus(1);
        row.setCreatedBy(AdminContext.currentUsername());
        blacklistMapper.insert(row);

        blacklistGuard.evict(scope.name(), scopeValue);
        evictBus.publish("blacklist", scope.name() + ":" + scopeValue);
        auditService.record("BLACKLIST", "CREATE", String.valueOf(row.getId()),
                "scope=" + scope + ", target=" + target + ", expireAt=" + row.getExpireAt());
        return ApiResult.ok(toView(row));
    }

    /**
     * 批量导入。运维从客诉单里拿到的往往是一批号码，逐个建太慢；
     * 这个接口对已存在的条目做"跳过"而不是报错，保证半途失败也能继续。
     */
    @PostMapping("/import")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> importBatch(@RequestBody ImportRequest request) {
        if (request.getTargets() == null || request.getTargets().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "targets 不能为空");
        }
        BlacklistScope scope = parseScope(request.getScopeType());
        ListType type = parseListType(request.getListType());
        String scopeValue = resolveScopeValue(scope, request.getScopeValue());
        LocalDateTime expireAt = resolveExpireAt(request.getExpireDays());

        Set<String> unique = new LinkedHashSet<>();
        for (String line : request.getTargets()) {
            if (line != null && !line.isBlank()) {
                unique.add(line.trim());
            }
        }

        List<String> invalid = new ArrayList<>();
        int created = 0;
        int skipped = 0;
        for (String target : unique) {
            if (!isValidTarget(type, target)) {
                invalid.add(target);
                continue;
            }
            Long exists = blacklistMapper.selectCount(new LambdaQueryWrapper<Blacklist>()
                    .eq(Blacklist::getScopeType, scope.name())
                    .eq(Blacklist::getScopeValue, scopeValue)
                    .eq(Blacklist::getListType, type.name())
                    .eq(Blacklist::getTargetValue, target)
                    .eq(Blacklist::getStatus, 1));
            if (exists != null && exists > 0) {
                skipped++;
                continue;
            }
            Blacklist row = new Blacklist();
            row.setScopeType(scope.name());
            row.setScopeValue(scopeValue);
            row.setListType(type.name());
            row.setTargetValue(target);
            row.setReason(request.getReason());
            row.setSource("MANUAL");
            row.setExpireAt(expireAt);
            row.setStatus(1);
            row.setCreatedBy(AdminContext.currentUsername());
            blacklistMapper.insert(row);
            created++;
        }

        blacklistGuard.evict(scope.name(), scopeValue);
        evictBus.publish("blacklist", scope.name() + ":" + scopeValue);
        auditService.record("BLACKLIST", "IMPORT", scope + "/" + scopeValue,
                "created=" + created + ", skipped=" + skipped + ", invalid=" + invalid.size());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("skipped", skipped);
        result.put("invalid", invalid);
        return ApiResult.ok(result);
    }

    @PutMapping("/{id}")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> update(@PathVariable Long id, @RequestBody BlacklistRequest request) {
        Blacklist row = requireRow(id);
        if (request.getReason() != null) {
            row.setReason(request.getReason());
        }
        if (request.getExpireAt() != null) {
            row.setExpireAt(request.getExpireAt());
        }
        if (request.getExpireDays() != null) {
            row.setExpireAt(request.getExpireDays() <= 0 ? null
                    : LocalDateTime.now().plusDays(request.getExpireDays()));
        }
        if (request.getStatus() != null) {
            row.setStatus(request.getStatus());
        }
        blacklistMapper.updateById(row);
        blacklistGuard.evict(row.getScopeType(), row.getScopeValue());
        evictBus.publish("blacklist", row.getScopeType() + ":" + row.getScopeValue());
        auditService.record("BLACKLIST", "UPDATE", String.valueOf(id), request);
        return ApiResult.ok(toView(row));
    }

    @DeleteMapping("/{id}")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Void> delete(@PathVariable Long id) {
        Blacklist row = requireRow(id);
        blacklistMapper.deleteById(id);
        blacklistGuard.evict(row.getScopeType(), row.getScopeValue());
        evictBus.publish("blacklist", row.getScopeType() + ":" + row.getScopeValue());
        auditService.record("BLACKLIST", "DELETE", String.valueOf(id),
                row.getScopeType() + "/" + row.getScopeValue() + "/" + row.getTargetValue());
        return ApiResult.ok(null);
    }

    /** 命中测试：调整黑名单后先自测，避免误伤正常用户 */
    @GetMapping("/check")
    public ApiResult<Map<String, Object>> check(@RequestParam String receiveValue,
                                                @RequestParam(required = false) String appKey,
                                                @RequestParam(required = false) String sceneCode,
                                                @RequestParam(required = false) String clientIp) {
        String hit = blacklistGuard.check(appKey, sceneCode, receiveValue, clientIp);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("receiveMasked", SensitiveMasker.maskAll(receiveValue));
        result.put("blocked", hit != null);
        result.put("hitReason", hit);
        return ApiResult.ok(result);
    }

    /* ------------------------------------------------------------------ */

    private Blacklist requireRow(Long id) {
        Blacklist row = blacklistMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "黑名单条目不存在: " + id);
        }
        return row;
    }

    private BlacklistScope parseScope(String value) {
        try {
            return value == null ? BlacklistScope.GLOBAL
                    : BlacklistScope.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "scopeType 只能是 GLOBAL / APP / SCENE");
        }
    }

    private ListType parseListType(String value) {
        try {
            return value == null ? ListType.RECEIVER : ListType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "listType 只能是 RECEIVER / IP");
        }
    }

    /**
     * GLOBAL 的 scopeValue 固定为 *：约定优于配置，避免出现 GLOBAL/"" 和 GLOBAL/* 两套数据。
     */
    private String resolveScopeValue(BlacklistScope scope, String scopeValue) {
        if (scope == BlacklistScope.GLOBAL) {
            return "*";
        }
        if (scopeValue == null || scopeValue.isBlank()) {
            throw new BizException(ErrorCode.PARAM_MISSING,
                    scope == BlacklistScope.APP ? "APP 级必须提供 scopeValue=appKey"
                            : "SCENE 级必须提供 scopeValue=sceneCode");
        }
        if (scope == BlacklistScope.SCENE
                && sceneMapper.selectCount(new LambdaQueryWrapper<Scene>()
                .eq(Scene::getSceneCode, scopeValue)) == 0) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "场景不存在: " + scopeValue);
        }
        return scopeValue.trim();
    }

    private void validateTarget(ListType type, String target) {
        if (!isValidTarget(type, target)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    type == ListType.IP ? "IP 格式非法: " + target : "接收人格式非法: " + target);
        }
    }

    private boolean isValidTarget(ListType type, String target) {
        if (type == ListType.IP) {
            return target.matches("^(\\d{1,3}\\.){3}\\d{1,3}(/\\d{1,2})?$")
                    || target.matches("^(?i)(RECEIVER|MOBILE|EMAIL|OPENID|USER_ID)$");
        }
        // RECEIVER 允许手机/邮箱/openid/内部 ID 四种格式之一
        return target.matches("^(\\+?86)?1[3-9]\\d{9}$")
                || target.matches("^\\+[1-9]\\d{7,14}$")
                || target.matches("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
                || target.matches("^[A-Za-z0-9_-]{16,64}$")
                || target.matches("^[A-Za-z0-9_.@-]{1,64}$");
    }

    private LocalDateTime resolveExpireAt(BlacklistRequest request) {
        if (request.getExpireAt() != null) {
            return request.getExpireAt();
        }
        return resolveExpireAt(request.getExpireDays());
    }

    private LocalDateTime resolveExpireAt(Integer expireDays) {
        if (expireDays == null) {
            return null; // 永久
        }
        return expireDays <= 0 ? null : LocalDateTime.now().plusDays(expireDays);
    }

    private Map<String, Object> toView(Blacklist row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("scopeType", row.getScopeType());
        view.put("scopeValue", row.getScopeValue());
        view.put("listType", row.getListType());
        view.put("targetMasked", SensitiveMasker.maskAll(row.getTargetValue()));
        view.put("reason", row.getReason());
        view.put("source", row.getSource());
        view.put("expireAt", row.getExpireAt());
        view.put("status", row.getStatus());
        view.put("effective", row.isEffective());
        view.put("createdBy", row.getCreatedBy());
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    @Data
    public static class BlacklistRequest {
        private String scopeType;
        private String scopeValue;
        private String listType;
        private String targetValue;
        private String reason;
        private Integer expireDays;
        private LocalDateTime expireAt;
        private Integer status;
    }

    @Data
    public static class ImportRequest {
        private String scopeType;
        private String scopeValue;
        private String listType;
        private List<String> targets;
        private String reason;
        private Integer expireDays;
    }
}
