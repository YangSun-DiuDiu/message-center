package com.enterprise.messagecenter.core.route;

import com.enterprise.messagecenter.domain.entity.ChannelInstance;
import com.enterprise.messagecenter.domain.entity.SceneChannel;
import com.enterprise.messagecenter.domain.enums.ChannelType;

/**
 * 场景渠道绑定视图：绑定关系 + 实例 + 渠道类型。
 */
public class ChannelBinding {

    private final SceneChannel binding;
    private final ChannelInstance instance;
    private final ChannelType channelType;

    public ChannelBinding(SceneChannel binding, ChannelInstance instance, ChannelType channelType) {
        this.binding = binding;
        this.instance = instance;
        this.channelType = channelType;
    }

    public SceneChannel getBinding() {
        return binding;
    }

    public ChannelInstance getInstance() {
        return instance;
    }

    public ChannelType getChannelType() {
        return channelType;
    }

    public boolean isPrimary() {
        return binding.isPrimary();
    }
}
