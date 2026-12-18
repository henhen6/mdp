package top.mddata.base.event.kafka;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;

/**
 * Kafka 事件运输自动配置。
 *
 * <p>classpath 存在 Spring Kafka（{@link KafkaTemplate}）时无条件注册
 * {@link KafkaEventTransport}，不判断 {@code mdp.event.transport}：
 * 容器中可同时存在多个运输实现，由核心选择器选出唯一运输，未选中的实现不会启动消费者。
 * Broker 连接参数由 Spring Boot 的 KafkaAutoConfiguration 基于
 * {@code spring.kafka.*} 构建，本配置不新增任何地址或凭证配置。</p>
 */
@AutoConfiguration(after = EventCoreAutoConfiguration.class)
@ConditionalOnClass(KafkaTemplate.class)
@EnableConfigurationProperties(KafkaEventProperties.class)
public class KafkaEventAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(KafkaEventTransport.class)
    public KafkaEventTransport kafkaEventTransport(KafkaTemplate<String, String> kafkaTemplate,
            KafkaProperties springKafkaProperties, EventSerializer eventSerializer,
            EventProperties eventProperties,
            KafkaEventProperties kafkaEventProperties) {
        return new KafkaEventTransport(kafkaTemplate, springKafkaProperties, eventSerializer,
                eventProperties, kafkaEventProperties);
    }
}
