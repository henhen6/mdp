package top.mddata.base.event.core.transport;

import top.mddata.base.event.core.envelope.EventEnvelope;

/**
 * 运输实现收到消息后回调核心分发器的处理入口。
 *
 * <p>本地运输在线程池中调用，MQ 运输在 Broker 客户端线程中调用；
 * 抛出的异常交由运输实现按其重试或死信策略处理。</p>
 */
@FunctionalInterface
public interface EventHandler {

    /**
     * 处理一条事件信封。
     *
     * @param envelope 事件信封
     * @throws Exception 处理失败时抛出，由运输实现决定重试或死信
     */
    void handle(EventEnvelope envelope) throws Exception;
}
