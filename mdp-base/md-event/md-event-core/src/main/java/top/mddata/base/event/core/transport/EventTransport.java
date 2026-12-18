package top.mddata.base.event.core.transport;

import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.subscription.EventSubscription;

/**
 * 事件运输 SPI，屏蔽本地 Spring 事件与各类 MQ 的发送、消费差异。
 *
 * <p>发送由发布器在事件定义要求的事务时机调用；{@link #start} 在容器启动扫描完全部订阅后
 * 调用，运输实现据此建立本地监听或队列消费，收到消息时通过 {@link EventHandler} 回调核心
 * 分发器。业务模块只依赖 md-event-api，不直接接触本接口。</p>
 */
public interface EventTransport {

    /** 运输类型标识，对应 {@code mdp.event.transport}：spring、kafka、rabbit、rocketmq。 */
    String type();

    /** 是否为跨进程远端运输：本地 Spring 运输返回 false，MQ 运输返回 true。 */
    boolean remote();

    /**
     * 发送事件信封。
     *
     * @param envelope 事件信封
     * @throws Exception 运输发送失败时抛出，由发布器记录日志，不扩散给业务调用方；
     *                   运输实现不得在异常消息中拼接 envelope、payload、context、
     *                   token 或连接凭证，发布器只记录异常类型，不记录异常消息与堆栈
     */
    void send(EventEnvelope envelope) throws Exception;

    /**
     * 按订阅启动消费，收到匹配事件后回调处理器。
     *
     * @param subscription 消费订阅描述
     * @param handler      核心分发处理器
     * @throws Exception 启动失败时抛出，必须在容器启动阶段暴露，不能静默跳过
     */
    void start(EventSubscription subscription, EventHandler handler) throws Exception;

    /** 停止消费并释放客户端资源，默认无操作，供持有 Broker 客户端的运输覆盖。 */
    default void stop() {
    }
}
