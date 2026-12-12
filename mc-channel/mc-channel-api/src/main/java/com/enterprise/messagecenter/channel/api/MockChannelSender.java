package com.enterprise.messagecenter.channel.api;

/**
 * MOCK 渠道标记接口。
 * <p>core 通过 {@code instanceof MockChannelSender} 识别它，从而在完全不依赖
 * mc-channel-impl 的前提下完成「MOCK 与真实渠道」的分流。
 * <p>这是 SPI 分层的关键：新增渠道只需要改渠道模块，core 不需要 import 任何实现类。
 */
public interface MockChannelSender extends MessageChannelSender {
}
