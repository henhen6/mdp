package top.mddata.base.event.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.mddata.base.cache.repository.CacheOps;
import top.mddata.base.event.core.consume.EventConsumeGuard;
import top.mddata.base.event.core.consume.EventConsumeOutcome;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.redis.cache.EventConsumeCacheKeyBuilder;
import top.mddata.base.model.cache.CacheKey;

import java.util.Objects;

/**
 * 基于 {@link CacheOps}（Redis）的消费防重窗口实现。
 *
 * <p>防重键严格按 {@code group + eventId} 维度构造：</p>
 * <ul>
 *     <li>PROCESSING：{@code mdp:event:consume:processing:{group}:{eventId}}，
 *     TTL 取 {@code mdp.event.idempotency.processing-ttl}，默认 5 分钟；</li>
 *     <li>SUCCESS：{@code mdp:event:consume:success:{group}:{eventId}}，
 *     TTL 取 {@code mdp.event.idempotency.success-ttl}，默认 7 天。</li>
 * </ul>
 *
 * <p>Redis 异常不在此吞掉或降级：只记录操作名、group、eventId 与异常类型
 * （异常 message 可能含连接地址等敏感信息，禁止原样输出），随后原样抛出，
 * 由 EventProcessor 统一脱敏包装并触发运输层重试。</p>
 */
public class RedisEventConsumeGuard implements EventConsumeGuard {

    private static final Logger log = LoggerFactory.getLogger(RedisEventConsumeGuard.class);

    private static final String MARKER_VALUE = "1";

    private final CacheOps cacheOps;

    private final EventProperties properties;

    public RedisEventConsumeGuard(CacheOps cacheOps, EventProperties properties) {
        this.cacheOps = Objects.requireNonNull(cacheOps, "缓存操作器 CacheOps 不能为空");
        this.properties = Objects.requireNonNull(properties, "事件配置 EventProperties 不能为空");
    }

    @Override
    public EventConsumeOutcome acquire(String group, String eventId) {
        try {
            // 必须先查 SUCCESS：PROCESSING 过期后允许重入，但 SUCCESS 在保留期内永远跳过
            if (Boolean.TRUE.equals(cacheOps.exists(successKey(group, eventId)))) {
                return EventConsumeOutcome.ALREADY_SUCCESS;
            }
            Boolean acquired = cacheOps.setIfAbsent(processingKey(group, eventId), MARKER_VALUE);
            return Boolean.TRUE.equals(acquired)
                    ? EventConsumeOutcome.ACQUIRED
                    : EventConsumeOutcome.PROCESSING;
        } catch (RuntimeException e) {
            logGuardFailure("acquire", group, eventId, e);
            throw e;
        }
    }

    @Override
    public void markSuccess(String group, String eventId) {
        try {
            // 先写 SUCCESS 再删 PROCESSING：set 失败时 processing 仍在，消息只会延后重试而不会重复消费
            cacheOps.set(successKey(group, eventId), MARKER_VALUE);
            cacheOps.del(processingKey(group, eventId));
        } catch (RuntimeException e) {
            logGuardFailure("markSuccess", group, eventId, e);
            throw e;
        }
    }

    @Override
    public void release(String group, String eventId) {
        try {
            cacheOps.del(processingKey(group, eventId));
        } catch (RuntimeException e) {
            logGuardFailure("release", group, eventId, e);
            throw e;
        }
    }

    /** 只记录定位信息与异常类型，不输出原始异常对象，避免其 message 携带敏感连接信息。 */
    private static void logGuardFailure(String operation, String group, String eventId,
            RuntimeException failure) {
        log.warn("事件消费防重访问 Redis 失败，操作={}，eventId={}，group={}，errorType={}",
                operation, eventId, group, failure.getClass().getName());
    }

    private CacheKey processingKey(String group, String eventId) {
        return EventConsumeCacheKeyBuilder.processing(group, eventId,
                properties.getIdempotency().getProcessingTtl());
    }

    private CacheKey successKey(String group, String eventId) {
        return EventConsumeCacheKeyBuilder.success(group, eventId,
                properties.getIdempotency().getSuccessTtl());
    }
}
