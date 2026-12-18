package top.mddata.base.event.redis;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import top.mddata.base.cache.repository.CacheOps;
import top.mddata.base.event.core.consume.EventConsumeGuard;
import top.mddata.base.event.core.consume.EventConsumeOutcome;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.model.cache.CacheKey;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

/**
 * Redis 消费防重守卫单元测试：只 mock {@link CacheOps}，验证三态判定、
 * key 前缀、TTL、标记顺序与异常向上传播。
 */
class RedisEventConsumeGuardTest {

    private static final String GROUP = "group-a";

    private static final String EVENT_ID = "event-1";

    private static final String PROCESSING_KEY =
            "mdp:event:consume:processing:" + GROUP + ":" + EVENT_ID;

    private static final String SUCCESS_KEY =
            "mdp:event:consume:success:" + GROUP + ":" + EVENT_ID;

    private final CacheOps cacheOps = mock(CacheOps.class);

    private final RedisEventConsumeGuard guard =
            new RedisEventConsumeGuard(cacheOps, new EventProperties());

    @Test
    void existingSuccessMarkerShouldReturnAlreadySuccess() {
        when(cacheOps.exists(any(CacheKey.class))).thenReturn(true);

        EventConsumeOutcome outcome = guard.acquire(GROUP, EVENT_ID);

        assertThat(outcome).isEqualTo(EventConsumeOutcome.ALREADY_SUCCESS);
        ArgumentCaptor<CacheKey> keyCaptor = ArgumentCaptor.forClass(CacheKey.class);
        verify(cacheOps).exists(keyCaptor.capture());
        assertThat(keyCaptor.getValue().getKey()).isEqualTo(SUCCESS_KEY);
        verify(cacheOps, never()).setIfAbsent(any(CacheKey.class), any());
    }

    @Test
    void acquiredWhenNoMarkerAndSetnxSucceeds() {
        when(cacheOps.exists(any(CacheKey.class))).thenReturn(false);
        when(cacheOps.setIfAbsent(any(CacheKey.class), any())).thenReturn(true);

        EventConsumeOutcome outcome = guard.acquire(GROUP, EVENT_ID);

        assertThat(outcome).isEqualTo(EventConsumeOutcome.ACQUIRED);
        ArgumentCaptor<CacheKey> keyCaptor = ArgumentCaptor.forClass(CacheKey.class);
        verify(cacheOps).setIfAbsent(keyCaptor.capture(), eq("1"));
        CacheKey processingKey = keyCaptor.getValue();
        assertThat(processingKey.getKey()).isEqualTo(PROCESSING_KEY);
        assertThat(processingKey.getExpire()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void processingWhenSetnxFails() {
        when(cacheOps.exists(any(CacheKey.class))).thenReturn(false);
        when(cacheOps.setIfAbsent(any(CacheKey.class), any())).thenReturn(false);

        EventConsumeOutcome outcome = guard.acquire(GROUP, EVENT_ID);

        assertThat(outcome).isEqualTo(EventConsumeOutcome.PROCESSING);
    }

    @Test
    void processingTtlComesFromEventProperties() {
        EventProperties properties = new EventProperties();
        properties.getIdempotency().setProcessingTtl(Duration.ofSeconds(90));
        RedisEventConsumeGuard customGuard = new RedisEventConsumeGuard(cacheOps, properties);
        when(cacheOps.exists(any(CacheKey.class))).thenReturn(false);
        when(cacheOps.setIfAbsent(any(CacheKey.class), any())).thenReturn(true);

        customGuard.acquire(GROUP, EVENT_ID);

        ArgumentCaptor<CacheKey> keyCaptor = ArgumentCaptor.forClass(CacheKey.class);
        verify(cacheOps).setIfAbsent(keyCaptor.capture(), eq("1"));
        assertThat(keyCaptor.getValue().getExpire()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void markSuccessWritesSuccessThenDeletesProcessing() {
        guard.markSuccess(GROUP, EVENT_ID);

        var inOrder = inOrder(cacheOps);
        ArgumentCaptor<CacheKey> keyCaptor = ArgumentCaptor.forClass(CacheKey.class);
        inOrder.verify(cacheOps).set(keyCaptor.capture(), eq("1"));
        CacheKey successKey = keyCaptor.getValue();
        assertThat(successKey.getKey()).isEqualTo(SUCCESS_KEY);
        assertThat(successKey.getExpire()).isEqualTo(Duration.ofDays(7));
        inOrder.verify(cacheOps).del(eq(new CacheKey(PROCESSING_KEY, Duration.ofMinutes(5))));
    }

    @Test
    void releaseOnlyDeletesProcessingKey() {
        guard.release(GROUP, EVENT_ID);

        verify(cacheOps).del(eq(new CacheKey(PROCESSING_KEY, Duration.ofMinutes(5))));
        verify(cacheOps, never()).set(any(CacheKey.class), any());
    }

    @Test
    void existsFailureShouldPropagateInsteadOfAcquired() {
        RuntimeException redisFailure = new RuntimeException("连接被拒绝");
        when(cacheOps.exists(any(CacheKey.class))).thenThrow(redisFailure);

        assertThatThrownBy(() -> guard.acquire(GROUP, EVENT_ID))
                .isSameAs(redisFailure);
        verify(cacheOps, never()).setIfAbsent(any(CacheKey.class), any());
    }

    @Test
    void setIfAbsentFailureShouldPropagate() {
        RuntimeException redisFailure = new RuntimeException("SETNX 失败");
        when(cacheOps.exists(any(CacheKey.class))).thenReturn(false);
        when(cacheOps.setIfAbsent(any(CacheKey.class), any())).thenThrow(redisFailure);

        assertThatThrownBy(() -> guard.acquire(GROUP, EVENT_ID))
                .isSameAs(redisFailure);
    }

    @Test
    void markSuccessFailureShouldPropagateAndKeepProcessing() {
        RuntimeException redisFailure = new RuntimeException("SET 失败");
        doThrow(redisFailure).when(cacheOps).set(any(CacheKey.class), any());

        assertThatThrownBy(() -> guard.markSuccess(GROUP, EVENT_ID))
                .isSameAs(redisFailure);
        // set 失败后不得继续删除 processing，否则会出现窗口失效的重复消费
        verify(cacheOps, never()).del(any(CacheKey.class));
    }

    @Test
    void releaseFailureShouldPropagate() {
        RuntimeException redisFailure = new RuntimeException("DEL 失败");
        doThrow(redisFailure).when(cacheOps).del(any(CacheKey.class));

        assertThatThrownBy(() -> guard.release(GROUP, EVENT_ID))
                .isSameAs(redisFailure);
    }

    @Test
    void autoConfigurationShouldRegisterGuardByDefault() {
        contextRunner().run(context -> assertThat(context)
                .hasSingleBean(EventConsumeGuard.class)
                .hasSingleBean(RedisEventConsumeGuard.class));
    }

    @Test
    void autoConfigurationShouldBackOffWhenDisabled() {
        contextRunner()
                .withPropertyValues("mdp.event.idempotency.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(EventConsumeGuard.class));
    }

    @Test
    void autoConfigurationShouldBackOffWithoutCacheOps() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RedisEventIdempotentAutoConfiguration.class))
                .withUserConfiguration(PropertiesOnlyConfiguration.class)
                .run(context -> assertThat(context)
                        .doesNotHaveBean(EventConsumeGuard.class));
    }

    @Test
    void autoConfigurationShouldRespectCustomGuard() {
        EventConsumeGuard customGuard = mock(EventConsumeGuard.class);
        contextRunner()
                .withBean(EventConsumeGuard.class, () -> customGuard)
                .run(context -> assertThat(context.getBean(EventConsumeGuard.class))
                        .isSameAs(customGuard));
    }

    private static ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        RedisEventIdempotentAutoConfiguration.class))
                .withUserConfiguration(CacheOpsConfiguration.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventProperties.class)
    static class PropertiesOnlyConfiguration {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventProperties.class)
    static class CacheOpsConfiguration {

        @Bean
        CacheOps cacheOps() {
            return mock(CacheOps.class);
        }
    }
}
