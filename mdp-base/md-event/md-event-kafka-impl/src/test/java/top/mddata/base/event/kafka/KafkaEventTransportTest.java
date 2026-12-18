package top.mddata.base.event.kafka;

import com.fasterxml.jackson.databind.node.TextNode;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.classify.BinaryExceptionClassifier;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ExceptionClassifier;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.SendResult;
import top.mddata.base.event.api.NonRetryableEventException;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.SelectedEventTransport;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KafkaEventTransport} 单元测试：全部使用 mock 或未启动的容器对象，
 * 不启动真实 Kafka broker，也不允许任何容器在测试中连接 Kafka。
 */
class KafkaEventTransportTest {

    // ---------- 发送 ----------

    @Test
    @SuppressWarnings("unchecked")
    void sendShouldUseAggregateIdAsKeyAndKeepEventHeadersInBody() throws Exception {
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        SendResult<String, String> result = mock(SendResult.class);
        when(template.send(anyString(), any(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(result));
        KafkaEventTransport transport = newTransport(template, mock(KafkaProperties.class),
                new KafkaEventProperties());

        transport.send(envelope("event-1", "console.msg-send.requested", "99"));

        org.mockito.ArgumentCaptor<String> body =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(template).send(eq("mdp-events"), eq("99"), body.capture());
        EventEnvelope decoded = new EventSerializer()
                .deserialize(body.getValue().getBytes(StandardCharsets.UTF_8));
        assertThat(decoded.eventId()).isEqualTo("event-1");
        assertThat(decoded.eventType()).isEqualTo("console.msg-send.requested");
        assertThat(decoded.aggregateId()).isEqualTo("99");
    }

    @Test
    void typeShouldBeKafkaAndRemoteShouldBeTrue() {
        KafkaEventTransport transport = newTransport(
                mockKafkaTemplate(), mock(KafkaProperties.class), new KafkaEventProperties());

        assertThat(transport.type()).isEqualTo("kafka");
        assertThat(transport.remote()).isTrue();
    }

    @Test
    void sendFailureShouldWrapSafeIllegalStateExceptionWithoutCauseOrSensitiveMessage() {
        KafkaTemplate<String, String> template = mockKafkaTemplate();
        // 模拟 Broker 异常 message 含地址与凭证：严禁透传到运输异常中
        RuntimeException brokerFailure =
                new RuntimeException("连接 secret-host:9092 失败，token=s3cr3t");
        CompletableFuture<SendResult<String, String>> future = new CompletableFuture<>();
        future.completeExceptionally(brokerFailure);
        when(template.send(anyString(), any(), anyString())).thenReturn(future);
        KafkaEventTransport transport = newTransport(template, mock(KafkaProperties.class),
                new KafkaEventProperties());

        assertThatThrownBy(() -> transport.send(
                envelope("event-2", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-2")
                .hasMessageContaining("ExecutionException")
                .hasMessageNotContaining("secret-host")
                .hasMessageNotContaining("s3cr3t")
                .hasMessageNotContaining("token")
                .hasNoCause();
    }

    @Test
    void sendTimeoutShouldWrapSafeIllegalStateException() {
        KafkaTemplate<String, String> template = mockKafkaTemplate();
        when(template.send(anyString(), any(), anyString()))
                .thenReturn(new CompletableFuture<>());
        KafkaEventProperties kafkaProperties = new KafkaEventProperties();
        kafkaProperties.setSendTimeout(Duration.ofMillis(30));
        KafkaEventTransport transport = newTransport(template, mock(KafkaProperties.class),
                kafkaProperties);

        assertThatThrownBy(() -> transport.send(
                envelope("event-3", "console.msg-send.requested", "99")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("event-3")
                .hasMessageContaining("TimeoutException")
                .hasNoCause();
    }

    // ---------- 消费过滤 ----------

    @Test
    @SuppressWarnings("unchecked")
    void listenerShouldOnlyInvokeHandlerForMatchingEventTypeAndVersion() throws Exception {
        KafkaEventTransport transport = newTransport(
                mockKafkaTemplate(), mock(KafkaProperties.class), new KafkaEventProperties());
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);
        AtomicInteger calls = new AtomicInteger();
        EventHandler handler = envelope -> calls.incrementAndGet();
        MessageListener<String, String> listener =
                transport.createMessageListener(subscription, handler);

        listener.onMessage(recordWith(envelope("event-4", "other.event", "99")));
        assertThatThrownBy(() -> listener.onMessage(recordWith(
                envelope("event-5", "console.msg-send.requested", "99", 2))))
                .isInstanceOf(NonRetryableEventException.class);
        assertThat(calls).hasValue(0);

        listener.onMessage(recordWith(
                envelope("event-6", "console.msg-send.requested", "99")));
        assertThat(calls).hasValue(1);
    }

    @Test
    void listenerShouldPropagateHandlerExceptionWithoutPrintingPayload() {
        KafkaEventTransport transport = newTransport(
                mockKafkaTemplate(), mock(KafkaProperties.class), new KafkaEventProperties());
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);
        IllegalStateException businessFailure = new IllegalStateException("订单状态非法");
        MessageListener<String, String> listener = transport.createMessageListener(
                subscription, envelope -> {
                    throw businessFailure;
                });

        // handler 异常必须原样抛给 Spring Kafka，由错误处理器决定重试或死信
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.onMessage(
                        recordWith(envelope("event-7", "console.msg-send.requested", "99"))))
                .isSameAs(businessFailure);
    }

    // ---------- 消费容器配置（不 start，不连接 Kafka） ----------

    @Test
    void buildContainerShouldApplyGroupIdRecordAckConcurrencyAndDltErrorHandler() {
        EventProperties eventProperties = new EventProperties();
        EventProperties.Consumer groupConsumer = new EventProperties.Consumer();
        groupConsumer.setConcurrency(2);
        groupConsumer.setMaxAttempts(4);
        groupConsumer.setInitialBackoff(Duration.ofMillis(200));
        eventProperties.getConsumer().getGroups().put("group-a", groupConsumer);
        KafkaEventTransport transport = newTransport(mockKafkaTemplate(),
                new KafkaProperties(), eventProperties, new KafkaEventProperties());

        ConcurrentMessageListenerContainer<String, String> container = transport.buildContainer(
                subscription("group-a", "console.msg-send.requested", 1), envelope -> { });
        try {
            ContainerProperties properties = container.getContainerProperties();
            assertThat(properties.getGroupId()).isEqualTo("group-a");
            assertThat(properties.getAckMode()).isEqualTo(ContainerProperties.AckMode.RECORD);
            assertThat(container.getConcurrency()).isEqualTo(2);
            assertThat(container.getCommonErrorHandler())
                    .isInstanceOf(DefaultErrorHandler.class);
            assertThat(properties.getMessageListener()).isNotNull();
        } finally {
            // 容器从未 start，stop 为无操作，仅保证测试不留生命周期状态
            container.stop();
        }
    }

    @Test
    void consumerPropertiesShouldForceDisableAutoCommitEvenWhenYamlEnablesIt() {
        KafkaProperties springKafkaProperties = new KafkaProperties();
        // 即使用户在 spring.kafka.consumer 中误开自动提交，也必须被强制覆盖
        springKafkaProperties.getConsumer().setEnableAutoCommit(true);
        KafkaEventTransport transport = newTransport(mockKafkaTemplate(),
                springKafkaProperties, new KafkaEventProperties());

        Map<String, Object> props = transport.buildConsumerProperties();

        assertThat(props.get(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG)).isEqualTo(false);
        assertThat(props.get(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG))
                .isEqualTo(StringDeserializer.class);
        assertThat(props.get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG))
                .isEqualTo(StringDeserializer.class);
    }

    @Test
    void errorHandlerShouldSendPoisonAndPermanentErrorsDirectlyToDltWithoutRetry()
            throws Exception {
        EventProperties eventProperties = new EventProperties();
        EventProperties.Consumer groupConsumer = new EventProperties.Consumer();
        groupConsumer.setMaxAttempts(5);
        eventProperties.getConsumer().getGroups().put("group-a", groupConsumer);
        KafkaEventTransport transport = newTransport(mockKafkaTemplate(),
                new KafkaProperties(), eventProperties, new KafkaEventProperties());

        DefaultErrorHandler handler = transport.createErrorHandler("group-a");

        // 毒消息（信封无法解析）与业务显式永久失败不做有界重试，直接交 DLT
        assertThat(isRetryable(handler, new EventSerializationException("毒消息"))).isFalse();
        assertThat(isRetryable(handler, new NonRetryableEventException("永久错误"))).isFalse();
        // 普通业务异常仍按消费组配置有界重试
        assertThat(isRetryable(handler, new RuntimeException("普通错误"))).isTrue();
    }

    @Test
    void deadLetterDestinationShouldFollowFrameworkConventionWithTopicDashDlt() {
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>("mdp-events", 3, 0L, "99", "{}");

        TopicPartition destination = KafkaEventTransport.dltDestinationResolver()
                .apply(record, new RuntimeException("普通错误"));

        assertThat(destination.topic()).isEqualTo("mdp-events-dlt");
        assertThat(destination.partition()).isEqualTo(3);
    }

    // ---------- start 去重与竞态 ----------

    @Test
    void startShouldDeduplicateSameSubscriptionAndRegisterContainerBeforeStarting() {
        AtomicInteger starts = new AtomicInteger();
        KafkaEventTransport transport = newNonStartingTransport(starts, null);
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
    void whenContainerStartFailsContainerStaysRegisteredAndStopRemainsSafe() {
        // startContainer 钩子模拟容器启动失败：容器已先登记，stop 必须能幂等回收
        KafkaEventTransport transport = newNonStartingTransport(
                new AtomicInteger(), new RuntimeException("模拟容器启动失败"));
        EventSubscription subscription =
                subscription("group-a", "console.msg-send.requested", 1);

        assertThatThrownBy(() -> transport.start(subscription, envelope -> { }))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("模拟容器启动失败");
        assertThat(transport.registeredContainerCount()).isEqualTo(1);

        // 未成功启动的容器也要能被安全关闭，stop 不向外抛且清空登记
        transport.stop();
        assertThat(transport.registeredContainerCount()).isZero();
        transport.stop();
    }

    // ---------- stop 幂等 ----------

    @Test
    void stopShouldBeIdempotentWhenNeverStartedAndWhenCalledRepeatedly() {
        KafkaEventTransport transport = newTransport(
                mockKafkaTemplate(), mock(KafkaProperties.class), new KafkaEventProperties());

        transport.stop();
        transport.stop();
    }

    // ---------- 配置默认值 ----------

    @Test
    void kafkaEventPropertiesShouldUseDefaultTopicAndSendTimeout() {
        KafkaEventProperties properties = new KafkaEventProperties();

        assertThat(properties.getTopic()).isEqualTo("mdp-events");
        assertThat(properties.getSendTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    // ---------- 自动装配 ----------

    @Test
    void autoConfigurationShouldRegisterKafkaTransportAndImportsFile() throws Exception {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class,
                        EventCoreAutoConfiguration.class, KafkaEventAutoConfiguration.class))
                // 本用例只验证装配，不引入 md-event-idempotent-redis 的 Guard
                .withPropertyValues("mdp.event.idempotency.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(KafkaEventTransport.class);
                    SelectedEventTransport selected = context.getBean(SelectedEventTransport.class);
                    assertThat(selected.type()).isEqualTo("kafka");
                    assertThat(selected.remote()).isTrue();
                });

        assertThat(readImports()).contains(KafkaEventAutoConfiguration.class.getName());
        assertThat(KafkaEventAutoConfiguration.class)
                .hasAnnotation(org.springframework.boot.autoconfigure.AutoConfiguration.class);
    }

    // ---------- 辅助方法 ----------

    private static KafkaEventTransport newTransport(KafkaTemplate<String, String> template,
            KafkaProperties springKafkaProperties, KafkaEventProperties kafkaEventProperties) {
        return newTransport(template, springKafkaProperties,
                new EventProperties(), kafkaEventProperties);
    }

    private static KafkaEventTransport newTransport(KafkaTemplate<String, String> template,
            KafkaProperties springKafkaProperties, EventProperties eventProperties,
            KafkaEventProperties kafkaEventProperties) {
        return new KafkaEventTransport(template, springKafkaProperties, new EventSerializer(),
                eventProperties, kafkaEventProperties);
    }

    /**
     * 构造不会真正启动容器的运输：覆盖 startContainer 钩子，仅计数或抛出指定异常，
     * 保证 start 去重测试全程不连接 Kafka。spring.kafka 配置用真实对象，
     * 因为 start 会构建消费者属性 Map，mock 对象的 buildConsumerProperties 返回 null。
     */
    private static KafkaEventTransport newNonStartingTransport(AtomicInteger starts,
            RuntimeException startFailure) {
        return new KafkaEventTransport(mockKafkaTemplate(), new KafkaProperties(),
                new EventSerializer(), new EventProperties(), new KafkaEventProperties()) {
            @Override
            protected void startContainer(
                    ConcurrentMessageListenerContainer<String, String> container) {
                starts.incrementAndGet();
                if (startFailure != null) {
                    throw startFailure;
                }
            }
        };
    }

    /**
     * 读取 Spring Kafka 错误处理器内部的异常分类：true 表示可重试，false 表示不可重试。
     * classifier 是 ExceptionClassifier 的私有字段，测试通过反射读取，不依赖其实现细节之外的行为。
     */
    private static boolean isRetryable(DefaultErrorHandler handler, Throwable failure)
            throws Exception {
        Field field = ExceptionClassifier.class.getDeclaredField("classifier");
        field.setAccessible(true);
        BinaryExceptionClassifier classifier = (BinaryExceptionClassifier) field.get(handler);
        return classifier.classify(failure);
    }

    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, String> mockKafkaTemplate() {
        return mock(KafkaTemplate.class);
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

    @SuppressWarnings("unchecked")
    private static ConsumerRecord<String, String> recordWith(EventEnvelope envelope) {
        ConsumerRecord<String, String> record = mock(ConsumerRecord.class);
        String body = new String(new EventSerializer().serialize(envelope), StandardCharsets.UTF_8);
        when(record.value()).thenReturn(body);
        return record;
    }

    private static java.util.List<String> readImports() throws Exception {
        String path = "META-INF/spring/org.springframework.boot.autoconfigure"
                + ".AutoConfiguration.imports";
        java.util.List<String> lines = new java.util.ArrayList<>();
        java.util.Enumeration<java.net.URL> resources =
                KafkaEventTransportTest.class.getClassLoader().getResources(path);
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
