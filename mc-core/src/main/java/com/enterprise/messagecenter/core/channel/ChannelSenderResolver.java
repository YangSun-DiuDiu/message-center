package com.enterprise.messagecenter.core.channel;

import com.enterprise.messagecenter.channel.api.MessageChannelSender;
import com.enterprise.messagecenter.channel.api.MockChannelSender;
import com.enterprise.messagecenter.domain.enums.ChannelType;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道实现解析。
 * <p>注入所有 {@link MessageChannelSender} Bean，按 ChannelType 索引；MOCK 通过标记接口识别。
 * <p>core 只依赖 mc-channel-api，不 import 任何具体渠道实现——新增渠道不需要改本模块。
 */
@Component
public class ChannelSenderResolver {

    private final Map<ChannelType, MessageChannelSender> senders = new EnumMap<>(ChannelType.class);
    private MessageChannelSender mockSender;

    public ChannelSenderResolver(List<MessageChannelSender> allSenders) {
        for (MessageChannelSender sender : allSenders) {
            if (sender instanceof MockChannelSender) {
                this.mockSender = sender;
                continue;
            }
            if (sender.type() != null) {
                senders.put(sender.type(), sender);
            }
        }
    }

    public MessageChannelSender resolve(ChannelType type, boolean mock) {
        if (mock) {
            if (mockSender == null) {
                throw new IllegalStateException("MOCK 已开启但未注册 MockChannelSender 实现");
            }
            return mockSender;
        }
        MessageChannelSender sender = senders.get(type);
        if (sender == null) {
            throw new IllegalStateException("渠道 [" + type + "] 未实现，请检查 mc-channel-impl 是否引入");
        }
        return sender;
    }

    public boolean isImplemented(ChannelType type) {
        return senders.containsKey(type);
    }
}
