package top.mddata.common.cache.console.message;

import top.mddata.base.model.cache.CacheKey;
import top.mddata.base.model.cache.CacheKeyBuilder;

import java.time.Duration;

/**
 * 消息任务发送占位 Key，统一即时事件与 PowerJob 定时触发的任务级防重。
 */
public class MsgTaskSendCacheKeyBuilder implements CacheKeyBuilder {

    private static final Duration EXPIRE = Duration.ofHours(1);

    /**
     * 构造消息任务发送占位 Key。
     *
     * @param msgTaskId 消息任务 ID
     * @return Redis Key
     */
    public static CacheKey build(Long msgTaskId) {
        if (msgTaskId == null) {
            throw new IllegalArgumentException("消息任务 ID 不能为空");
        }
        return new MsgTaskSendCacheKeyBuilder().key(msgTaskId);
    }

    @Override
    public String getTable() {
        return "msg:send";
    }

    @Override
    public String getField() {
        return "grab";
    }

    @Override
    public Duration getExpire() {
        return EXPIRE;
    }
}
