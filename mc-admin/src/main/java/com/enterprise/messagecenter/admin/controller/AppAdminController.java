package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.auth.CredentialCache;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.common.SensitiveMasker;
import com.enterprise.messagecenter.domain.entity.App;
import com.enterprise.messagecenter.domain.entity.AppScene;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.mapper.AppMapper;
import com.enterprise.messagecenter.domain.mapper.AppSceneMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.enterprise.messagecenter.infrastructure.crypto.AesGcmCipher;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 接入方管理。
 * <p>密钥只在创建与重置时返回一次明文，之后任何接口都不返回——防止密钥通过管理台泄露。
 */
@RestController
@RequestMapping("/admin/v1/apps")
@RequireRole(AdminRole.VIEWER)
public class AppAdminController {

    private final AppMapper appMapper;
    private final AppSceneMapper appSceneMapper;
    private final AesGcmCipher cipher;
    private final CacheEvictBus evictBus;
    private final CredentialCache credentialCache;
    private final AuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();

    public AppAdminController(AppMapper appMapper, AppSceneMapper appSceneMapper,
                              AesGcmCipher cipher, CacheEvictBus evictBus,
                              CredentialCache credentialCache, AuditService auditService) {
        this.appMapper = appMapper;
        this.appSceneMapper = appSceneMapper;
        this.cipher = cipher;
        this.evictBus = evictBus;
        this.credentialCache = credentialCache;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResult<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<App> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.and(w -> w.like(App::getAppKey, keyword).or().like(App::getAppName, keyword));
        }
        if (status != null) {
            wrapper.eq(App::getStatus, status);
        }
        wrapper.orderByDesc(App::getId);
        IPage<App> result = appMapper.selectPage(Page.of(page, Math.min(size, 100)), wrapper);
        List<Map<String, Object>> records = result.getRecords().stream().map(this::toView).toList();
        return ApiResult.ok(PageResult.of(records, result.getTotal(), page, size));
    }

    @GetMapping("/{appKey}")
    public ApiResult<Map<String, Object>> detail(@PathVariable String appKey) {
        return ApiResult.ok(toView(requireApp(appKey)));
    }

    @PostMapping
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> create(@RequestBody AppCreateRequest request) {
        if (request.getAppKey() == null || !request.getAppKey().matches("^[a-z0-9][a-z0-9-]{2,63}$")) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "appKey 需匹配 ^[a-z0-9][a-z0-9-]{2,63}$");
        }
        if (appMapper.selectCount(new LambdaQueryWrapper<App>().eq(App::getAppKey, request.getAppKey())) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "appKey 已存在: " + request.getAppKey());
        }

        String plainSecret = generateSecret();
        App app = new App();
        app.setAppKey(request.getAppKey());
        app.setAppSecretCipher(cipher.encrypt(plainSecret));
        app.setAppName(request.getAppName() == null ? request.getAppKey() : request.getAppName());
        app.setStatus(1);
        app.setIpWhitelist(request.getIpWhitelist());
        app.setQpsLimit(request.getQpsLimit() == null ? 50 : request.getQpsLimit());
        app.setMockEnabled(Boolean.TRUE.equals(request.getMockEnabled()) ? 1 : 0);
        app.setForceSendEnabled(Boolean.TRUE.equals(request.getForceSendEnabled()) ? 1 : 0);
        app.setRecordRejectLog(1);
        app.setContact(request.getContact());
        app.setRemark(request.getRemark());
        app.setCreatedBy("admin");
        try {
            appMapper.insert(app);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 逻辑删除后 selectCount 不再命中该行，但 uk_app_key 仍然占用。
            // appKey 是外部契约的一部分，不允许复用（复用会让历史消息归属错乱）。
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "appKey 已被占用（可能属于已删除的接入方），appKey 不可复用: " + request.getAppKey());
        }

        credentialCache.evict(request.getAppKey());
        evictBus.publish("app", request.getAppKey());
        auditService.record("APP", "CREATE", request.getAppKey(), request);

        Map<String, Object> view = toView(app);
        // 明文密钥仅此一次返回
        view.put("appSecret", plainSecret);
        view.put("notice", "请立即保存 accessSecret，关闭后无法再次查看");
        return ApiResult.ok(view);
    }

    @PutMapping("/{appKey}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> update(@PathVariable String appKey,
                                                 @RequestBody AppUpdateRequest request) {
        App app = requireApp(appKey);
        if (request.getAppName() != null) {
            app.setAppName(request.getAppName());
        }
        if (request.getStatus() != null) {
            app.setStatus(request.getStatus());
        }
        if (request.getIpWhitelist() != null) {
            app.setIpWhitelist(request.getIpWhitelist());
        }
        if (request.getQpsLimit() != null) {
            app.setQpsLimit(request.getQpsLimit());
        }
        if (request.getMockEnabled() != null) {
            app.setMockEnabled(request.getMockEnabled() ? 1 : 0);
        }
        if (request.getForceSendEnabled() != null) {
            app.setForceSendEnabled(request.getForceSendEnabled() ? 1 : 0);
        }
        if (request.getContact() != null) {
            app.setContact(request.getContact());
        }
        if (request.getRemark() != null) {
            app.setRemark(request.getRemark());
        }
        app.setUpdatedBy("admin");
        appMapper.updateById(app);

        credentialCache.evict(appKey);
        evictBus.publish("app", appKey);
        auditService.record("APP", "UPDATE", appKey, request);
        return ApiResult.ok(toView(app));
    }

    /**
     * 重置密钥：旧密钥进入 7 天过渡期，期间新旧均可验签，避免接入方来不及更新导致业务中断。
     */
    @PostMapping("/{appKey}/reset-secret")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Map<String, Object>> resetSecret(@PathVariable String appKey) {
        App app = requireApp(appKey);
        String newSecret = generateSecret();

        app.setAppSecretPrevCipher(app.getAppSecretCipher());
        app.setAppSecretCipher(cipher.encrypt(newSecret));
        app.setSecretRotateAt(LocalDateTime.now().plusDays(7));
        app.setUpdatedBy("admin");
        appMapper.updateById(app);

        credentialCache.evict(appKey);
        evictBus.publish("app", appKey);
        auditService.record("APP", "RESET_SECRET", appKey, null);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("appKey", appKey);
        view.put("appSecret", newSecret);
        view.put("previousSecretExpireAt", app.getSecretRotateAt());
        view.put("notice", "旧密钥将在 7 天后失效，请尽快更新接入方配置");
        return ApiResult.ok(view);
    }

    @DeleteMapping("/{appKey}")
    @RequireRole(AdminRole.ADMIN)
    public ApiResult<Void> delete(@PathVariable String appKey) {
        App app = requireApp(appKey);
        appMapper.deleteById(app.getId());
        appSceneMapper.delete(new LambdaQueryWrapper<AppScene>().eq(AppScene::getAppKey, appKey));
        credentialCache.evict(appKey);
        evictBus.publish("app", appKey);
        auditService.record("APP", "DELETE", appKey, null);
        return ApiResult.ok(null);
    }

    @GetMapping("/{appKey}/scenes")
    public ApiResult<List<Map<String, Object>>> listScenes(@PathVariable String appKey) {
        requireApp(appKey);
        List<AppScene> rows = appSceneMapper.selectList(
                new LambdaQueryWrapper<AppScene>().eq(AppScene::getAppKey, appKey));
        return ApiResult.ok(rows.stream().map(row -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("sceneCode", row.getSceneCode());
            view.put("status", row.getStatus());
            view.put("remark", row.getRemark());
            view.put("createdAt", row.getCreatedAt());
            return view;
        }).toList());
    }

    @PostMapping("/{appKey}/scenes")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Map<String, Object>> grantScenes(@PathVariable String appKey,
                                                      @RequestBody SceneGrantRequest request) {
        requireApp(appKey);
        if (request.getSceneCodes() == null || request.getSceneCodes().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_MISSING, "sceneCodes 不能为空");
        }
        int granted = 0;
        for (String sceneCode : request.getSceneCodes()) {
            AppScene existing = appSceneMapper.selectOne(new LambdaQueryWrapper<AppScene>()
                    .eq(AppScene::getAppKey, appKey)
                    .eq(AppScene::getSceneCode, sceneCode)
                    .last("LIMIT 1"));
            if (existing == null) {
                AppScene row = new AppScene();
                row.setAppKey(appKey);
                row.setSceneCode(sceneCode);
                row.setStatus(1);
                row.setRemark(request.getRemark());
                row.setCreatedBy("admin");
                appSceneMapper.insert(row);
                granted++;
            } else if (existing.getStatus() == 0) {
                existing.setStatus(1);
                appSceneMapper.updateById(existing);
                granted++;
            }
        }
        evictBus.publish("scene", "*");
        auditService.record("APP", "GRANT_SCENE", appKey, request.getSceneCodes());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("appKey", appKey);
        result.put("granted", granted);
        return ApiResult.ok(result);
    }

    @DeleteMapping("/{appKey}/scenes/{sceneCode}")
    @RequireRole(AdminRole.OPERATOR)
    public ApiResult<Void> revokeScene(@PathVariable String appKey, @PathVariable String sceneCode) {
        requireApp(appKey);
        appSceneMapper.delete(new LambdaQueryWrapper<AppScene>()
                .eq(AppScene::getAppKey, appKey)
                .eq(AppScene::getSceneCode, sceneCode));
        evictBus.publish("scene", sceneCode);
        auditService.record("APP", "REVOKE_SCENE", appKey, sceneCode);
        return ApiResult.ok(null);
    }

    private App requireApp(String appKey) {
        App app = appMapper.selectOne(new LambdaQueryWrapper<App>()
                .eq(App::getAppKey, appKey).last("LIMIT 1"));
        if (app == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "接入方不存在: " + appKey);
        }
        return app;
    }

    private Map<String, Object> toView(App app) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("appKey", app.getAppKey());
        view.put("appName", app.getAppName());
        view.put("status", app.getStatus());
        view.put("ipWhitelist", app.getIpWhitelist());
        view.put("qpsLimit", app.getQpsLimit());
        view.put("mockEnabled", app.getMockEnabled() != null && app.getMockEnabled() == 1);
        view.put("forceSendEnabled", app.getForceSendEnabled() != null && app.getForceSendEnabled() == 1);
        view.put("contact", app.getContact());
        view.put("remark", app.getRemark());
        view.put("secretMasked", "已加密存储，不可查看");
        view.put("secretRotateAt", app.getSecretRotateAt());
        view.put("createdAt", app.getCreatedAt());
        return view;
    }

    private String generateSecret() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static class AppCreateRequest {
        private String appKey;
        private String appName;
        private String contact;
        private String ipWhitelist;
        private Integer qpsLimit;
        private String remark;
        private Boolean mockEnabled;
        private Boolean forceSendEnabled;

        public String getAppKey() {
            return appKey;
        }

        public void setAppKey(String appKey) {
            this.appKey = appKey;
        }

        public String getAppName() {
            return appName;
        }

        public void setAppName(String appName) {
            this.appName = appName;
        }

        public String getContact() {
            return contact;
        }

        public void setContact(String contact) {
            this.contact = contact;
        }

        public String getIpWhitelist() {
            return ipWhitelist;
        }

        public void setIpWhitelist(String ipWhitelist) {
            this.ipWhitelist = ipWhitelist;
        }

        public Integer getQpsLimit() {
            return qpsLimit;
        }

        public void setQpsLimit(Integer qpsLimit) {
            this.qpsLimit = qpsLimit;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }

        public Boolean getMockEnabled() {
            return mockEnabled;
        }

        public void setMockEnabled(Boolean mockEnabled) {
            this.mockEnabled = mockEnabled;
        }

        public Boolean getForceSendEnabled() {
            return forceSendEnabled;
        }

        public void setForceSendEnabled(Boolean forceSendEnabled) {
            this.forceSendEnabled = forceSendEnabled;
        }
    }

    public static class AppUpdateRequest {
        private String appName;
        private Integer status;
        private String ipWhitelist;
        private Integer qpsLimit;
        private Boolean mockEnabled;
        private Boolean forceSendEnabled;
        private String contact;
        private String remark;

        public String getAppName() {
            return appName;
        }

        public void setAppName(String appName) {
            this.appName = appName;
        }

        public Integer getStatus() {
            return status;
        }

        public void setStatus(Integer status) {
            this.status = status;
        }

        public String getIpWhitelist() {
            return ipWhitelist;
        }

        public void setIpWhitelist(String ipWhitelist) {
            this.ipWhitelist = ipWhitelist;
        }

        public Integer getQpsLimit() {
            return qpsLimit;
        }

        public void setQpsLimit(Integer qpsLimit) {
            this.qpsLimit = qpsLimit;
        }

        public Boolean getMockEnabled() {
            return mockEnabled;
        }

        public void setMockEnabled(Boolean mockEnabled) {
            this.mockEnabled = mockEnabled;
        }

        public Boolean getForceSendEnabled() {
            return forceSendEnabled;
        }

        public void setForceSendEnabled(Boolean forceSendEnabled) {
            this.forceSendEnabled = forceSendEnabled;
        }

        public String getContact() {
            return contact;
        }

        public void setContact(String contact) {
            this.contact = contact;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }
    }

    public static class SceneGrantRequest {
        private List<String> sceneCodes;
        private String remark;

        public List<String> getSceneCodes() {
            return sceneCodes;
        }

        public void setSceneCodes(List<String> sceneCodes) {
            this.sceneCodes = sceneCodes;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }
    }
}
