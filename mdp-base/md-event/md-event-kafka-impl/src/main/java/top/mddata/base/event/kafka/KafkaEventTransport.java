package top.mddata.base.event.kafka;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.util.backoff.FixedBackOff;
import top.mddata.base.event.api.NonRetryableEventException;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.consume.EventProcessingException;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.EventTransport;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * 基于 Spring Kafka 的跨进程事件运输。
 *
 * <p>发送侧将信封 JSON 作为消息体、aggregateId 作为 key 发送到统一 Topic，
 * 并同步等待 Broker 应答；消费侧为每个订阅创建独立的
 * {@link ConcurrentMessageListenerContainer}，消费组取订阅的 group，
 * 共享 Topic 中 eventType 不同的消息正常过滤并提交位点；同 eventType 但版本不同的消息进入 DLT。</p>
 *
 * <p>安全约定：Kafka 客户端异常的 message/cause 可能携带 payload、token 或
 * Broker 连接凭证，因此发送异常一律转换为只含 eventId 与 errorType、无 cause 的
 * {@link IllegalStateException}；消费侧不打印任何消息内容，handler 异常原样抛给
 * Spring Kafka，由 {@link DefaultErrorHandler} 按消费组配置做有界重试，耗尽后进入
 * {@code <topic>-dlt} 死信 Topic（默认 {@code mdp-events-dlt}）。</p>
 *
 * <p>投递语义为 at-least-once：{@code send-timeout} 超时只代表客户端在限定时间内
 * 未收到 Broker 应答，并不等于消息未写入，Broker 端可能已落盘，生产者/消费者重启
 * 也可能导致重复投递。运输层不做发送去重，消费端必须依赖 eventId+group 的消费防重
 * （md-event-idempotent-redis）保证幂等，不能把发送成功/超时当作 exactly-once。</p>
 *
 * <p>生命周期：本类不注册 JVM 关闭钩子，容器关闭由核心模块
 * {@code EventSubscriptionRegistrar}（DisposableBean）在 Spring 容器销毁时调用
 * {@code SelectedEventTransport.stop()} 统一完成，stop 本身保持幂等。</p>
 */
public class KafkaEventTransport implements EventTransport {

    /** 运输类型标识，对应 mdp.event.transport=kafka。 */
    public static final String TYPE = "kafka";

    /** 死信 Topic 后缀，遵循 spring-kafka 默认惯例：原 Topic 追加 {@code -dlt}。 */
    static final String DLT_SUFFIX = "-dlt";

    private static final Logger log = LoggerFactory.getLogger(KafkaEventTransport.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaProperties springKafkaProperties;
    private final EventSerializer serializer;
    private final EventProperties eventProperties;
    private final KafkaEventProperties eventKafkaProperties;

    /** 每个订阅对应一个独立容器，stop 时逐个关闭。 */
    private final List<ConcurrentMessageListenerContainer<String, String>> containers =
            new ArrayList<>();

    /** 已启动订阅的去重键（group|eventType|version），防止重复 start 建立多套容器。 */
    private final Set<String> startedKeys = new HashSet<>();

    public KafkaEventTransport(KafkaTemplate<String, String> kafkaTemplate,
            KafkaProperties springKafkaProperties, EventSerializer serializer,
            EventProperties eventProperties, KafkaEventProperties eventKafkaProperties) {
        this.kafkaTemplate = Objects.requireNonNull(kafkaTemplate, "Kafka 模板不能为空");
        this.springKafkaProperties = Objects.requireNonNull(springKafkaProperties,
                "spring.kafka 配置不能为空");
        this.serializer = Objects.requireNonNull(serializer, "事件序列化器不能为空");
        this.eventProperties = Objects.requireNonNull(eventProperties, "事件配置不能为空");
        this.eventKafkaProperties = Objects.requireNonNull(eventKafkaProperties,
                "Kafka 事件配置不能为空");
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean remote() {
        return true;
    }

    @Override
    public void send(EventEnvelope envelope) {
        Objects.requireNonNull(envelope, "事件信封不能为空");
        try {
            String body = new String(serializer.serialize(envelope), StandardCharsets.UTF_8);
            kafkaTemplate.send(eventKafkaProperties.getTopic(), envelope.aggregateId(), body)
                    .get(eventKafkaProperties.getSendTimeout().toMillis(),
                            TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // 刻意不保留 cause、不拼接原始 message：Kafka 异常可能含 payload/token/凭证。
            // 注意超时不代表 Broker 未写入（at-least-once），是否重复由消费端 eventId 防重兜底
            throw new IllegalStateException("事件Kafka发送失败，eventId=" + envelope.eventId()
                    + "，errorType=" + e.getClass().getName());
        }
    }

    /**
     * 启动订阅消费。synchronized 与 {@link #stop()} 互斥：同一订阅只允许启动一次，
     * 且容器先登记再 start，保证 start 期间并发 stop 也能关闭刚创建的容器。
     * start 失败时容器仍保留在集合中，由随后的幂等 stop（容器关闭钩子）负责回收。
     */
    @Override
    public synchronized void start(EventSubscription subscription, EventHandler handler) {
        Objects.requireNonNull(subscription, "事件订阅不能为空");
        Objects.requireNonNull(handler, "事件处理器不能为空");
        String key = subscriptionKey(subscription);
        if (!startedKeys.add(key)) {
            throw new IllegalStateException("同一事件订阅重复启动消费容器，group="
                    + subscription.group() + "，eventType=" + subscription.eventType()
                    + "，version=" + subscription.version());
        }
        ConcurrentMessageListenerContainer<String, String> container =
                buildContainer(subscription, handler);
        // 先登记再启动：缩小与 stop 的竞态，启动异常时 stop 仍能关闭该容器
        containers.add(container);
        startContainer(container);
    }

    @Override
    public synchronized void stop() {
        // 先摘表再关闭：未 start 或重复调用时第二次看到空集合即无操作，保证幂等
        List<ConcurrentMessageListenerContainer<String, String>> running =
                new ArrayList<>(containers);
        containers.clear();
        startedKeys.clear();
        for (ConcurrentMessageListenerContainer<String, String> container : running) {
            stopQuietly(container);
        }
    }

    /**
     * 实际触发容器启动，抽成 protected 方法仅为单元测试可覆盖为不连接 Kafka，
     * 生产环境语义就是 {@link ConcurrentMessageListenerContainer#start()}。
     */
    protected void startContainer(
            ConcurrentMessageListenerContainer<String, String> container) {
        container.start();
    }

    /** 已登记容器数量，仅供本包单元测试验证去重与 stop 行为。 */
    int registeredContainerCount() {
        return containers.size();
    }

    /**
     * 按订阅构造独立消费容器，不执行 start，便于单元测试在不连接 Kafka 的前提下校验配置。
     *
     * @param subscription 事件订阅
     * @param handler      匹配事件的回调处理器
     * @return 未启动的并发消费容器
     */
    ConcurrentMessageListenerContainer<String, String> buildContainer(
            EventSubscription subscription, EventHandler handler) {
        DefaultKafkaConsumerFactory<String, String> consumerFactory =
                new DefaultKafkaConsumerFactory<>(buildConsumerProperties());

        ContainerProperties containerProperties =
                new ContainerProperties(eventKafkaProperties.getTopic());
        containerProperties.setGroupId(subscription.group());
        containerProperties.setAckMode(ContainerProperties.AckMode.RECORD);
        containerProperties.setMessageListener(createMessageListener(subscription, handler));

        ConcurrentMessageListenerContainer<String, String> container =
                new ConcurrentMessageListenerContainer<>(consumerFactory, containerProperties);
        container.setConcurrency(
                eventProperties.consumer(subscription.group()).getConcurrency());
        container.setCommonErrorHandler(createErrorHandler(subscription.group()));
        return container;
    }

    /**
     * 创建消息监听器：Kafka 使用共享 Topic，eventType 不同属于正常路由过滤，直接返回并提交位点；
     * eventType 相同但版本不同属于订阅契约不兼容，作为不可重试失败进入 DLT，避免版本消息丢失。
     * 解析失败或空消息同样进入 DLT，避免毒消息占用有界重试。
     */
    MessageListener<String, String> createMessageListener(EventSubscription subscription,
            EventHandler handler) {
        return record -> {
            String value = record.value();
            if (value == null) {
                throw new EventSerializationException(
                        "Kafka消息体为空，无法反序列化事件信封，group=" + subscription.group());
            }
            EventEnvelope envelope = serializer.deserialize(
                    value.getBytes(StandardCharsets.UTF_8));
            if (!subscription.eventType().equals(envelope.eventType())) {
                return;
            }
            if (subscription.version() != envelope.version()) {
                throw new NonRetryableEventException("Kafka事件版本不匹配，group="
                        + subscription.group() + "，eventType=" + subscription.eventType()
                        + "，expectedVersion=" + subscription.version()
                        + "，actualVersion=" + envelope.version());
            }
            dispatchToHandler(subscription, handler, envelope);
        };
    }

    /**
     * 构建错误处理器：重试间隔与次数取自该消费组的核心配置，
     * FixedBackOff 的 maxAttempts 表示首次消费之后的重试次数；重试耗尽由
     * {@link DeadLetterPublishingRecoverer} 投递到 {@code <topic>-dlt}。
     *
     * <p>{@link EventSerializationException}（毒消息）与 {@link NonRetryableEventException}
     * （业务明确永久失败）登记为不可重试，跳过有界重试直接死信；核心 EventProcessor
     * 已保证传播的异常无原始 cause/message，框架异常日志与 DLT 异常头不会回显 payload。</p>
     */
    DefaultErrorHandler createErrorHandler(String group) {
        EventProperties.Consumer consumer = eventProperties.consumer(group);
        long interval = Math.max(0L, consumer.getInitialBackoff().toMillis());
        long retryAttempts = Math.max(0L, consumer.getMaxAttempts() - 1L);
        FixedBackOff backOff = new FixedBackOff(interval, retryAttempts);
        DeadLetterPublishingRecoverer recoverer =
                new DeadLetterPublishingRecoverer(kafkaTemplate, dltDestinationResolver());
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);
        errorHandler.addNotRetryableExceptions(
                EventSerializationException.class, NonRetryableEventException.class);
        return errorHandler;
    }

    /**
     * 死信目标解析器：沿用 spring-kafka 默认命名惯例，原 Topic 追加 {@code -dlt}，
     * 分区保持与原消息一致（默认 mdp-events → mdp-events-dlt）。
     */
    static BiFunction<ConsumerRecord<?, ?>, Exception, TopicPartition> dltDestinationResolver() {
        return (record, ex) -> new TopicPartition(
                record.topic() + DLT_SUFFIX, record.partition());
    }

    /**
     * 复用 spring.kafka.* 的全部消费者参数，但强制两项：
     * 关闭自动提交（RECORD  AckMode 下只能由容器在处理成功后手动提交，
     * 即使用户 yml 误配 enable.auto.commit=true 也不允许提前提交未处理消息的位点），
     * 以及 key/value 字符串反序列化器，保证消息体按原始 JSON 文本交给事件序列化器。
     */
    Map<String, Object> buildConsumerProperties() {
        Map<String, Object> properties = new HashMap<>(
                springKafkaProperties.buildConsumerProperties());
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class);
        return properties;
    }

    /** 订阅去重键：核心注册表已保证同 group 仅一种事件类型，这里再按三元组防御一次。 */
    private static String subscriptionKey(EventSubscription subscription) {
        return subscription.group() + '|' + subscription.eventType() + '|'
                + subscription.version();
    }

    /**
     * handler 异常继续上抛给 Spring Kafka，运输层不捕获打印，避免 payload 进入日志；
     * 受检异常仅做无 cause 的安全兜底包装（核心处理器正常只抛运行时异常）。
     */
    private static void dispatchToHandler(EventSubscription subscription, EventHandler handler,
            EventEnvelope envelope) {
        try {
            handler.handle(envelope);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new EventProcessingException("事件Kafka消费业务处理失败，eventId="
                    + envelope.eventId() + "，group=" + subscription.group()
                    + "，errorType=" + e.getClass().getName());
        }
    }

    /** 单个容器关闭失败不影响其余容器关闭；只记录 group 与异常类型，不打印异常对象。 */
    private static void stopQuietly(
            ConcurrentMessageListenerContainer<String, String> container) {
        try {
            container.stop();
        } catch (RuntimeException e) {
            log.error("Kafka事件消费容器停止失败，group={}，errorType={}",
                    container.getContainerProperties().getGroupId(),
                    e.getClass().getSimpleName());
        }
    }
}
