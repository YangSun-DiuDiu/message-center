package com.enterprise.messagecenter.channel.impl.wechat;

import com.enterprise.messagecenter.infrastructure.redis.RedisDistributedLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * access_token 获取行为单测。
 *
 * <p>核心回归点：{@link RedisDistributedLock#executeWithLock} 拿不到锁时返回 null（不阻塞），
 * 旧实现把 null 直接当成"取 token 失败"并判 AUTH_ERROR（不可重试），
 * 于是在刷新窗口内并发到达的消息全部直接进死信。这里用单测把"等锁后读缓存"的行为锁死。
 */
class WechatTokenManagerTest {

    private ValueOperations<String, String> ops;
    private RestTemplate restTemplate;
    private RedisDistributedLock lock;
    private WechatTokenManager manager;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);

        restTemplate = mock(RestTemplate.class);
        lock = mock(RedisDistributedLock.class);
        manager = new WechatTokenManager(redis, restTemplate, lock);
    }

    @Test
    @DisplayName("未抢到锁时应等对方写完缓存，而不是判失败")
    void shouldWaitForPeerInsteadOfFailing() {
        // 首次读缓存未命中；等锁期间对方实例写入成功
        when(ops.get(anyString())).thenReturn(null, "TOKEN-FROM-PEER");
        // 未抢到锁 → 返回 null，模拟 RedisDistributedLock 的非阻塞语义
        when(lock.executeWithLock(anyString(), any(Duration.class), any())).thenReturn(null);

        TokenFetch result = manager.getToken("wxapp", "secret");

        assertTrue(result.isOk(), "等锁期间对方已刷新，应直接复用其结果");
        assertEquals("TOKEN-FROM-PEER", result.token());
        // 对方已经刷新过，本方绝不能再打一次 token 接口（会白白消耗当日配额）
        verify(restTemplate, never()).getForObject(anyString(), eq(String.class));
    }

    @Test
    @DisplayName("抢到锁时刷新成功并写入缓存")
    void shouldRefreshAndCacheWhenLockAcquired() {
        when(ops.get(anyString())).thenReturn(null);
        when(lock.executeWithLock(anyString(), any(Duration.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        when(restTemplate.getForObject(anyString(), eq(String.class)))
                .thenReturn("{\"access_token\":\"TOKEN-1\",\"expires_in\":7200}");

        TokenFetch result = manager.getToken("wxapp", "secret");

        assertTrue(result.isOk());
        assertEquals("TOKEN-1", result.token());
        verify(ops).set(anyString(), eq("TOKEN-1"), any(Duration.class));
    }

    @Test
    @DisplayName("appSecret 错误判为永久失败，不给重试机会")
    void shouldClassifyInvalidAppSecretAsPermanent() {
        when(ops.get(anyString())).thenReturn(null);
        when(lock.executeWithLock(anyString(), any(Duration.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        when(restTemplate.getForObject(anyString(), eq(String.class)))
                .thenReturn("{\"errcode\":40125,\"errmsg\":\"invalid appsecret\"}");

        TokenFetch result = manager.getToken("wxapp", "wrong-secret");

        assertFalse(result.isOk());
        assertFalse(result.isTransient(), "配置错误重试一百次也一样，应判永久失败");
        assertNotNull(result.detail());
        assertTrue(result.detail().contains("40125"));
    }

    @Test
    @DisplayName("微信系统繁忙判为瞬时失败，允许重试")
    void shouldClassifySystemBusyAsTransient() {
        when(ops.get(anyString())).thenReturn(null);
        when(lock.executeWithLock(anyString(), any(Duration.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        when(restTemplate.getForObject(anyString(), eq(String.class)))
                .thenReturn("{\"errcode\":-1,\"errmsg\":\"system error\"}");

        assertTrue(manager.getToken("wxapp", "secret").isTransient());
    }

    @Test
    @DisplayName("网络异常判为瞬时失败，不能升级成死信")
    void shouldClassifyNetworkErrorAsTransient() {
        when(ops.get(anyString())).thenReturn(null);
        when(lock.executeWithLock(anyString(), any(Duration.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        when(restTemplate.getForObject(anyString(), eq(String.class)))
                .thenThrow(new ResourceAccessException("Read timed out"));

        assertTrue(manager.getToken("wxapp", "secret").isTransient());
    }

    @Test
    @DisplayName("等锁超时后返回瞬时失败，交由调度层重试")
    void shouldReturnTransientWhenWaitBudgetExhausted() {
        when(ops.get(anyString())).thenReturn(null);
        when(lock.executeWithLock(anyString(), any(Duration.class), any())).thenReturn(null);

        long begin = System.currentTimeMillis();
        TokenFetch result = manager.getToken("wxapp", "secret");
        long cost = System.currentTimeMillis() - begin;

        assertTrue(result.isTransient());
        assertFalse(result.isOk());
        // 必须有截止时间，不能无限等下去占着投递线程
        assertTrue(cost >= 2_000 && cost < 8_000, "等锁应有明确上限，实际耗时 " + cost + "ms");
    }
}
