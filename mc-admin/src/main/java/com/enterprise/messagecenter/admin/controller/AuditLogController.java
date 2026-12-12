package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.common.PageResult;
import com.enterprise.messagecenter.domain.entity.AuditLog;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.mapper.AuditLogMapper;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理操作审计查询（只读，无删除接口）。
 */
@RestController
@RequestMapping("/admin/v1/audit-logs")
@RequireRole(AdminRole.VIEWER)
public class AuditLogController {

    private final AuditLogMapper auditLogMapper;

    public AuditLogController(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    @GetMapping
    public ApiResult<PageResult<AuditLog>> list(
            @RequestParam(required = false) String module,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) Integer success,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<>();
        if (module != null && !module.isBlank()) {
            wrapper.eq(AuditLog::getModule, module.toUpperCase());
        }
        if (action != null && !action.isBlank()) {
            wrapper.eq(AuditLog::getAction, action.toUpperCase());
        }
        if (targetId != null && !targetId.isBlank()) {
            wrapper.like(AuditLog::getTargetId, targetId);
        }
        if (operator != null && !operator.isBlank()) {
            wrapper.eq(AuditLog::getOperator, operator);
        }
        if (success != null) {
            wrapper.eq(AuditLog::getSuccess, success);
        }
        LocalDate from = startDate == null ? LocalDate.now().minusDays(7) : startDate;
        LocalDate to = endDate == null ? LocalDate.now() : endDate;
        wrapper.ge(AuditLog::getCreatedAt, from.atStartOfDay())
                .le(AuditLog::getCreatedAt, to.plusDays(1).atStartOfDay().minusNanos(1));
        wrapper.orderByDesc(AuditLog::getId);

        IPage<AuditLog> result = auditLogMapper.selectPage(Page.of(page, Math.min(size, 200)), wrapper);
        return ApiResult.ok(PageResult.of(result.getRecords(), result.getTotal(), page, size));
    }

    /** 某个对象（如某 appKey）的全生命周期操作轨迹 */
    @GetMapping("/target/{targetId}")
    public ApiResult<List<AuditLog>> byTarget(@PathVariable String targetId) {
        return ApiResult.ok(auditLogMapper.selectList(new LambdaQueryWrapper<AuditLog>()
                .eq(AuditLog::getTargetId, targetId)
                .orderByDesc(AuditLog::getId)
                .last("LIMIT 200")));
    }

    /** 模块与动作枚举值，供前端筛选下拉 */
    @GetMapping("/dimensions")
    public ApiResult<Map<String, Object>> dimensions() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modules", List.of("APP", "SCENE", "TEMPLATE", "CHANNEL",
                "BLACKLIST", "RATE_LIMIT", "CONFIG", "MESSAGE"));
        result.put("actions", List.of("CREATE", "UPDATE", "DELETE", "PUBLISH", "PROMOTE",
                "GRAY", "OFFLINE", "ROLLBACK", "RESET_SECRET", "BIND_CHANNEL", "GRANT_SCENE",
                "REDELIVER", "CANCEL", "MARK_SUCCESS", "CHANGE_RECEIVER", "TEST"));
        return ApiResult.ok(result);
    }
}
