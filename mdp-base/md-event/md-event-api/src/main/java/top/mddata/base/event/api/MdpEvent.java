package top.mddata.base.event.api;

/**
 * 统一事件契约，payload 只包含可跨进程序列化的数据。
 *
 * @param <T> 事件载荷类型
 */
public interface MdpEvent<T> {

    /**
     * 获取事件携带的业务载荷。
     *
     * @return 可序列化为 JSON 的事件数据
     */
    T getPayload();

    /**
     * 获取事件的业务聚合标识。
     * 用于 Kafka 分区等需要按业务键保序的场景。
     *
     * @return 聚合标识；无需按业务键分区时返回 {@code null}
     */
    default String getAggregateId() {
        return null;
    }
}
