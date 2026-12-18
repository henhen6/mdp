package top.mddata.base.event.redis.cache;

import top.mddata.base.model.cache.CacheKey;
import top.mddata.base.model.cache.CacheKeyBuilder;

import java.time.Duration;

/**
 * 事件消费防重 Key 构造器。
 * 固定前缀用于兼容既有 Redis 键，TTL 由事件幂等配置决定。
 */
public final class EventConsumeCacheKeyBuilder implements CacheKeyBuilder {

    private static final String TABLE  = "event:consume";

    private final String type;

    private final Duration expire;

    private EventConsumeCacheKeyBuilder(String type, Duration expire) {
        this.type = type;
        this.expire = expire;
    }

    /**
     * 构造处理中占位 Key。
     *
     * @param group   消费组
     * @param eventId 事件 ID
     * @param expire  处理中租约时间
     * @return Redis Key
     */
    public static CacheKey processing(String group, String eventId, Duration expire) {
        return build("processing", group, eventId, expire);
    }

    /**
     * 构造消费成功标记 Key。
     *
     * @param group   消费组
     * @param eventId 事件 ID
     * @param expire  成功标记保留时间
     * @return Redis Key
     */
    public static CacheKey success(String group, String eventId, Duration expire) {
        return build("success", group, eventId, expire);
    }

    private static CacheKey build(String type, String group, String eventId, Duration expire) {
        if (group == null || group.isBlank()) {
            throw new IllegalArgumentException("事件消费组不能为空");
        }
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("事件 ID 不能为空");
        }
        return new EventConsumeCacheKeyBuilder(type, expire).key(group, eventId);
    }

    @Override
    public String getTable() {
        return TABLE;
    }

    @Override
    public String getField() {
        return type;
    }

    @Override
    public Duration getExpire() {
        return expire;
    }
}
