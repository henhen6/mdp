package top.mddata.base.event.api;

/** 明确的永久性消费失败，运输层不应再次重试同一消息。 */
public class NonRetryableEventException extends RuntimeException {

    /**
     * 使用明确的失败信息创建不可重试异常。
     *
     * @param message 失败原因，不应包含事件载荷、Token 或连接凭证
     */
    public NonRetryableEventException(String message) {
        super(message);
    }

    /**
     * 使用失败信息和原始原因创建不可重试异常。
     *
     * @param message 失败原因，不应包含事件载荷、Token 或连接凭证
     * @param cause   原始异常；事件核心向 MQ 运输层传播时通常不会保留该 cause
     */
    public NonRetryableEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
