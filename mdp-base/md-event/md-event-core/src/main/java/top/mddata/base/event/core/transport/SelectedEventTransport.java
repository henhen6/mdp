package top.mddata.base.event.core.transport;

import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.subscription.EventSubscription;

/**
 * 启动阶段经 {@link EventTransportSelector} 选定的唯一运输。
 *
 * <p>自动配置只暴露此类型的 Bean，发布器与订阅注册器统一依赖它，
 * 避免多个运输实现同时存在于容器时按类型注入产生歧义。</p>
 *
 * @param transport 被选中的运输实现
 */
public record SelectedEventTransport(EventTransport transport) implements EventTransport {

    public SelectedEventTransport {
        if (transport == null) {
            throw new IllegalArgumentException("选中的事件运输不能为空");
        }
    }

    @Override
    public String type() {
        return transport.type();
    }

    @Override
    public boolean remote() {
        return transport.remote();
    }

    @Override
    public void send(EventEnvelope envelope) throws Exception {
        transport.send(envelope);
    }

    @Override
    public void start(EventSubscription subscription, EventHandler handler) throws Exception {
        transport.start(subscription, handler);
    }

    @Override
    public void stop() {
        transport.stop();
    }
}
