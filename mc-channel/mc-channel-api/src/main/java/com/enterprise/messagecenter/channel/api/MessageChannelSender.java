package com.enterprise.messagecenter.channel.api;

import com.enterprise.messagecenter.domain.enums.ChannelType;
import com.enterprise.messagecenter.domain.enums.ReceiveType;

/**
 * 渠道 SPI。
 *
 * <p>新增一个渠道 = 实现本接口 + 注册为 Spring Bean，不需要改调度核心。这是
 * "平台应支持后续扩展渠道"的物理保障。
 *
 * <p><b>硬约束</b>：{@link #send(SendContext)} 内部禁止抛出异常。所有异常必须在实现内
 * 捕获并归类为 {@link SendResult#isRetryable()}。失败分类的责任交给最了解渠道语义的这一层，
 * 调度层因此永远不需要 try-catch 判断异常类型。
 */
public interface MessageChannelSender {

    /** 声明支持的渠道类型 */
    ChannelType type();

    /** 单次投递。失败也返回 SendResult，不抛异常。 */
    SendResult send(SendContext context);

    /** 渠道能力：是否支持该接收人类型 */
    default boolean supports(ReceiveType receiveType) {
        return type().supports(receiveType);
    }
}
