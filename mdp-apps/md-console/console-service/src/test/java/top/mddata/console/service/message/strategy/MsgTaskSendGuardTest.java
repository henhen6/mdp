package top.mddata.console.service.message.strategy;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import top.mddata.base.cache.repository.CacheOps;
import top.mddata.base.model.cache.CacheKey;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消息任务发送占位守卫单元测试：只 mock {@link CacheOps}，
 * 验证统一 key、1 小时 TTL 与 tryAcquire/release 行为。
 */
class MsgTaskSendGuardTest {

    private final CacheOps cacheOps = mock(CacheOps.class);

    private final MsgTaskSendGuard guard = new MsgTaskSendGuard(cacheOps);

    @Test
    void acquireUsesSameKeyAndOneHourTtl() {
        when(cacheOps.setIfAbsent(any(CacheKey.class), eq("1"))).thenReturn(true);

        assertThat(guard.tryAcquire(99L)).isTrue();

        ArgumentCaptor<CacheKey> captor = ArgumentCaptor.forClass(CacheKey.class);
        verify(cacheOps).setIfAbsent(captor.capture(), eq("1"));
        assertThat(captor.getValue().getKey()).isEqualTo("mdp:msg:send:grab:99");
        assertThat(captor.getValue().getExpire()).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void acquireFalseWhenPlaceholderAlreadyHeld() {
        when(cacheOps.setIfAbsent(any(CacheKey.class), eq("1"))).thenReturn(false);

        assertThat(guard.tryAcquire(99L)).isFalse();
    }

    @Test
    void releaseDeletesPlaceholderKey() {
        guard.release(99L);

        verify(cacheOps).del("mdp:msg:send:grab:99");
    }

    @Test
    void tryAcquireNeverReleasesWhenPlaceholderMissing() {
        when(cacheOps.setIfAbsent(any(CacheKey.class), eq("1"))).thenReturn(false);

        guard.tryAcquire(99L);

        verify(cacheOps, never()).del(any(String.class));
    }
}
