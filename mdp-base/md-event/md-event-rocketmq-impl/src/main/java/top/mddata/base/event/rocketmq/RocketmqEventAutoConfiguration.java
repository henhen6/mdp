package top.mddata.base.event.rocketmq;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;

/**
 * RocketMQ 事件运输自动配置。
 *
 * <p>classpath 存在 RocketMQ 原生客户端（{@link DefaultMQProducer}）时无条件注册
 * {@link RocketmqEventTransport}，不判断 {@code mdp.event.transport}：
 * 容器中可同时存在多个运输实现，由核心选择器选出唯一运输，未选中的实现不会启动消费者。
 * NameServer 地址只来自 {@code mdp.event.rocketmq.name-server}（无默认值），
 * 生产者在首次发送时才懒启动，构造阶段不建立任何连接。</p>
 */
@AutoConfiguration(after = EventCoreAutoConfiguration.class)
@ConditionalOnClass(DefaultMQProducer.class)
@EnableConfigurationProperties(RocketmqEventProperties.class)
public class RocketmqEventAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(RocketmqEventTransport.class)
    public RocketmqEventTransport rocketmqEventTransport(EventSerializer eventSerializer,
            EventProperties eventProperties,
            RocketmqEventProperties rocketmqEventProperties) {
        return new RocketmqEventTransport(eventSerializer, eventProperties,
                rocketmqEventProperties);
    }
}
