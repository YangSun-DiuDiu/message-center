package com.enterprise.messagecenter.core.route;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.domain.entity.SceneChannel;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.ReceiveType;
import com.enterprise.messagecenter.domain.mapper.SceneChannelMapper;
import com.enterprise.messagecenter.infrastructure.cache.CacheEvictBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 场景路由：sceneCode → 渠道实例。
 *
 * <p>坚持「单场景单主渠道」：按 priority 升序取第一个「实例启用 + 渠道类型支持该接收人类型」的绑定。
 * 只有当主渠道不支持接收人类型时才会顺延到备用渠道——这不是失败回退，而是能力匹配，
 * 因为业务方传的手机号本来就走不了微信。
 */
@Component
public class SceneRouter {

    private static final Logger log = LoggerFactory.getLogger(SceneRouter.class);

    private final SceneChannelMapper sceneChannelMapper;
    private final ChannelInstanceResolver instanceResolver;
    private final Cache<String, List<ChannelBinding>> cache;

    public SceneRouter(SceneChannelMapper sceneChannelMapper,
                       ChannelInstanceResolver instanceResolver,
                       CacheEvictBus evictBus) {
        this.sceneChannelMapper = sceneChannelMapper;
        this.instanceResolver = instanceResolver;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(60))
                .maximumSize(2000)
                .build();
        evictBus.register((type, key) -> {
            if ("scene".equals(type) || "channel".equals(type)) {
                cache.invalidateAll();
            }
        });
    }

    public ChannelBinding resolvePrimary(String sceneCode, ReceiveType receiveType) {
        List<ChannelBinding> bindings = resolveAll(sceneCode);
        if (bindings.isEmpty()) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                    "场景 [" + sceneCode + "] 未绑定任何可用渠道实例");
        }
        for (ChannelBinding binding : bindings) {
            if (binding.getChannelType().supports(receiveType)) {
                if (!binding.isPrimary()) {
                    log.warn("primary channel does not support receiveType={}, fallback to {} for scene={}",
                            receiveType, binding.getInstance().getInstanceCode(), sceneCode);
                }
                return binding;
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "场景 [" + sceneCode + "] 的所有渠道均不支持接收人类型 " + receiveType);
    }

    public List<ChannelBinding> resolveAll(String sceneCode) {
        return cache.get(sceneCode, this::loadBindings);
    }

    private List<ChannelBinding> loadBindings(String sceneCode) {
        List<SceneChannel> bindings = sceneChannelMapper.selectList(
                new LambdaQueryWrapper<SceneChannel>()
                        .eq(SceneChannel::getSceneCode, sceneCode)
                        .eq(SceneChannel::getStatus, 1)
                        .orderByAsc(SceneChannel::getPriority));
        List<ChannelBinding> result = new ArrayList<>();
        for (SceneChannel binding : bindings) {
            instanceResolver.get(binding.getChannelInstanceCode()).ifPresent(instance -> {
                ChannelType type = ChannelType.of(instance.getChannelType());
                if (type == null) {
                    log.error("channel instance {} has unknown channelType={}",
                            instance.getInstanceCode(), instance.getChannelType());
                    return;
                }
                if (!instance.isEnabled()) {
                    log.warn("channel instance {} is disabled, skip binding for scene {}",
                            instance.getInstanceCode(), sceneCode);
                    return;
                }
                result.add(new ChannelBinding(binding, instance, type));
            });
        }
        return result;
    }

    public void evictAll() {
        cache.invalidateAll();
    }
}
