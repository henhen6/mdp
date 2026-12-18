package top.mddata.base.event.core.consume;

/**
 * 基于 Redis 的 MQ 消费防重窗口守卫，由 md-event-idempotent-redis 提供实现。
 *
 * <p>幂等键为 {@code group + eventId}，处理流程：</p>
 * <ol>
 *     <li>存在 SUCCESS 标记时返回 {@link EventConsumeOutcome#ALREADY_SUCCESS}；</li>
 *     <li>使用 {@code SET NX PX} 抢占 PROCESSING 标记，成功返回
 *     {@link EventConsumeOutcome#ACQUIRED}，被占用返回
 *     {@link EventConsumeOutcome#PROCESSING}；</li>
 *     <li>业务成功后 {@link #markSuccess} 写入 SUCCESS 并删除 PROCESSING；</li>
 *     <li>业务失败后 {@link #release} 删除 PROCESSING，允许后续重试。</li>
 * </ol>
 *
 * <p>Redis 异常时实现方必须直接抛出，禁止返回 {@link EventConsumeOutcome#ACQUIRED}
 * 绕过防重执行业务；消费失败由运输层重投保证。</p>
 */
public interface EventConsumeGuard {

    /**
     * 尝试获取消费权。
     *
     * @param group   消费组
     * @param eventId 事件唯一标识
     * @return 抢占结果，不允许返回 null
     * @throws RuntimeException Redis 访问异常时抛出，不得降级为放行
     */
    EventConsumeOutcome acquire(String group, String eventId);

    /**
     * 标记消费成功：写入 SUCCESS 标记并删除 PROCESSING 标记。
     *
     * @param group   消费组
     * @param eventId 事件唯一标识
     * @throws RuntimeException Redis 访问异常时抛出；调用方不得将其吞掉后向运输层确认成功
     */
    void markSuccess(String group, String eventId);

    /**
     * 释放 PROCESSING 标记，允许消息在后续重新投递时再次消费。
     *
     * @param group   消费组
     * @param eventId 事件唯一标识
     * @throws RuntimeException Redis 访问异常时抛出
     */
    void release(String group, String eventId);
}
