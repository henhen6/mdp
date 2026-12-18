package top.mddata.base.event.core.config;

import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.publish.EventPublisherImpl;
import top.mddata.base.event.core.transport.EventTransport;
import top.mddata.base.event.core.transport.EventTransportSelector;
import top.mddata.base.event.core.transport.SelectedEventTransport;
import top.mddata.base.event.core.subscription.EventSubscriptionRegistry;
import top.mddata.base.event.core.subscription.EventSubscriptionRegistrar;
import top.mddata.base.event.core.consume.EventProcessor;
import top.mddata.base.event.core.consume.EventConsumeGuard;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import top.mddata.base.event.api.EventPublisher;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 事件核心自动配置：装配序列化器、订阅注册表、选中运输、发布器、处理器与订阅注册器。
 *
 * <p>容器中允许同时存在多个 {@link EventTransport} 实现（如 spring 与 kafka 模块共存），
 * {@link EventTransportSelector} 只选出一个包装为 {@link SelectedEventTransport}，
 * 发布与消费全部只依赖选中运输，未选中的运输 Bean 存在但不会启动消费者。</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(EventProperties.class)
public class EventCoreAutoConfiguration {

    /** 选中运输的 Bean 名称，枚举候选运输时用于排除自身，避免包装器参与选择。 */
    static final String SELECTED_TRANSPORT_BEAN_NAME = "selectedEventTransport";

    @Bean
    @ConditionalOnMissingBean
    public EventSerializer eventSerializer() {
        return new EventSerializer();
    }

    @Bean
    @ConditionalOnMissingBean
    public EventSubscriptionRegistry eventSubscriptionRegistry() {
        return new EventSubscriptionRegistry();
    }

    /**
     * 选择唯一运输。通过 BeanFactory 按名枚举全部 {@link EventTransport} Bean，
     * 不使用 List/ObjectProvider 注入，避免把正在创建中的 {@link SelectedEventTransport}
     * 包装器自身也算作候选而产生循环引用。
     */
    @Bean
    @ConditionalOnMissingBean
    public SelectedEventTransport selectedEventTransport(EventProperties eventProperties,
            ConfigurableListableBeanFactory beanFactory) {
        List<EventTransport> transports = Arrays.stream(
                        beanFactory.getBeanNamesForType(EventTransport.class, true, false))
                .filter(name -> !Objects.equals(name, SELECTED_TRANSPORT_BEAN_NAME))
                .map(name -> beanFactory.getBean(name, EventTransport.class))
                .toList();
        EventTransport selected = EventTransportSelector.select(
                transports, eventProperties.getTransport());
        return new SelectedEventTransport(selected);
    }

    @Bean
    @ConditionalOnMissingBean(EventPublisher.class)
    public EventPublisher eventPublisher(SelectedEventTransport selectedEventTransport,
            EventSerializer eventSerializer, Environment environment) {
        return new EventPublisherImpl(selectedEventTransport, eventSerializer, environment);
    }

    @Bean
    @ConditionalOnMissingBean
    public EventProcessor eventProcessor(EventSerializer eventSerializer,
            EventProperties eventProperties, ObjectProvider<EventConsumeGuard> guardProvider) {
        return new EventProcessor(eventSerializer, eventProperties, guardProvider);
    }

    /**
     * 订阅注册器是 BeanPostProcessor，容器早期实例化：运输、处理器、配置、守卫全部以
     * ObjectProvider 传入，在所有单例就绪后才获取，避免常规 Bean 被提前实例化。
     */
    @Bean
    @ConditionalOnMissingBean
    public EventSubscriptionRegistrar eventSubscriptionRegistrar(
            EventSubscriptionRegistry eventSubscriptionRegistry,
            ObjectProvider<SelectedEventTransport> selectedTransportProvider,
            ObjectProvider<EventProcessor> eventProcessorProvider,
            ObjectProvider<EventProperties> eventPropertiesProvider,
            ObjectProvider<EventConsumeGuard> guardProvider,
            Environment environment) {
        return new EventSubscriptionRegistrar(eventSubscriptionRegistry,
                selectedTransportProvider, eventProcessorProvider,
                eventPropertiesProvider, guardProvider, environment);
    }
}
