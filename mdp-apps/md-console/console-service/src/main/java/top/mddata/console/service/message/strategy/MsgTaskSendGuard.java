package top.mddata.console.service.message.strategy;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import top.mddata.base.cache.repository.CacheOps;
import top.mddata.common.cache.console.message.MsgTaskSendCacheKeyBuilder;

/**
 * 消息任务发送占位守卫：统一即时发送（事件监听）与定时发送（worker）的
 * 任务级防重 key，避免双触发导致重复发送。
 *
 * @author henhen
 * @since 2026/12/15
 */
@Component
@RequiredArgsConstructor
public class MsgTaskSendGuard {

    private static final String MARKER_VALUE = "1";

    private final CacheOps cacheOps;

    /**
     * 尝试占位，同一任务只有一个调用方能进入发送流程
     *
     * @param msgTaskId 消息任务ID
     * @return true 表示占位成功
     */
    public boolean tryAcquire(Long msgTaskId) {
        return Boolean.TRUE.equals(cacheOps.setIfAbsent(
                MsgTaskSendCacheKeyBuilder.build(msgTaskId), MARKER_VALUE));
    }

    /**
     * 释放占位，允许后续重试重新进入发送流程
     *
     * @param msgTaskId 消息任务ID
     */
    public void release(Long msgTaskId) {
        cacheOps.del(MsgTaskSendCacheKeyBuilder.build(msgTaskId).getKey());
    }
}
