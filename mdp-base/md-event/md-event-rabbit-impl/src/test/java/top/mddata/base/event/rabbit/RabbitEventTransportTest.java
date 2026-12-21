package top.mddata.base.event.rabbit;

import com.fasterxml.jackson.databind.node.TextNode;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;
import top.mddata.base.event.api.NonRetryableEventException;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.SelectedEventTransport;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * {@link RabbitEventTransport} 单元测试：全部使用 mock 或未启动的容器对象，
 * 不连接真实 RabbitMQ，拓扑断言基于声明对象本身而非 Broker 实际状态。
 */
class RabbitEventTransportTest {

    // ---------- 发送路由 ----------

    @Test
    void sendShouldRouteByOriginalEventType() throws Exception {
        RabbitTemplate template = mock(RabbitTemplate.class);
        RabbitEventTransport transport = transport(template, mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));

        transport.send(envelope("event-1", "console.msg-send.requested", "99"));

        org.mockito.ArgumentCaptor<String> body =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(template).convertAndSend(
                eq("mdp.events"), eq("console.msg-send.requested"), body.capture());
        EventEnvelope decoded = new EventSerializer()
                .deserialize(body.getValue().getBytes(StandardCharsets.UTF_8));
        assertThat(decoded.eventId()).isEqualTo("event-1");
        assertThat(decoded.eventType()).isEqualTo("console.msg-send.requested");
        assertThat(decoded.aggregateId()).isEqualTo("99");
    }

    @Test
    void typeShouldBeRabbitAndRemoteShouldBeTrue() {
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));

        assertThat(transport.type()).isEqualTo("rabbit");
        assertThat(transport.remote()).isTrue();
    }

    @Test
    void sendFailureShouldWrapSafeIllegalStateExceptionWithoutCauseOrSensitiveMessage() {
        RabbitTemplate template = mock(RabbitTemplate.class);
        // 模拟 Broker 异常 message 含地址与凭证：严禁透传到运输异常中
        RuntimeException brokerFailure =
                new RuntimeException("连接 secret-host:5672 失败，token=s3cr3t");
        org.mockito.Mockito.doThrow(brokerFailure).when(template)
                .convertAndSend(anyString(), anyString(), any(Object.class));
        RabbitEventTransport transport = transport(template, mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));

        assertThatThrownBy(() -> transport.send(
                envelope("event-2", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-2")
                .hasMessageContaining("RuntimeException")
                .hasMessageNotContaining("secret-host")
                .hasMessageNotContaining("s3cr3t")
                .hasMessageNotContaining("token")
                .hasNoCause();
    }

    // ---------- 队列与交换器命名 ----------

    @Test
    void queueNameShouldBeStableForConsumerGroup() {
        assertThat(RabbitEventTransport.queueName("console.msg-send"))
                .isEqualTo("mdp.event.queue.console.msg-send");
        assertThat(RabbitEventTransport.deadLetterQueueName("console.msg-send"))
                .isEqualTo("mdp.event.queue.console.msg-send.dlq");
    }

    @Test
    void rabbitEventPropertiesShouldUseDefaultExchangeAndDeadLetterExchange() {
        RabbitEventProperties properties = new RabbitEventProperties();

        assertThat(properties.getExchange()).isEqualTo("mdp.events");
        assertThat(properties.getDeadLetterExchange()).isEqualTo("mdp.events.dlx");
    }

    @Test
    void topologyShouldDeclareDurableExchangesQueuesAndBindingsWithDeadLetterArguments() {
        RabbitEventProperties rabbitProperties = new RabbitEventProperties();
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class),
                new EventProperties(), rabbitProperties);
        EventSubscription subscription =
                subscription("console.msg-send", "console.msg-send.requested", 1);

        TopicExchange mainExchange = transport.mainExchange();
        TopicExchange dlxExchange = transport.deadLetterExchange();
        Queue mainQueue = transport.mainQueue(subscription.group());
        Queue deadLetterQueue = transport.deadLetterQueue(subscription.group());
        Binding mainBinding = transport.mainBinding(subscription);
        Binding deadLetterBinding = transport.deadLetterBinding(subscription.group());

        assertThat(mainExchange.getName()).isEqualTo("mdp.events");
        assertThat(mainExchange.isDurable()).isTrue();
        assertThat(dlxExchange.getName()).isEqualTo("mdp.events.dlx");
        assertThat(dlxExchange.isDurable()).isTrue();

        assertThat(mainQueue.getName()).isEqualTo("mdp.event.queue.console.msg-send");
        assertThat(mainQueue.isDurable()).isTrue();
        assertThat(mainQueue.getArguments())
                .containsEntry("x-dead-letter-exchange", "mdp.events.dlx")
                .containsEntry("x-dead-letter-routing-key",
                        "mdp.event.queue.console.msg-send");

        assertThat(deadLetterQueue.getName())
                .isEqualTo("mdp.event.queue.console.msg-send.dlq");
        assertThat(deadLetterQueue.isDurable()).isTrue();

        assertThat(mainBinding.getDestinationType())
                .isEqualTo(Binding.DestinationType.QUEUE);
        assertThat(mainBinding.getExchange()).isEqualTo("mdp.events");
        assertThat(mainBinding.getDestination())
                .isEqualTo("mdp.event.queue.console.msg-send");
        assertThat(mainBinding.getRoutingKey()).isEqualTo("console.msg-send.requested");

        assertThat(deadLetterBinding.getDestinationType())
                .isEqualTo(Binding.DestinationType.QUEUE);
        assertThat(deadLetterBinding.getExchange()).isEqualTo("mdp.events.dlx");
        assertThat(deadLetterBinding.getDestination())
                .isEqualTo("mdp.event.queue.console.msg-send.dlq");
        assertThat(deadLetterBinding.getRoutingKey())
                .isEqualTo("mdp.event.queue.console.msg-send");
    }

    // ---------- 消费匹配过滤 ----------

    @Test
    void listenerShouldRejectMismatchedEventTypeOrVersionWithoutSilentAck() throws Exception {
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);
        AtomicInteger calls = new AtomicInteger();
        EventHandler handler = envelope -> calls.incrementAndGet();
        ChannelAwareMessageListener listener =
                transport.createMessageListener(subscription, handler);

        // eventType 不同：抛不可重试异常（交重试拦截器直接拒绝进 DLQ），消息只含元数据
        assertThatThrownBy(() -> listener.onMessage(
                messageWith(envelope("event-4", "other.event", "99")),
                mock(Channel.class)))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessageContaining("eventType=other.event")
                .hasMessageContaining("version=1")
                .hasMessageContaining("group=group-a")
                .hasMessageNotContaining("payload-value");
        assertThat(calls).hasValue(0);

        // version 不同（v1 订阅收到 v2 消息）：同样不得静默 ack 丢弃
        assertThatThrownBy(() -> listener.onMessage(
                messageWith(envelope("event-5", "console.msg-send.requested", "99", 2)),
                mock(Channel.class)))
                .isInstanceOf(NonRetryableEventException.class)
                .hasMessageContaining("version=2");
        assertThat(calls).hasValue(0);

        listener.onMessage(
                messageWith(envelope("event-6", "console.msg-send.requested", "99")),
                mock(Channel.class));
        assertThat(calls).hasValue(1);
    }

    @Test
    void listenerShouldPropagateHandlerExceptionWithoutWrapping() throws Exception {
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);
        IllegalStateException businessFailure = new IllegalStateException("订单状态非法");
        ChannelAwareMessageListener listener = transport.createMessageListener(
                subscription, envelope -> {
                    throw businessFailure;
                });

        // handler 异常必须原样抛给 spring-amqp，由重试拦截器决定重试或拒绝，运输层不吞异常
        assertThatThrownBy(() -> listener.onMessage(
                messageWith(envelope("event-7", "console.msg-send.requested", "99")),
                mock(Channel.class))).isSameAs(businessFailure);
    }

    // ---------- 容器配置（不 start，不连接 Broker） ----------

    @Test
    void buildContainerShouldApplyQueueConcurrencyAutoAckNoRequeueAndRetryAdvice() {
        EventProperties eventProperties = new EventProperties();
        EventProperties.Consumer groupConsumer = new EventProperties.Consumer();
        groupConsumer.setConcurrency(3);
        eventProperties.getConsumer().getGroups().put("group-a", groupConsumer);
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class),
                eventProperties, new RabbitEventProperties());

        SimpleMessageListenerContainer container = transport.buildContainer(
                subscription("group-a", "console.msg-send.requested", 1), envelope -> { });
        try {
            assertThat(container.getQueueNames())
                    .containsExactly("mdp.event.queue.group-a");
            // spring-amqp 未开放并发度/adviceChain/重新入队开关的公开 getter，用反射固化配置
            assertThat(ReflectionTestUtils.getField(container, "concurrentConsumers"))
                    .isEqualTo(3);
            assertThat(container.getAcknowledgeMode())
                    .isEqualTo(org.springframework.amqp.core.AcknowledgeMode.AUTO);
            assertThat(ReflectionTestUtils.getField(container, "defaultRequeueRejected"))
                    .isEqualTo(false);
            assertThat((Object[]) ReflectionTestUtils.getField(container, "adviceChain"))
                    .hasSize(1);
            assertThat(container.getMessageListener())
                    .isInstanceOf(ChannelAwareMessageListener.class);
        } finally {
            // 容器从未 start，stop 为无操作，仅保证测试不留生命周期状态
            container.stop();
        }
    }

    @Test
    void retryAdviceShouldAttemptConfiguredTimesThenRejectWithoutRequeue() {
        EventProperties.Consumer groupConsumer = groupConsumer(3);
        RabbitEventTransport transport = transportWithConsumer(groupConsumer);

        // 用真实 AOP 代理承载重试拦截器：spring-retry 2.0 要求 MethodInvocation 是
        // ProxyMethodInvocation，普通 mock 无法触发 invocableClone().proceed()
        FailingListener target = mock(FailingListener.class);
        Channel channel = mock(Channel.class);
        Message message = messageWith(envelope("event-8",
                "console.msg-send.requested", "99"));
        org.mockito.Mockito.doThrow(new RuntimeException("普通业务失败"))
                .when(target).onMessage(channel, message);
        FailingListener proxy = proxiedListener(transport, groupConsumer, target);

        // 普通异常按 maxAttempts=3 重试，耗尽后拒绝且不重新入队，Broker 按队列参数转 DLX
        assertThatThrownBy(() -> proxy.onMessage(channel, message))
                .isInstanceOf(ListenerExecutionFailedException.class)
                .hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
        verify(target, times(3)).onMessage(channel, message);
    }

    @Test
    void retryAdviceShouldNotRetryNonRetryableOrSerializationExceptions() {
        EventProperties.Consumer groupConsumer = groupConsumer(3);
        RabbitEventTransport transport = transportWithConsumer(groupConsumer);
        Channel channel = mock(Channel.class);
        Message message = messageWith(envelope("event-9",
                "console.msg-send.requested", "99"));

        // 业务明确不可重试：首次即拒绝进 DLX，不占用重试次数
        FailingListener permanentTarget = mock(FailingListener.class);
        org.mockito.Mockito.doThrow(new NonRetryableEventException("永久失败"))
                .when(permanentTarget).onMessage(channel, message);
        FailingListener permanentProxy = proxiedListener(transport, groupConsumer,
                permanentTarget);
        assertThatThrownBy(() -> permanentProxy.onMessage(channel, message))
                .isInstanceOf(ListenerExecutionFailedException.class)
                .hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
        verify(permanentTarget, times(1)).onMessage(channel, message);

        // 毒消息（信封无法解析）：同样不重试，避免无效退避占住消费者
        FailingListener poisonTarget = mock(FailingListener.class);
        org.mockito.Mockito.doThrow(new EventSerializationException("毒消息"))
                .when(poisonTarget).onMessage(channel, message);
        FailingListener poisonProxy = proxiedListener(transport, groupConsumer, poisonTarget);
        assertThatThrownBy(() -> poisonProxy.onMessage(channel, message))
                .isInstanceOf(ListenerExecutionFailedException.class)
                .hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
        verify(poisonTarget, times(1)).onMessage(channel, message);
    }

    // ---------- start 去重、声明失败与竞态 ----------

    @Test
    void startShouldDeduplicateSameSubscriptionAndRegisterContainerBeforeStarting()
            throws Exception {
        AtomicInteger starts = new AtomicInteger();
        RabbitEventTransport transport = newNonStartingTransport(
                mock(RabbitAdmin.class), starts, null);
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);

        transport.start(subscription, envelope -> { });
        assertThat(transport.registeredContainerCount()).isEqualTo(1);
        assertThat(starts).hasValue(1);

        // 同一订阅重复启动必须 fail fast，且不得创建第二个容器
        assertThatThrownBy(() -> transport.start(subscription, envelope -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("group-a")
                .hasMessageContaining("console.msg-send.requested");
        assertThat(transport.registeredContainerCount()).isEqualTo(1);
        assertThat(starts).hasValue(1);

        // 不同消费组是不同订阅，允许各自启动
        transport.start(subscription("group-b", "console.msg-send.requested", 1),
                envelope -> { });
        assertThat(transport.registeredContainerCount()).isEqualTo(2);
        assertThat(starts).hasValue(2);

        transport.stop();
        assertThat(transport.registeredContainerCount()).isZero();
        // stop 重复调用保持幂等
        transport.stop();
        assertThat(transport.registeredContainerCount()).isZero();
    }

    @Test
    void whenContainerStartFailsRegistrationIsRolledBackAndStartCanRetry() {
        // startContainer 钩子首次启动失败、再次启动成功：去重键与容器登记都必须回滚，
        // 不调用 stop 也能在同进程内立即重新 start
        AtomicInteger starts = new AtomicInteger();
        int[] attempt = {0};
        RuntimeException startFailure = new RuntimeException("模拟容器启动失败");
        RabbitEventTransport transport = new RabbitEventTransport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class), new EventSerializer(),
                new EventProperties(), new RabbitEventProperties()) {
            @Override
            protected void declareTopology(EventSubscription subscription) {
                // 测试不声明任何 Broker 资源
            }

            @Override
            protected void startContainer(SimpleMessageListenerContainer container) {
                starts.incrementAndGet();
                if (attempt[0]++ == 0) {
                    throw startFailure;
                }
            }
        };
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);

        assertThatThrownBy(() -> transport.start(subscription, envelope -> { }))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("模拟容器启动失败");
        assertThat(transport.registeredContainerCount()).isZero();

        // 不经过 stop，直接重新 start 必须成功（验证 startedKeys 未被毒化）
        transport.start(subscription, envelope -> { });
        assertThat(transport.registeredContainerCount()).isEqualTo(1);
        assertThat(starts).hasValue(2);

        transport.stop();
        assertThat(transport.registeredContainerCount()).isZero();
        transport.stop();
    }

    @Test
    void declarationFailureShouldBeSanitizedNotPoisonStartedKeysAndRetryAfterFix() {
        RabbitAdmin admin = mock(RabbitAdmin.class);
        AtomicInteger starts = new AtomicInteger();
        RabbitEventTransport transport = new RabbitEventTransport(
                mock(RabbitTemplate.class), admin, mock(ConnectionFactory.class),
                new EventSerializer(), new EventProperties(), new RabbitEventProperties()) {
            @Override
            protected void startContainer(SimpleMessageListenerContainer container) {
                starts.incrementAndGet();
            }
        };
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);

        // 场景一：同名 exchange 参数不一致，Broker 原文含敏感片段，声明失败
        RuntimeException exchangeFailure = new AmqpIOException(new IOException(
                "PRECONDITION_FAILED - inequivalent arg for exchange 'mdp.events'，"
                        + "node=secret-host token=s3cr3t"));
        org.mockito.Mockito.doThrow(exchangeFailure).when(admin)
                .declareExchange(any(TopicExchange.class));
        assertThatThrownBy(() -> transport.start(subscription, envelope -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resourceType=exchange")
                .hasMessageContaining("name=mdp.events")
                .hasMessageContaining("AmqpIOException")
                .hasMessageContaining("删除旧队列")
                .hasMessageNotContaining("secret-host")
                .hasMessageNotContaining("s3cr3t")
                .hasMessageNotContaining("token")
                .hasNoCause();
        assertThat(transport.registeredContainerCount()).isZero();
        assertThat(starts).hasValue(0);

        // 场景二：exchange 修复后同名 queue 参数不一致，同样脱敏且资源名为队列名。
        // reset 清除 exchange 异常桩（mock 默认即无操作）；declareQueue 有返回值不能用 doNothing
        org.mockito.Mockito.reset(admin);
        RuntimeException queueFailure = new AmqpIOException(new IOException(
                "PRECONDITION_FAILED - inequivalent arg 'x-dead-letter-exchange'，"
                        + "token=s3cr3t"));
        org.mockito.Mockito.doThrow(queueFailure).when(admin)
                .declareQueue(any(Queue.class));
        assertThatThrownBy(() -> transport.start(subscription, envelope -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resourceType=queue")
                .hasMessageContaining("name=mdp.event.queue.group-a")
                .hasMessageNotContaining("s3cr3t")
                .hasNoCause();
        assertThat(transport.registeredContainerCount()).isZero();

        // 场景三：运维迁移旧队列后全部声明成功，同进程直接重新 start 即可恢复
        org.mockito.Mockito.reset(admin);
        transport.start(subscription, envelope -> { });
        assertThat(transport.registeredContainerCount()).isEqualTo(1);
        assertThat(starts).hasValue(1);
        transport.stop();
        assertThat(transport.registeredContainerCount()).isZero();
    }

    @Test
    void stopShouldBeIdempotentWhenNeverStartedAndWhenCalledRepeatedly() {
        RabbitEventTransport transport = transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class));

        transport.stop();
        transport.stop();
    }

    // ---------- 自动装配 ----------

    @Test
    void autoConfigurationShouldRegisterRabbitTransportAndImportsFile() throws Exception {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class,
                        EventCoreAutoConfiguration.class,
                        RabbitEventAutoConfiguration.class))
                // 本用例只验证装配，不引入 md-event-idempotent-redis 的 Guard
                .withPropertyValues("mdp.event.transport=rabbit",
                        "mdp.event.idempotency.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    // RabbitAdmin 由 Spring 管理（Spring Boot 默认以 AmqpAdmin 类型注册），
                    // 运输只注入复用，全容器只能有一个
                    assertThat(context).hasSingleBean(
                            org.springframework.amqp.core.AmqpAdmin.class);
                    assertThat(context.getBean(org.springframework.amqp.core.AmqpAdmin.class))
                            .isInstanceOf(RabbitAdmin.class);
                    assertThat(context).hasSingleBean(RabbitEventTransport.class);
                    SelectedEventTransport selected = context.getBean(SelectedEventTransport.class);
                    assertThat(selected.type()).isEqualTo("rabbit");
                    assertThat(selected.remote()).isTrue();
                });

        assertThat(readImports()).contains(RabbitEventAutoConfiguration.class.getName());
        assertThat(RabbitEventAutoConfiguration.class)
                .hasAnnotation(org.springframework.boot.autoconfigure.AutoConfiguration.class);
    }

    @Test
    void autoConfigurationShouldCreateRabbitAdminWhenNoneExists() {
        // 不引入 RabbitAutoConfiguration（即没有 amqpAdmin bean），仅提供 ConnectionFactory：
        // 兜底 @Bean 必须注册一个由 Spring 管理的 RabbitAdmin
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        EventCoreAutoConfiguration.class, RabbitEventAutoConfiguration.class))
                .withUserConfiguration(ConnectionFactoryOnlyConfiguration.class)
                .withPropertyValues("mdp.event.transport=rabbit",
                        "mdp.event.idempotency.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(
                            org.springframework.amqp.core.AmqpAdmin.class);
                    assertThat(context.getBean(org.springframework.amqp.core.AmqpAdmin.class))
                            .isInstanceOf(RabbitAdmin.class);
                    assertThat(context).hasSingleBean(RabbitEventTransport.class);
                });
    }

    @Test
    void autoConfigurationShouldReuseAmqpAdminInterfaceBean() {
        // Spring Boot 3.5 的 amqpAdmin 工厂方法返回 AmqpAdmin，而不是 RabbitAdmin。
        // 容器中只有该接口类型 Bean 时，运输仍应复用它，不能要求具体 RabbitAdmin。
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        EventCoreAutoConfiguration.class, RabbitEventAutoConfiguration.class))
                .withUserConfiguration(AmqpAdminOnlyConfiguration.class)
                .withPropertyValues("mdp.event.transport=rabbit",
                        "mdp.event.idempotency.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(
                            org.springframework.amqp.core.AmqpAdmin.class);
                    assertThat(context).hasSingleBean(RabbitEventTransport.class);
                });
    }

    /** 仅提供 ConnectionFactory 的测试配置，用于触发 RabbitAdmin 兜底注册分支。 */
    @org.springframework.context.annotation.Configuration
    static class ConnectionFactoryOnlyConfiguration {

        @org.springframework.context.annotation.Bean
        ConnectionFactory connectionFactory() {
            return mock(ConnectionFactory.class);
        }

        @org.springframework.context.annotation.Bean
        RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
            return new RabbitTemplate(connectionFactory);
        }
    }

    /** 只声明 AmqpAdmin 接口类型的配置，复现 Spring Boot 3.5 的 Bean 类型可见性。 */
    @org.springframework.context.annotation.Configuration
    static class AmqpAdminOnlyConfiguration {

        @org.springframework.context.annotation.Bean
        ConnectionFactory connectionFactory() {
            return mock(ConnectionFactory.class);
        }

        @org.springframework.context.annotation.Bean
        RabbitTemplate rabbitTemplate() {
            return mock(RabbitTemplate.class);
        }

        @org.springframework.context.annotation.Bean
        org.springframework.amqp.core.AmqpAdmin amqpAdmin() {
            return mock(org.springframework.amqp.core.AmqpAdmin.class);
        }
    }

    // ---------- 辅助方法 ----------

    private static EventProperties.Consumer groupConsumer(int maxAttempts) {
        EventProperties.Consumer groupConsumer = new EventProperties.Consumer();
        groupConsumer.setMaxAttempts(maxAttempts);
        groupConsumer.setInitialBackoff(Duration.ofMillis(1));
        groupConsumer.setMultiplier(2.0);
        groupConsumer.setMaxBackoff(Duration.ofMillis(2));
        return groupConsumer;
    }

    private static RabbitEventTransport transportWithConsumer(
            EventProperties.Consumer groupConsumer) {
        EventProperties eventProperties = new EventProperties();
        eventProperties.getConsumer().getGroups().put("group-a", groupConsumer);
        return transport(
                mock(RabbitTemplate.class), mock(RabbitAdmin.class),
                mock(ConnectionFactory.class),
                eventProperties, new RabbitEventProperties());
    }

    private static FailingListener proxiedListener(RabbitEventTransport transport,
            EventProperties.Consumer groupConsumer, FailingListener target) {
        org.springframework.aop.framework.ProxyFactory proxyFactory =
                new org.springframework.aop.framework.ProxyFactory(target);
        proxyFactory.addAdvice(transport.buildRetryInterceptor(groupConsumer));
        return (FailingListener) proxyFactory.getProxy();
    }

    private static RabbitEventTransport transport(RabbitTemplate template,
            RabbitAdmin rabbitAdmin, ConnectionFactory connectionFactory) {
        return transport(template, rabbitAdmin, connectionFactory,
                new EventProperties(), new RabbitEventProperties());
    }

    private static RabbitEventTransport transport(RabbitTemplate template,
            RabbitAdmin rabbitAdmin, ConnectionFactory connectionFactory,
            EventProperties eventProperties, RabbitEventProperties rabbitProperties) {
        return new RabbitEventTransport(template, rabbitAdmin, connectionFactory,
                new EventSerializer(), eventProperties, rabbitProperties);
    }

    /**
     * 构造不会真正声明拓扑和启动容器的运输：覆盖两个生命周期钩子，仅计数或抛出指定异常，
     * 保证 start 去重测试全程不连接 RabbitMQ。RabbitAdmin 仍可注入 mock 验证交互。
     */
    private static RabbitEventTransport newNonStartingTransport(RabbitAdmin rabbitAdmin,
            AtomicInteger starts, RuntimeException startFailure) {
        return new RabbitEventTransport(mock(RabbitTemplate.class), rabbitAdmin,
                mock(ConnectionFactory.class), new EventSerializer(),
                new EventProperties(), new RabbitEventProperties()) {
            @Override
            protected void declareTopology(EventSubscription subscription) {
                // 测试不声明任何 Broker 资源
            }

            @Override
            protected void startContainer(SimpleMessageListenerContainer container) {
                starts.incrementAndGet();
                if (startFailure != null) {
                    throw startFailure;
                }
            }
        };
    }

    private static EventSubscription subscription(String group, String eventType, int version) {
        try {
            Method method = TestListener.class.getDeclaredMethod("handle", String.class);
            return new EventSubscription(eventType, version, String.class, group, "",
                    new TestListener(), method);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static EventEnvelope envelope(String eventId, String eventType, String aggregateId) {
        return envelope(eventId, eventType, aggregateId, 1);
    }

    private static EventEnvelope envelope(String eventId, String eventType, String aggregateId,
            int version) {
        return new EventEnvelope(eventId, eventType, version, "test-app", aggregateId,
                Instant.now(), Map.of(), TextNode.valueOf("payload-value"));
    }

    private static Message messageWith(EventEnvelope envelope) {
        byte[] body = new EventSerializer().serialize(envelope);
        return new Message(body, new MessageProperties());
    }

    private static java.util.List<String> readImports() throws Exception {
        String path = "META-INF/spring/org.springframework.boot.autoconfigure"
                + ".AutoConfiguration.imports";
        java.util.List<String> lines = new java.util.ArrayList<>();
        java.util.Enumeration<java.net.URL> resources =
                RabbitEventTransportTest.class.getClassLoader().getResources(path);
        while (resources.hasMoreElements()) {
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(resources.nextElement().openStream(),
                            StandardCharsets.UTF_8))) {
                reader.lines()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .forEach(lines::add);
            }
        }
        return lines;
    }

    /** 仅用于生成订阅反射方法的监听类。 */
    static class TestListener {

        public void handle(String payload) {
        }
    }

    /** 供 AOP 代理重试测试使用的目标接口，参数顺序对齐容器代理的 [Channel, Message]。 */
    interface FailingListener {

        void onMessage(Channel channel, Message message);
    }
}
