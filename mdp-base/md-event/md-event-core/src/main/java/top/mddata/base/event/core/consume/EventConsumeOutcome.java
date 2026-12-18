package top.mddata.base.event.core.consume;

/**
 * 消费防重窗口的抢占结果。
 *
 * <p>对应 Redis 守卫的三态：已成功消费直接跳过、抢占成功开始消费、
 * 事件正在其他实例处理需要等待重新投递。</p>
 */
public enum EventConsumeOutcome {

    /** 成功抢占 PROCESSING 标记，当前实例可以执行业务消费。 */
    ACQUIRED,

    /** 已存在 SUCCESS 标记，事件此前消费成功，直接确认并跳过。 */
    ALREADY_SUCCESS,

    /** PROCESSING 标记已被其他实例持有或尚未超过租约，运输层应稍后重新投递，不能直接丢弃。 */
    PROCESSING
}
