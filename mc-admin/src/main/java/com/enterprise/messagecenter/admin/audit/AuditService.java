package com.enterprise.messagecenter.admin.audit;

import com.enterprise.messagecenter.admin.security.AdminContext;
import com.enterprise.messagecenter.common.JsonUtils;
import com.enterprise.messagecenter.domain.entity.AuditLog;
import com.enterprise.messagecenter.domain.mapper.AuditLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 管理操作审计。
 * <p>t_audit_log 只允许 INSERT，数据库账号不授予 UPDATE/DELETE，
 * 保证审计记录不可篡改。
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogMapper auditLogMapper;

    public AuditService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    public void record(String module, String action, String targetId, Object detail) {
        record(module, action, targetId, detail, true, null);
    }

    public void record(String module, String action, String targetId, Object detail,
                       boolean success, String errorMsg) {
        try {
            AdminContext context = AdminContext.current();
            AuditLog entry = new AuditLog();
            entry.setModule(module);
            entry.setAction(action);
            entry.setTargetId(targetId);
            entry.setDetailJson(detail == null ? null : JsonUtils.toJson(detail));
            entry.setOperator(context == null ? "system" : context.getUsername());
            entry.setOperatorIp(context == null ? null : context.getClientIp());
            entry.setSuccess(success ? 1 : 0);
            entry.setErrorMsg(errorMsg);
            auditLogMapper.insert(entry);
        } catch (Exception e) {
            // 审计失败不能阻断业务，但必须留下日志痕迹
            log.error("write audit log failed, module={}, action={}, target={}",
                    module, action, targetId, e);
        }
    }
}
