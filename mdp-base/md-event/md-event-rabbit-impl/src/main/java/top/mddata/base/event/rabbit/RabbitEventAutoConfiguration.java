package top.mddata.base.event.rabbit;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;

/**
 * RabbitMQ 事件运输自动配置。
 *
 * <p>classpath 存在 Spring AMQP（{@link RabbitTemplate}）且容器中存在
 * {@link ConnectionFactory}（由 {@link RabbitAutoConfiguration} 基于
 * {@code spring.rabbitmq.*} 构建）时注册 {@link RabbitEventTransport}，
 * 不判断 {@code mdp.event.transport}：容器中可同时存在多个运输实现，
 * 由核心选择器选出唯一运输，未选中的实现不会启动消费者。
 * 本配置不新增任何地址、端口或凭证配置。</p>
 *
 * <p>{@link RabbitAdmin} 必须作为 Spring Bean 管理：正常情况下
 * {@link RabbitAutoConfiguration} 在 {@code spring.rabbitmq.dynamic.enabled=true}
 * （默认）时已注册一个，此处仅在缺失时兜底。容器管理的 RabbitAdmin 在
 * afterPropertiesSet 阶段注册连接监听器，Broker 重连后会自动重新声明
 * 交换器、队列与绑定；运输层不得自行 new 脱离容器生命周期的实例。</p>
 */
@AutoConfiguration(after = {RabbitAutoConfiguration.class, EventCoreAutoConfiguration.class})
@ConditionalOnClass(RabbitTemplate.class)
@ConditionalOnBean(ConnectionFactory.class)
@EnableConfigurationProperties(RabbitEventProperties.class)
public class RabbitEventAutoConfiguration {

    // 注意条件按 AmqpAdmin 接口判断：Spring Boot 3.5 的 amqpAdmin 工厂方法返回类型声明为
    // AmqpAdmin，按 RabbitAdmin 具体类型匹配会漏判，导致重复注册两个 Admin
    @Bean
    @ConditionalOnMissingBean(AmqpAdmin.class)
    public RabbitAdmin rabbitEventAdmin(ConnectionFactory connectionFactory) {
        return new RabbitAdmin(connectionFactory);
    }

    @Bean
    @ConditionalOnMissingBean(RabbitEventTransport.class)
    public RabbitEventTransport rabbitEventTransport(RabbitTemplate rabbitTemplate,
            RabbitAdmin rabbitAdmin, ConnectionFactory connectionFactory,
            EventSerializer eventSerializer, EventProperties eventProperties,
            RabbitEventProperties rabbitEventProperties) {
        return new RabbitEventTransport(rabbitTemplate, rabbitAdmin, connectionFactory,
                eventSerializer, eventProperties, rabbitEventProperties);
    }
}
