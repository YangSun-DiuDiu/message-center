package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.messagecenter.admin.audit.AuditService;
import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.admin.security.JwtService;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.domain.entity.AdminUser;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.mapper.AdminUserMapper;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 管理端登录。
 * <p>连续失败 5 次锁定 15 分钟，防止暴力破解。
 */
@RestController
@RequestMapping("/admin/v1/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final String FAIL_KEY_PREFIX = "mc:admin:login:fail:";

    private final AdminUserMapper adminUserMapper;
    private final JwtService jwtService;
    private final StringRedisTemplate redis;
    private final MessageCenterProperties properties;
    private final AuditService auditService;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public AuthController(AdminUserMapper adminUserMapper, JwtService jwtService,
                          StringRedisTemplate redis, MessageCenterProperties properties,
                          AuditService auditService) {
        this.adminUserMapper = adminUserMapper;
        this.jwtService = jwtService;
        this.redis = redis;
        this.properties = properties;
        this.auditService = auditService;
    }

    @PostMapping("/login")
    public ApiResult<LoginResponse> login(@RequestBody LoginRequest request,
                                          HttpServletRequest httpRequest) {
        if (request.getUsername() == null || request.getPassword() == null) {
            throw new BizException(ErrorCode.PARAM_MISSING, "用户名和密码不能为空");
        }
        String failKey = FAIL_KEY_PREFIX + request.getUsername();
        String failCount = redis.opsForValue().get(failKey);
        if (failCount != null && Integer.parseInt(failCount) >= properties.getAdmin().getLoginFailLimit()) {
            throw new BizException(ErrorCode.ADMIN_FORBIDDEN,
                    "登录失败次数过多，请 " + properties.getAdmin().getLoginLockMinutes() + " 分钟后再试");
        }

        AdminUser user = adminUserMapper.selectOne(new LambdaQueryWrapper<AdminUser>()
                .eq(AdminUser::getUsername, request.getUsername())
                .last("LIMIT 1"));

        boolean passwordOk = user != null && user.getPasswordHash() != null
                && encoder.matches(request.getPassword(), user.getPasswordHash());
        if (!passwordOk || !user.isEnabled()) {
            Long count = redis.opsForValue().increment(failKey);
            if (count != null && count == 1L) {
                redis.expire(failKey, Duration.ofMinutes(properties.getAdmin().getLoginLockMinutes()));
            }
            auditService.record("ADMIN", "LOGIN", request.getUsername(), null, false, "用户名或密码错误");
            log.warn("admin login failed, username={}, ip={}",
                    request.getUsername(), httpRequest.getRemoteAddr());
            throw new BizException(ErrorCode.SIGNATURE_MISMATCH, "用户名或密码错误");
        }

        redis.delete(failKey);
        adminUserMapper.update(null, new LambdaUpdateWrapper<AdminUser>()
                .eq(AdminUser::getId, user.getId())
                .set(AdminUser::getLastLoginAt, LocalDateTime.now()));

        String token = jwtService.issue(user);
        auditService.record("ADMIN", "LOGIN", user.getUsername(), null);

        LoginResponse response = new LoginResponse();
        response.setToken(token);
        response.setExpiresIn(properties.getAdmin().getTokenTtlHours() * 3600);
        response.setUsername(user.getUsername());
        response.setDisplayName(user.getDisplayName());
        response.setRole(user.getRole());
        return ApiResult.ok(response);
    }

    /** 当前登录人信息，供管理台初始化权限 */
    @org.springframework.web.bind.annotation.GetMapping("/me")
    public ApiResult<LoginResponse> me() {
        AdminContext context = AdminContext.current();
        LoginResponse response = new LoginResponse();
        response.setUsername(context.getUsername());
        response.setRole(context.getRole() == null ? null : context.getRole().name());
        return ApiResult.ok(response);
    }

    /**
     * 修改自己的密码。
     * <p>必须校验原密码：否则拿到 token 的人（比如借用的浏览器）可以静默改密并长期占用账号。
     */
    @PostMapping("/change-password")
    public ApiResult<Void> changePassword(@RequestBody ChangePasswordRequest request) {
        if (request.getOldPassword() == null || request.getNewPassword() == null) {
            throw new BizException(ErrorCode.PARAM_MISSING, "oldPassword 与 newPassword 不能为空");
        }
        if (request.getNewPassword().length() < 10) {
            throw new BizException(ErrorCode.PARAM_INVALID, "新密码长度至少 10 位");
        }
        if (request.getNewPassword().equals(request.getOldPassword())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "新密码不能与原密码相同");
        }

        String username = AdminContext.currentUsername();
        AdminUser user = adminUserMapper.selectOne(new LambdaQueryWrapper<AdminUser>()
                .eq(AdminUser::getUsername, username).last("LIMIT 1"));
        if (user == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "账号不存在: " + username);
        }
        if (!encoder.matches(request.getOldPassword(), user.getPasswordHash())) {
            auditService.record("ADMIN", "CHANGE_PASSWORD", username, null, false, "原密码错误");
            throw new BizException(ErrorCode.SIGNATURE_MISMATCH, "原密码错误");
        }

        adminUserMapper.update(null, new LambdaUpdateWrapper<AdminUser>()
                .eq(AdminUser::getId, user.getId())
                .set(AdminUser::getPasswordHash, encoder.encode(request.getNewPassword())));
        auditService.record("ADMIN", "CHANGE_PASSWORD", username, null);
        log.info("admin password changed, username={}", username);
        return ApiResult.ok(null);
    }

    public static class ChangePasswordRequest {
        private String oldPassword;
        private String newPassword;

        public String getOldPassword() {
            return oldPassword;
        }

        public void setOldPassword(String oldPassword) {
            this.oldPassword = oldPassword;
        }

        public String getNewPassword() {
            return newPassword;
        }

        public void setNewPassword(String newPassword) {
            this.newPassword = newPassword;
        }
    }

    public static class LoginRequest {
        private String username;
        private String password;

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class LoginResponse {
        private String token;
        private Integer expiresIn;
        private String username;
        private String displayName;
        private String role;

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public Integer getExpiresIn() {
            return expiresIn;
        }

        public void setExpiresIn(Integer expiresIn) {
            this.expiresIn = expiresIn;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }
    }
}
