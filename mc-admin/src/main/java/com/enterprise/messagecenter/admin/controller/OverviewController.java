package com.enterprise.messagecenter.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.admin.security.RequireRole;
import com.enterprise.messagecenter.common.ApiResult;
import com.enterprise.messagecenter.domain.entity.App;
import com.enterprise.messagecenter.domain.entity.CallbackTask;
import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.Message;
import com.enterprise.messagecenter.domain.entity.Scene;
import com.enterprise.messagecenter.domain.entity.Template;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.MessageStatus;
import com.enterprise.messagecenter.domain.enums.TemplateStatus;
import com.enterprise.messagecenter.domain.mapper.AppMapper;
import com.enterprise.messagecenter.domain.mapper.CallbackTaskMapper;
import com.enterprise.messagecenter.domain.mapper.ChannelInstanceMapper;
import com.enterprise.messagecenter.domain.mapper.MessageMapper;
import com.enterprise.messagecenter.domain.mapper.SceneMapper;
import com.enterprise.messagecenter.domain.mapper.TemplateMapper;
import com.enterprise.messagecenter.infrastructure.config.SysConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台首页概览。
 *
 * <p>首页要能在一屏内回答三个问题：配置齐了吗、消息发得出去吗、有什么在报警。
 */
@RestController
@RequestMapping("/admin/v1/overview")
@RequireRole(AdminRole.VIEWER)
public class OverviewController {

    private final AppMapper appMapper;
    private final SceneMapper sceneMapper;
    private final TemplateMapper templateMapper;
    private final ChannelInstanceMapper channelInstanceMapper;
    private final MessageMapper messageMapper;
    private final CallbackTaskMapper callbackTaskMapper;
    private final SysConfigService configService;

    public OverviewController(AppMapper appMapper, SceneMapper sceneMapper,
                              TemplateMapper templateMapper, ChannelInstanceMapper channelInstanceMapper,
                              MessageMapper messageMapper, CallbackTaskMapper callbackTaskMapper,
                              SysConfigService configService) {
        this.appMapper = appMapper;
        this.sceneMapper = sceneMapper;
        this.templateMapper = templateMapper;
        this.channelInstanceMapper = channelInstanceMapper;
        this.messageMapper = messageMapper;
        this.callbackTaskMapper = callbackTaskMapper;
        this.configService = configService;
    }

    @GetMapping
    public ApiResult<Map<String, Object>> overview() {
        Map<String, Object> result = new LinkedHashMap<>();

        /* ---------- 配置面 ---------- */
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("apps", appMapper.selectCount(new LambdaQueryWrapper<App>().eq(App::getStatus, 1)));
        config.put("scenes", sceneMapper.selectCount(new LambdaQueryWrapper<Scene>().eq(Scene::getStatus, 1)));
        config.put("activeTemplates", templateMapper.selectCount(new LambdaQueryWrapper<Template>()
                .eq(Template::getStatus, TemplateStatus.ACTIVE.name())));
        config.put("channelInstances", channelInstanceMapper.selectCount(
                new LambdaQueryWrapper<ChannelInstance>().eq(ChannelInstance::getStatus, 1)));
        config.put("mockChannelInstances", channelInstanceMapper.selectCount(
                new LambdaQueryWrapper<ChannelInstance>()
                        .eq(ChannelInstance::getStatus, 1)
                        .eq(ChannelInstance::getMockEnabled, 1)));
        config.put("globalMockEnabled", configService.getBool(SysConfigService.MOCK_GLOBAL_ENABLED, false));
        result.put("config", config);

        /* ---------- 发送面（近 24 小时） ---------- */
        LocalDateTime from = LocalDateTime.now().minusHours(24);
        Map<String, Object> send = new LinkedHashMap<>();
        long total = 0;
        for (Map<String, Object> row : messageMapper.countByStatus(from)) {
            Object status = row.get("status");
            Object cnt = row.get("cnt");
            long value = cnt == null ? 0 : ((Number) cnt).longValue();
            send.put(status == null ? "UNKNOWN" : String.valueOf(status), value);
            total += value;
        }
        send.put("total", total);
        long success = getLong(send, MessageStatus.SUCCESS.name());
        long failed = getLong(send, MessageStatus.FAILED.name())
                + getLong(send, MessageStatus.FAILED_RETRYABLE.name())
                + getLong(send, MessageStatus.DEAD_LETTER.name());
        send.put("successRate", total == 0 ? null : Math.round(success * 10000.0 / total) / 100.0);
        result.put("send24h", send);

        /* ---------- 待处理面 ---------- */
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("deadLetters", messageMapper.selectCount(new LambdaQueryWrapper<Message>()
                .eq(Message::getStatus, MessageStatus.DEAD_LETTER.name())
                .ge(Message::getCreatedAt, from)));
        pending.put("callbackPending", callbackTaskMapper.selectCount(new LambdaQueryWrapper<CallbackTask>()
                .in(CallbackTask::getStatus, 0, 2)));
        result.put("pending", pending);

        /* ---------- 渠道健康 ---------- */
        List<Map<String, Object>> channels = new ArrayList<>();
        for (ChannelType type : ChannelType.values()) {
            long instances = channelInstanceMapper.selectCount(new LambdaQueryWrapper<ChannelInstance>()
                    .eq(ChannelInstance::getChannelType, type.name())
                    .eq(ChannelInstance::getStatus, 1));
            long activeTemplates = templateMapper.selectCount(new LambdaQueryWrapper<Template>()
                    .eq(Template::getChannelType, type.name())
                    .eq(Template::getStatus, TemplateStatus.ACTIVE.name()));
            Map<String, Object> channel = new LinkedHashMap<>();
            channel.put("channelType", type.name());
            channel.put("displayName", type.getDescription());
            channel.put("reliability", type.getReliability().name());
            channel.put("enabledInstances", instances);
            channel.put("activeTemplates", activeTemplates);
            channel.put("ready", instances > 0 && activeTemplates > 0);
            channels.add(channel);
        }
        result.put("channels", channels);
        return ApiResult.ok(result);
    }

    private long getLong(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
