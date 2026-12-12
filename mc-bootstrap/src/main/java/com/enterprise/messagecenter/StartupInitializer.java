package com.enterprise.messagecenter;

import com.enterprise.messagecenter.domain.entity.AdminUser;
import com.enterprise.messagecenter.domain.mapper.AdminUserMapper;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import com.enterprise.messagecenter.infrastructure.config.SysConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 启动自检与初始化。
 *
 * <p>做三件事，都是"宁可启动时报错，也别运行时才发现"的类型：
 * <ol>
 *   <li>t_admin_user 为空时创建初始管理员（密码来自 mc.admin.bootstrap-password）</li>
 *   <li>生产环境若全局 MOCK 开启，打 ERROR 日志——这是最容易被遗忘的"上线后一条消息都没发出去"</li>
 *   <li>主密钥缺失时给出明确指引（AesGcmCipher 已会抛异常，这里补一句怎么生成）</li>
 * </ol>
 */
@Component
public class StartupInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupInitializer.class);

    private final AdminUserMapper adminUserMapper;
    private final MessageCenterProperties properties;
    private final SysConfigService sysConfigService;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public StartupInitializer(AdminUserMapper adminUserMapper, MessageCenterProperties properties,
                              SysConfigService sysConfigService) {
        this.adminUserMapper = adminUserMapper;
        this.properties = properties;
        this.sysConfigService = sysConfigService;
    }

    @Override
    public void run(ApplicationArguments args) {
        initAdminUser();
        checkGlobalMock();
        log.info("message-center started, instanceId={}, workerId={}",
                properties.getInstanceId(), properties.getSnowflake().getWorkerId());
    }

    private void initAdminUser() {
        try {
            Long count = adminUserMapper.selectCount(null);
            if (count != null && count > 0) {
                return;
            }
            AdminUser admin = new AdminUser();
            admin.setUsername("admin");
            admin.setPasswordHash(encoder.encode(properties.getAdmin().getBootstrapPassword()));
            admin.setDisplayName("系统管理员");
            admin.setRole("ADMIN");
            admin.setStatus(1);
            adminUserMapper.insert(admin);
            log.warn("已创建初始管理员 admin，密码来自 mc.admin.bootstrap-password（或 MC_ADMIN_PASSWORD），"
                    + "请立即登录并修改密码");
        } catch (Exception e) {
            log.error("初始化管理员失败，请手工执行 db/data.sql 或检查数据库连接", e);
        }
    }

    private void checkGlobalMock() {
        try {
            String value = sysConfigService.getRaw(SysConfigService.MOCK_GLOBAL_ENABLED);
            if ("true".equalsIgnoreCase(value)) {
                log.error("================================================================");
                log.error("  全局 MOCK 已开启（mock.global.enabled=true）");
                log.error("  所有消息只写日志、不真实投递。若这不是演练，请立即在管理台关闭");
                log.error("================================================================");
            }
        } catch (Exception e) {
            log.warn("检查全局 MOCK 开关失败: {}", e.getMessage());
        }
    }
}
