package top.mddata.base.event.rocketmq;

import com.fasterxml.jackson.databind.node.TextNode;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.test.util.ReflectionTestUtils;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.subscription.EventSubscription;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RocketmqEventTransport} 单元测试：全部使用 mock 或未启动的客户端对象，
 * 不连接真实 NameServer / Broker。
 */
class RocketmqEventTransportTest {

    /** 测试专用 NameServer 地址，仅存在于测试内存对象中，不落任何配置文件。 */
    private static final String NAME_SERVER = "test-nameserver:9876";

    // ---------- tag 规范化与消息构造 ----------

    @Test
    void messageShouldContainNormalizedTagAndAggregateKey() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());

        Message message = transport.toMessage(
                envelope("event-1", "console.msg-send.requested", "99"));

        assertThat(message.getTopic()).isEqualTo("mdp-events");
        assertThat(message.getTags()).isEqualTo("console_msg_send_requested");
        assertThat(message.getKeys()).isEqualTo("99");
        assertThat(new String(message.getBody(), StandardCharsets.UTF_8)).contains("event-1");
    }

    @Test
    void tagShouldReplaceNonAlnumCharsWithUnderscore() {
        assertThat(RocketmqEventTransport.tag("console.msg-send.requested"))
                .isEqualTo("console_msg_send_requested");
        assertThat(RocketmqEventTransport.tag("a.b_c-d")).isEqualTo("a_b_c_d");
        assertThat(RocketmqEventTransport.tag("中文事件")).isEqualTo("____");
    }

    // ---------- nameServer 校验 ----------

    @Test
    void blankNameServerShouldFailWithConfigurationHint() {
        RocketmqEventProperties properties = properties();
        properties.setNameServer(" ");

        assertThatThrownBy(() -> transport(new EventProperties(), properties).checkNameServer())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mdp.event.rocketmq.name-server");
    }

    @Test
    void nullNameServerShouldFailBeforeAnyClientCreated() {
        RocketmqEventProperties properties = properties();
        properties.setNameServer(null);

        assertThatThrownBy(() -> transport(new EventProperties(), properties).checkNameServer())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mdp.event.rocketmq.name-server");
    }

    // ---------- 默认值与类型标识 ----------

    @Test
    void propertiesShouldUseDocumentedDefaults() {
        RocketmqEventProperties properties = new RocketmqEventProperties();

        assertThat(properties.getNameServer()).isNull();
        assertThat(properties.getTopic()).isEqualTo("mdp-events");
        assertThat(properties.getProducerGroup()).isEqualTo("mdp-event-producer");
        assertThat(properties.getSendTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void typeShouldBeRocketmqAndRemoteShouldBeTrue() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());

        assertThat(transport.type()).isEqualTo("rocketmq");
        assertThat(transport.remote()).isTrue();
    }

    // ---------- 懒启动发送 ----------

    @Test
    void sendShouldLazilyStartProducerOnceWithConfiguredValues() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        when(producer.send(any(Message.class), anyLong())).thenReturn(okResult());
        AtomicInteger created = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        RocketmqEventTransport transport = new RocketmqEventTransport(new EventSerializer(),
                new EventProperties(), properties()) {
            @Override
            protected DefaultMQProducer createProducer() {
                created.incrementAndGet();
                return producer;
            }

            @Override
            protected void startProducer(DefaultMQProducer p) {
                started.incrementAndGet();
            }
        };
        assertThat(created).hasValue(0);
        assertThat(started).hasValue(0);

        transport.send(envelope("event-1", "console.msg-send.requested", "99"));
        transport.send(envelope("event-2", "console.msg-send.requested", "99"));

        assertThat(created).hasValue(1);
        assertThat(started).hasValue(1);
        verify(producer).setNamesrvAddr(NAME_SERVER);
        verify(producer).setProducerGroup("mdp-event-producer");
        verify(producer).setSendMsgTimeout(10000);
        verify(producer, times(2)).send(any(Message.class), eq(10000L));
    }

    @Test
    void sendShouldThrowSafeExceptionWhenStatusIsNotSendOk() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        SendResult flushTimeout = new SendResult();
        flushTimeout.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT);
        when(producer.send(any(Message.class), anyLong())).thenReturn(flushTimeout);
        RocketmqEventTransport transport = transportWithProducer(producer);

        assertThatThrownBy(() -> transport.send(
                envelope("event-3", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-3")
                .hasMessageContaining("FLUSH_DISK_TIMEOUT");
    }

    @Test
    void sendFailureShouldWrapSafeExceptionWithoutCauseOrSensitiveMessage() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        // 模拟客户端异常 message 含 NameServer 地址与凭证：严禁透传到运输异常
        when(producer.send(any(Message.class), anyLong())).thenThrow(
                new RuntimeException("namesrv secret-host:9876 token=s3cr3t"));
        RocketmqEventTransport transport = transportWithProducer(producer);

        assertThatThrownBy(() -> transport.send(
                envelope("event-4", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-4")
                .hasMessageContaining("RuntimeException")
                .hasMessageNotContaining("s3cr3t")
                .hasMessageNotContaining("secret-host");
    }

    @Test
    void producerStartFailureShouldShutdownCreatedInstanceAndRecover() throws Exception {
        DefaultMQProducer first = mock(DefaultMQProducer.class);
        DefaultMQProducer second = mock(DefaultMQProducer.class);
        AtomicInteger created = new AtomicInteger();
        List<DefaultMQProducer> createdProducers = new ArrayList<>();
        when(second.send(any(Message.class), anyLong())).thenReturn(okResult());
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), new EventProperties(), properties()) {
            @Override
            protected DefaultMQProducer createProducer() {
                createdProducers.add(created.incrementAndGet() == 1 ? first : second);
                return createdProducers.get(createdProducers.size() - 1);
            }

            @Override
            protected void startProducer(DefaultMQProducer p) throws Exception {
                if (p == first) {
                    // 模拟客户端异常 message 含 NameServer 地址
                    throw new IllegalStateException("connect to namesrv failed: "
                            + NAME_SERVER + " ak=secret-ak");
                }
                p.start();
            }
        };

        assertThatThrownBy(() -> transport.send(
                envelope("event-10", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-10")
                .hasMessageNotContaining("secret-ak");
        // 启动失败必须关闭本次创建的实例，避免 MQClientInstance/线程泄漏
        verify(first).shutdown();
        verify(second, times(0)).shutdown();

        // 引用已清空，下一次发送重建生产者并成功
        transport.send(envelope("event-11", "console.msg-send.requested", "99"));
        assertThat(created).hasValue(2);
        verify(second).start();
        verify(second).send(any(Message.class), eq(10000L));
    }

    // ---------- start：去重、配置映射与可恢复失败 ----------

    @Test
    void startShouldConfigureConsumerAndRejectDuplicateStart() throws Exception {
        DefaultMQPushConsumer consumer = mock(DefaultMQPushConsumer.class);
        RocketmqEventTransport transport = transportWithConsumer(
                consumer, groupConfig(), null);

        transport.start(subscription("msg-task", "console.msg-send.requested", 1),
                event -> {
                });
        // 真实 RocketMQ 约束同一 group 的订阅必须一致，这里用不同 group 验证多次启动
        transport.start(subscription("other-task", "other.event", 1), event -> {
        });

        // 同一消费者 mock 被两个订阅复用，公共配置应逐次设置
        verify(consumer, times(2)).setNamesrvAddr(NAME_SERVER);
        // msg-task 并发度 3；other-task 走默认并发度 1
        verify(consumer).setConsumeThreadMin(3);
        verify(consumer).setConsumeThreadMax(3);
        verify(consumer).setConsumeThreadMin(1);
        verify(consumer).setConsumeThreadMax(1);
        // 两个 group 默认 maxAttempts 均为 3 → maxReconsumeTimes 均为 2
        verify(consumer, times(2)).setMaxReconsumeTimes(2);
        verify(consumer, times(2)).start();
        // 订阅表达式与发送侧共用同一 tag 规范化方法
        verify(consumer).subscribe("mdp-events", "console_msg_send_requested");
        verify(consumer).subscribe("mdp-events", "other_event");
        assertThatThrownBy(() -> transport.start(
                subscription("msg-task", "console.msg-send.requested", 1), event -> {
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }

    @Test
    void startFailureShouldRollbackAndAllowRestart() throws Exception {
        DefaultMQPushConsumer consumer = mock(DefaultMQPushConsumer.class);
        AtomicInteger started = new AtomicInteger();
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), new EventProperties(), properties()) {
            @Override
            protected DefaultMQPushConsumer createConsumer(String group) {
                return consumer;
            }

            @Override
            protected void startConsumer(DefaultMQPushConsumer c) {
                if (started.incrementAndGet() == 1) {
                    // 模拟客户端异常 message 含 NameServer 地址
                    throw new IllegalStateException("connect to namesrv failed: "
                            + NAME_SERVER + " ak=secret-ak");
                }
            }
        };
        EventSubscription subscription = subscription("msg-task", "console.msg-send.requested", 1);

        assertThatThrownBy(() -> transport.start(subscription, event -> {
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("msg-task")
                .hasMessageNotContaining("secret-ak");
        // 失败后无残留消费者，同一订阅可重新 start
        assertThat(transport.registeredConsumerCount()).isZero();
        verify(consumer).shutdown();

        transport.start(subscription, event -> {
        });
        assertThat(started).hasValue(2);
        assertThat(transport.registeredConsumerCount()).isEqualTo(1);
    }

    @Test
    void startShouldRejectBlankNameServerWithoutCreatingConsumer() {
        RocketmqEventProperties properties = properties();
        properties.setNameServer(" ");
        DefaultMQPushConsumer consumer = mock(DefaultMQPushConsumer.class);
        RocketmqEventTransport transport = transportWithConsumer(
                consumer, new EventProperties(), properties, null);

        assertThatThrownBy(() -> transport.start(
                subscription("msg-task", "console.msg-send.requested", 1), event -> {
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mdp.event.rocketmq.name-server");
        assertThat(transport.registeredConsumerCount()).isZero();
    }

    @Test
    void startShouldRejectTagNormalizationConflictBeforeCreatingConsumer() throws Exception {
        AtomicInteger created = new AtomicInteger();
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), new EventProperties(), properties()) {
            @Override
            protected DefaultMQPushConsumer createConsumer(String group) {
                created.incrementAndGet();
                return mock(DefaultMQPushConsumer.class);
            }

            @Override
            protected void startConsumer(DefaultMQPushConsumer c) {
            }
        };
        // console.msg-send.requested 与 console/msg/send/requested 归一化为同一 tag
        transport.start(subscription("msg-task", "console.msg-send.requested", 1),
                event -> {
                });

        assertThatThrownBy(() -> transport.start(
                subscription("other-task", "console/msg/send/requested", 1), event -> {
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("归一化冲突")
                .hasMessageContaining("console.msg-send.requested")
                .hasMessageContaining("console/msg/send/requested");
        // 冲突订阅未创建任何客户端，先前订阅不受影响，且可继续正常启动
        assertThat(created).hasValue(1);
        assertThat(transport.registeredConsumerCount()).isEqualTo(1);
        transport.start(subscription("third-task", "console.msg-send.requested", 1),
                event -> {
                });
        assertThat(created).hasValue(2);
        assertThat(transport.registeredConsumerCount()).isEqualTo(2);
    }

    @Test
    void startShouldAllowSameEventTypeAcrossDifferentGroups() throws Exception {
        RocketmqEventTransport transport = transportWithConsumer(
                mock(DefaultMQPushConsumer.class), groupConfig(), null);

        transport.start(subscription("msg-task", "console.msg-send.requested", 1),
                event -> {
                });
        transport.start(subscription("other-task", "console.msg-send.requested", 1),
                event -> {
                });

        assertThat(transport.registeredConsumerCount()).isEqualTo(2);
    }

    @Test
    void startShouldFailFastWhenConcurrencyIsNotPositive() throws Exception {
        EventProperties eventProperties = new EventProperties();
        EventProperties.Consumer consumer = new EventProperties.Consumer();
        consumer.setConcurrency(0);
        eventProperties.getConsumer().getGroups().put("msg-task", consumer);
        AtomicInteger created = new AtomicInteger();
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), eventProperties, properties()) {
            @Override
            protected DefaultMQPushConsumer createConsumer(String group) {
                created.incrementAndGet();
                return mock(DefaultMQPushConsumer.class);
            }

            @Override
            protected void startConsumer(DefaultMQPushConsumer c) {
            }
        };

        assertThatThrownBy(() -> transport.start(
                subscription("msg-task", "console.msg-send.requested", 1), event -> {
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mdp.event.consumer.groups[msg-task].concurrency");
        // 配置校验在创建客户端之前完成
        assertThat(created).hasValue(0);
        assertThat(transport.registeredConsumerCount()).isZero();
    }

    // ---------- 监听器 ----------

    @Test
    void listenerShouldConsumeMatchingEvent() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        List<EventEnvelope> handled = new ArrayList<>();
        MessageListenerConcurrently listener = transport.createMessageListener(
                subscription("msg-task", "console.msg-send.requested", 1),
                envelope -> handled.add(envelope));

        ConsumeConcurrentlyStatus status = listener.consumeMessage(
                List.of(messageExt("event-5", "console.msg-send.requested", "99", 1)),
                new ConsumeConcurrentlyContext(null));

        assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        assertThat(handled).hasSize(1);
        assertThat(handled.get(0).eventId()).isEqualTo("event-5");
    }

    @Test
    void listenerShouldNotAckVersionMismatch() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        List<EventEnvelope> handled = new ArrayList<>();
        MessageListenerConcurrently listener = transport.createMessageListener(
                subscription("msg-task", "console.msg-send.requested", 1),
                envelope -> handled.add(envelope));

        ConsumeConcurrentlyStatus status = listener.consumeMessage(
                List.of(messageExt("event-6", "console.msg-send.requested", "99", 2)),
                new ConsumeConcurrentlyContext(null));

        assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
        assertThat(handled).isEmpty();
    }

    @Test
    void listenerShouldNotAckEventTypeMismatch() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        List<EventEnvelope> handled = new ArrayList<>();
        MessageListenerConcurrently listener = transport.createMessageListener(
                subscription("msg-task", "console.msg-send.requested", 1),
                envelope -> handled.add(envelope));

        ConsumeConcurrentlyStatus status = listener.consumeMessage(
                List.of(messageExt("event-7", "other.event", "99", 1)),
                new ConsumeConcurrentlyContext(null));

        assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
        assertThat(handled).isEmpty();
    }

    @Test
    void listenerShouldRequeueOnHandlerFailure() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        EventHandler failingHandler = envelope -> {
            throw new IllegalStateException("业务异常：payload 数据库连接串 sk=secret-sk");
        };
        MessageListenerConcurrently listener = transport.createMessageListener(
                subscription("msg-task", "console.msg-send.requested", 1), failingHandler);

        ConsumeConcurrentlyStatus status = listener.consumeMessage(
                List.of(messageExt("event-8", "console.msg-send.requested", "99", 1)),
                new ConsumeConcurrentlyContext(null));

        assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
    }

    @Test
    void listenerShouldRequeueOnSerializationFailure() {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        MessageListenerConcurrently listener = transport.createMessageListener(
                subscription("msg-task", "console.msg-send.requested", 1),
                envelope -> {
                });
        MessageExt poison = new MessageExt();
        poison.setBody("not-json-with-token=s3cr3t".getBytes(StandardCharsets.UTF_8));

        ConsumeConcurrentlyStatus status = listener.consumeMessage(
                List.of(poison), new ConsumeConcurrentlyContext(null));

        assertThat(status).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
    }

    // ---------- stop ----------

    @Test
    void stopShouldShutdownConsumersAndProducerIdempotently() throws Exception {
        DefaultMQPushConsumer consumer = mock(DefaultMQPushConsumer.class);
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        when(producer.send(any(Message.class), anyLong())).thenReturn(okResult());
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), new EventProperties(), properties()) {
            @Override
            protected DefaultMQPushConsumer createConsumer(String group) {
                return consumer;
            }

            @Override
            protected void startConsumer(DefaultMQPushConsumer c) {
            }

            @Override
            protected DefaultMQProducer createProducer() {
                return producer;
            }

            @Override
            protected void startProducer(DefaultMQProducer p) {
            }
        };
        transport.start(subscription("msg-task", "console.msg-send.requested", 1),
                event -> {
                });
        transport.send(envelope("event-9", "console.msg-send.requested", "99"));

        transport.stop();
        transport.stop();

        verify(consumer, times(1)).shutdown();
        verify(producer, times(1)).shutdown();
    }

    // ---------- 自动配置 ----------

    @Test
    void autoConfigurationShouldDeclareRocketmqTransport() throws Exception {
        assertThat(RocketmqEventAutoConfiguration.class)
                .hasAnnotation(AutoConfiguration.class);
        assertThat(readImports()).contains(RocketmqEventAutoConfiguration.class.getName());

        ConditionalOnClass conditionalOnClass =
                RocketmqEventAutoConfiguration.class.getAnnotation(ConditionalOnClass.class);
        assertThat(conditionalOnClass).isNotNull();
        assertThat(conditionalOnClass.value()).contains(DefaultMQProducer.class);
    }

    @Test
    void shouldAttachAclHookToProducerAndConsumerWhenCredentialsConfigured() {
        RocketmqEventProperties properties = properties();
        properties.setAccessKey("test-access-key");
        properties.setSecretKey("test-secret-key");
        assertThat(properties.toString()).doesNotContain("test-secret-key");
        RocketmqEventTransport transport = transport(new EventProperties(), properties);

        DefaultMQProducer producer = transport.createProducer();
        Object producerImpl = ReflectionTestUtils.getField(producer, "defaultMQProducerImpl");
        assertThat(ReflectionTestUtils.getField(producerImpl, "rpcHook"))
                .isInstanceOf(AclClientRPCHook.class);

        DefaultMQPushConsumer consumer = transport.createConsumer("group-a");
        Object consumerImpl = ReflectionTestUtils.getField(consumer, "defaultMQPushConsumerImpl");
        assertThat(ReflectionTestUtils.getField(consumerImpl, "rpcHook"))
                .isInstanceOf(AclClientRPCHook.class);
    }

    @Test
    void shouldFailFastWhenOnlyOneAclCredentialConfigured() {
        RocketmqEventProperties properties = properties();
        properties.setAccessKey("test-access-key");

        assertThatThrownBy(() -> transport(new EventProperties(), properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("access-key")
                .hasMessageContaining("secret-key");
    }

    @Test
    void buildConsumerShouldNormalizeIllegalCharactersInGroup() throws Exception {
        RocketmqEventTransport transport = transport(new EventProperties(), properties());
        EventSubscription subscription = subscription(
                "workbench.login-log", "workbench.login.recorded", 1);

        DefaultMQPushConsumer consumer = transport.buildConsumer(subscription, envelope -> { });

        assertThat(consumer.getConsumerGroup()).isEqualTo("workbench_login-log");
    }

    @Test
    void startShouldRejectDifferentGroupsThatCollapseToSameNormalizedName() throws Exception {
        RocketmqEventTransport transport = new RocketmqEventTransport(
                new EventSerializer(), new EventProperties(), properties()) {
            @Override
            protected void startConsumer(DefaultMQPushConsumer consumer) {
                // 不连接 Broker，仅验证启动前的 group 冲突检测
            }
        };
        EventSubscription first = subscription("group.a", "event.first", 1);
        EventSubscription second = subscription("group_a", "event.second", 1);
        transport.start(first, envelope -> { });

        assertThatThrownBy(() -> transport.start(second, envelope -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("消费组规范化冲突");
        transport.stop();
    }

    // ---------- 辅助方法 ----------

    private static RocketmqEventProperties properties() {
        RocketmqEventProperties properties = new RocketmqEventProperties();
        properties.setNameServer(NAME_SERVER);
        return properties;
    }

    private static RocketmqEventTransport transport(EventProperties eventProperties,
            RocketmqEventProperties properties) {
        return new RocketmqEventTransport(new EventSerializer(), eventProperties, properties);
    }

    private static RocketmqEventTransport transportWithProducer(DefaultMQProducer producer) {
        return new RocketmqEventTransport(new EventSerializer(), new EventProperties(),
                properties()) {
            @Override
            protected DefaultMQProducer createProducer() {
                return producer;
            }

            @Override
            protected void startProducer(DefaultMQProducer p) {
            }
        };
    }

    private static RocketmqEventTransport transportWithConsumer(
            DefaultMQPushConsumer consumer, EventProperties eventProperties,
            RuntimeException startFailure) {
        return transportWithConsumer(consumer, eventProperties, properties(), startFailure);
    }

    private static RocketmqEventTransport transportWithConsumer(
            DefaultMQPushConsumer consumer, EventProperties eventProperties,
            RocketmqEventProperties properties, RuntimeException startFailure) {
        return new RocketmqEventTransport(new EventSerializer(), eventProperties, properties) {
            @Override
            protected DefaultMQPushConsumer createConsumer(String group) {
                return consumer;
            }

            @Override
            protected void startConsumer(DefaultMQPushConsumer c) throws Exception {
                if (startFailure != null) {
                    throw startFailure;
                }
                c.start();
            }
        };
    }

    /** 指定消费组并发度 3、maxAttempts 3，验证映射为 consumeThread 与 maxReconsumeTimes。 */
    private static EventProperties groupConfig() {
        EventProperties eventProperties = new EventProperties();
        EventProperties.Consumer consumer = new EventProperties.Consumer();
        consumer.setConcurrency(3);
        consumer.setMaxAttempts(3);
        eventProperties.getConsumer().getGroups().put("msg-task", consumer);
        return eventProperties;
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

    private static EventEnvelope envelope(String eventId, String eventType,
            String aggregateId) {
        return envelope(eventId, eventType, aggregateId, 1);
    }

    private static EventEnvelope envelope(String eventId, String eventType,
            String aggregateId, int version) {
        return new EventEnvelope(eventId, eventType, version, "test-app", aggregateId,
                java.time.Instant.now(), Map.of(), TextNode.valueOf("payload-value"));
    }

    private static MessageExt messageExt(String eventId, String eventType,
            String aggregateId, int version) {
        MessageExt messageExt = new MessageExt();
        messageExt.setBody(new EventSerializer()
                .serialize(envelope(eventId, eventType, aggregateId, version)));
        messageExt.setTopic("mdp-events");
        messageExt.setKeys(aggregateId);
        return messageExt;
    }

    private static SendResult okResult() {
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        return result;
    }

    private static List<String> readImports() throws Exception {
        String path = "META-INF/spring/org.springframework.boot.autoconfigure"
                + ".AutoConfiguration.imports";
        List<String> lines = new ArrayList<>();
        java.util.Enumeration<java.net.URL> resources =
                RocketmqEventTransportTest.class.getClassLoader().getResources(path);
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
}
