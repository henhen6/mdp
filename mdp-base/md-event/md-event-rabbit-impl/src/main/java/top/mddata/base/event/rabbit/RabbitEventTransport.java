package top.mddata.base.event.rabbit;


import com.rabbitmq.client.Channel;
import org.aopalliance.aop.Advice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.retry.policy.SimpleRetryPolicy;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 基于 Spring AMQP 的跨进程事件运输。
 *
 * <p>发送侧将信封 JSON 作为 UTF-8 字符串，以 eventType 为 routing key 发送到统一
 * Topic Exchange（默认 {@code mdp.events}）；消费侧为每个订阅声明专属队列
 * {@code mdp.event.queue.{group}} 并以 eventType 绑定到主交换器，一个消费组一个
 * {@link SimpleMessageListenerContainer}，仅回调 eventType/version 完全匹配的消息。</p>
 *
 * <p>死信拓扑：主队列声明 {@code x-dead-letter-exchange} 与
 * {@code x-dead-letter-routing-key=主队列名}；重试耗尽后消息被拒绝且不重新入队，
 * Broker 据此把消息经死信交换器（默认 {@code mdp.events.dlx}）转入
 * {@code mdp.event.queue.{group}.dlq}。</p>
 *
 * <p>安全约定：AMQP 客户端异常的 message/cause 可能携带 payload、token 或 Broker
 * 连接凭证，发送与拓扑声明异常一律转换为只含资源名/eventId 与 errorType、无 cause 的
 * {@link IllegalStateException}；消费侧不打印任何消息内容。特别地，框架自带的
 * {@link RejectAndDontRequeueRecoverer} 在重试耗尽时会把
 * {@code Message.toString()}（信封 JSON 全文，含 payload/context）打入 WARN 日志，
 * 因此使用子类 {@link SafeRejectAndDontRequeueRecoverer} 覆盖该日志，只保留
 * routingKey 与 errorType。</p>
 *
 * <p>重试分类：业务永久失败 {@link NonRetryableEventException} 与毒消息
 * {@link EventSerializationException} 不重试，首次即拒绝进 DLX；eventType/version
 * 不匹配同样抛 {@link NonRetryableEventException} 进 DLX，绝不静默 ack 丢弃；
 * 其余异常按消费组 maxAttempts 做有界重试。</p>
 *
 * <p>{@link RabbitAdmin} 必须由 Spring 容器管理（自动配置在缺失时注册一个），
 * 本类只注入不创建：容器管理的 RabbitAdmin 会在 afterPropertiesSet 注册连接监听器，
 * Broker 重连后自动重新声明交换器、队列与绑定。</p>
 *
 * <p>生命周期：本类不注册 JVM 关闭钩子，容器关闭由核心模块
 * {@code EventSubscriptionRegistrar}（DisposableBean）在 Spring 容器销毁时调用
 * {@code SelectedEventTransport.stop()} 统一完成，stop 本身保持幂等。</p>
 */
public class RabbitEventTransport implements EventTransport {

    /** 运输类型标识，对应 mdp.event.transport=rabbit。 */
    public static final String TYPE = "rabbit";

    /** 消费组队列名前缀，完整名称为 mdp.event.queue.{group}。 */
    static final String QUEUE_PREFIX = "mdp.event.queue.";

    /** 死信队列后缀，追加在主队列名之后。 */
    static final String DLQ_SUFFIX = ".dlq";

    /** 主队列死信参数：指定消息被拒绝后的死信交换器。 */
    private static final String DEAD_LETTER_EXCHANGE_ARGUMENT = "x-dead-letter-exchange";

    /** 主队列死信参数：固定以主队列名作为死信路由键，与 DLQ 绑定保持一致。 */
    private static final String DEAD_LETTER_ROUTING_KEY_ARGUMENT =
            "x-dead-letter-routing-key";

    private static final Logger log = LoggerFactory.getLogger(RabbitEventTransport.class);

    private final RabbitTemplate rabbitTemplate;
    private final RabbitAdmin rabbitAdmin;
    private final ConnectionFactory connectionFactory;
    private final EventSerializer serializer;
    private final EventProperties eventProperties;
    private final RabbitEventProperties properties;

    /** 每个订阅对应一个独立容器，stop 时逐个关闭。 */
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();

    /** 已启动订阅的去重键（group|eventType|version），防止重复 start 建立多套容器。 */
    private final Set<String> startedKeys = new HashSet<>();

    public RabbitEventTransport(RabbitTemplate rabbitTemplate, RabbitAdmin rabbitAdmin,
            ConnectionFactory connectionFactory, EventSerializer serializer,
            EventProperties eventProperties, RabbitEventProperties properties) {
        this.rabbitTemplate = Objects.requireNonNull(rabbitTemplate, "Rabbit 模板不能为空");
        this.rabbitAdmin = Objects.requireNonNull(rabbitAdmin, "RabbitAdmin 不能为空");
        this.connectionFactory = Objects.requireNonNull(connectionFactory,
                "Rabbit 连接工厂不能为空");
        this.serializer = Objects.requireNonNull(serializer, "事件序列化器不能为空");
        this.eventProperties = Objects.requireNonNull(eventProperties, "事件配置不能为空");
        this.properties = Objects.requireNonNull(properties, "Rabbit 事件配置不能为空");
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
            rabbitTemplate.convertAndSend(properties.getExchange(), envelope.eventType(), body);
        } catch (Exception e) {
            // 刻意不保留 cause、不拼接原始 message：AMQP 异常可能含 payload/token/凭证
            throw new IllegalStateException("事件RabbitMQ发送失败，eventId=" + envelope.eventId()
                    + "，errorType=" + e.getClass().getName());
        }
    }

    /**
     * 启动订阅消费。synchronized 与 {@link #stop()} 互斥：同一订阅只允许启动一次；
     * 先声明交换器/队列/绑定，再创建容器，容器先登记再 start，保证 start 期间并发 stop
     * 也能关闭刚创建的容器。
     *
     * <p>任何启动失败都回滚去重键与容器登记：拓扑参数不一致等问题修复（如运维迁移旧队列）
     * 后，同一进程内可直接重新 start，不会被残留的去重键永久挡住。</p>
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
        try {
            declareTopology(subscription);
            SimpleMessageListenerContainer container = buildContainer(subscription, handler);
            // 先登记再启动：缩小与 stop 的竞态
            containers.add(container);
            startContainer(container);
        } catch (RuntimeException e) {
            // 启动失败必须完整回滚：startedKeys 不毒化，已登记容器立即摘除并尝试关闭，
            // 使同一进程修复拓扑后可以重新 start
            startedKeys.remove(key);
            rollbackLastContainer();
            throw e;
        }
    }

    /**
     * start 回滚：取最后登记的容器（即本次失败的容器）摘除并尽力关闭。
     * 单个容器关闭失败不影响回滚流程，只记录安全元数据。
     */
    private void rollbackLastContainer() {
        if (containers.isEmpty()) {
            return;
        }
        SimpleMessageListenerContainer container = containers.remove(containers.size() - 1);
        stopQuietly(container);
    }

    @Override
    public synchronized void stop() {
        // 先摘表再关闭：未 start 或重复调用时第二次看到空集合即无操作，保证幂等
        List<SimpleMessageListenerContainer> running = new ArrayList<>(containers);
        containers.clear();
        startedKeys.clear();
        for (SimpleMessageListenerContainer container : running) {
            stopQuietly(container);
        }
    }

    /**
     * 实际触发容器启动，抽成 protected 方法仅为单元测试可覆盖为不连接 RabbitMQ，
     * 生产环境语义就是 {@link SimpleMessageListenerContainer#start()}。
     */
    protected void startContainer(SimpleMessageListenerContainer container) {
        container.start();
    }

    /** 已登记容器数量，仅供本包单元测试验证去重与 stop 行为。 */
    int registeredContainerCount() {
        return containers.size();
    }

    /** 消费组主队列名：mdp.event.queue.{group}。 */
    public static String queueName(String group) {
        return QUEUE_PREFIX + group;
    }

    /** 消费组死信队列名：主队列名追加 .dlq。 */
    public static String deadLetterQueueName(String group) {
        return queueName(group) + DLQ_SUFFIX;
    }

    /** 主 Topic Exchange，名称与持久化由配置/默认值决定。 */
    TopicExchange mainExchange() {
        return new TopicExchange(properties.getExchange(), true, false);
    }

    /** 死信 Topic Exchange。 */
    TopicExchange deadLetterExchange() {
        return new TopicExchange(properties.getDeadLetterExchange(), true, false);
    }

    /**
     * 构造主队列：持久化，并通过 x-dead-letter-* 参数把被拒绝消息路由到死信交换器，
     * routing key 固定为主队列名，与死信队列绑定一一对应。
     */
    Queue mainQueue(String group) {
        String queueName = queueName(group);
        return QueueBuilder.durable(queueName)
                .withArgument(DEAD_LETTER_EXCHANGE_ARGUMENT,
                        properties.getDeadLetterExchange())
                .withArgument(DEAD_LETTER_ROUTING_KEY_ARGUMENT, queueName)
                .build();
    }

    /** 构造持久化死信队列，不携带死信参数，避免死信消息再次循环。 */
    Queue deadLetterQueue(String group) {
        return QueueBuilder.durable(deadLetterQueueName(group)).build();
    }

    /** 主队列以订阅 eventType 作为 routing key 绑定到主交换器。 */
    Binding mainBinding(EventSubscription subscription) {
        return BindingBuilder.bind(mainQueue(subscription.group()))
                .to(mainExchange())
                .with(subscription.eventType());
    }

    /** 死信队列以主队列名作为 routing key 绑定到死信交换器。 */
    Binding deadLetterBinding(String group) {
        return BindingBuilder.bind(deadLetterQueue(group))
                .to(deadLetterExchange())
                .with(queueName(group));
    }

    /**
     * 声明单个订阅涉及的全部 Broker 资源。抽成 protected 方法仅为单元测试可覆盖为部分失败，
     * 生产环境通过容器管理的 {@link RabbitAdmin} 同步声明，声明失败直接抛出使容器启动 fail fast。
     * Broker 上已存在同名但参数不一致的资源（最常见于死信参数变更）会导致声明失败，
     * 异常统一脱敏并提示运维处理旧队列。
     */
    protected void declareTopology(EventSubscription subscription) {
        String group = subscription.group();
        declareExchange(mainExchange());
        declareExchange(deadLetterExchange());
        declareQueue(mainQueue(group));
        declareQueue(deadLetterQueue(group));
        declareBinding(mainBinding(subscription), queueName(group));
        declareBinding(deadLetterBinding(group), deadLetterQueueName(group));
    }

    private void declareExchange(TopicExchange exchange) {
        try {
            rabbitAdmin.declareExchange(exchange);
        } catch (RuntimeException e) {
            throw declarationFailure("exchange", exchange.getName(), e);
        }
    }

    private void declareQueue(Queue queue) {
        try {
            rabbitAdmin.declareQueue(queue);
        } catch (RuntimeException e) {
            throw declarationFailure("queue", queue.getName(), e);
        }
    }

    private void declareBinding(Binding binding, String destinationName) {
        try {
            rabbitAdmin.declareBinding(binding);
        } catch (RuntimeException e) {
            throw declarationFailure("binding", destinationName, e);
        }
    }

    /**
     * 拓扑声明异常脱敏：Broker PRECONDITION_FAILED 原文可能包含内部地址等信息，
     * 这里只保留资源类型、资源名与异常类型，不保留 cause 与原始消息。
     */
    private static IllegalStateException declarationFailure(String resourceType, String name,
            RuntimeException failure) {
        return new IllegalStateException("RabbitMQ事件资源声明失败，resourceType=" + resourceType
                + "，name=" + name + "，errorType=" + failure.getClass().getName()
                + "，请检查同名队列参数，必要时由运维迁移或删除旧队列");
    }

    /**
     * 按订阅构造独立监听容器，不执行 start，便于单元测试在不连接 RabbitMQ 的前提下校验配置。
     *
     * @param subscription 事件订阅
     * @param handler      匹配事件的回调处理器
     * @return 未启动的监听容器
     */
    SimpleMessageListenerContainer buildContainer(
            EventSubscription subscription, EventHandler handler) {
        EventProperties.Consumer consumer =
                eventProperties.consumer(subscription.group());
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.setQueueNames(queueName(subscription.group()));
        container.setConcurrentConsumers(consumer.getConcurrency());
        // AUTO：容器在监听成功时自动 ack、异常时 reject/nack，配合不重新入队实现死信路由
        container.setAcknowledgeMode(AcknowledgeMode.AUTO);
        // 业务异常一律不重新入队：交给有界重试，耗尽后由 recoverer 拒绝进 DLX，避免毒消息打满 CPU
        container.setDefaultRequeueRejected(false);
        container.setAdviceChain(buildRetryInterceptor(consumer));
        container.setMessageListener(createMessageListener(subscription, handler));
        return container;
    }

    /**
     * 构建无状态重试拦截器：尝试次数与指数退避全部取自该消费组的核心配置，
     * maxAttempts 含首次执行；重试耗尽后拒绝且不重新入队，由 Broker 按队列参数进入 DLQ。
     *
     * <p>重试分类通过 {@link SimpleRetryPolicy} 固定：
     * {@link NonRetryableEventException}（业务永久失败、eventType/version 不匹配）与
     * {@link EventSerializationException}（毒消息）不重试，首次即拒绝进 DLX；
     * 其余异常默认可重试，并遍历 cause 链识别被包装的不可重试异常。</p>
     */
    Advice buildRetryInterceptor(EventProperties.Consumer consumer) {
        Map<Class<? extends Throwable>, Boolean> retryableExceptions = Map.of(
                NonRetryableEventException.class, false,
                EventSerializationException.class, false);
        SimpleRetryPolicy retryPolicy = new SimpleRetryPolicy(
                Math.max(1, consumer.getMaxAttempts()), retryableExceptions, true, true);
        return RetryInterceptorBuilder.stateless()
                .retryPolicy(retryPolicy)
                .backOffOptions(
                        Math.max(0L, consumer.getInitialBackoff().toMillis()),
                        consumer.getMultiplier(),
                        Math.max(1L, consumer.getMaxBackoff().toMillis()))
                .recoverer(new SafeRejectAndDontRequeueRecoverer())
                .build();
    }

    /**
     * 创建消息监听器：反序列化信封后只处理 eventType/version 与订阅完全一致的消息。
     * 不匹配的消息不能静默 ack——版本演进期间旧版本订阅队列会收到新版本消息，
     * 静默丢弃会造成事件永久丢失；这里抛 {@link NonRetryableEventException}
     * （消息只含 eventType/version/group 元数据），不重试直接进 DLQ 留档。
     * 解析失败由序列化器抛 {@link EventSerializationException}，同样直接进死信，
     * 避免毒消息占用有界重试。
     */
    ChannelAwareMessageListener createMessageListener(EventSubscription subscription,
            EventHandler handler) {
        return (Message message, Channel channel) -> {
            EventEnvelope envelope = serializer.deserialize(message.getBody());
            if (!matches(subscription, envelope)) {
                throw new NonRetryableEventException("事件类型或版本与订阅不匹配，eventType="
                        + envelope.eventType() + "，version=" + envelope.version()
                        + "，group=" + subscription.group());
            }
            dispatchToHandler(subscription, handler, envelope);
        };
    }

    /** 订阅与信封仅在 eventType、version 完全一致时匹配，版本不同的消息不处理。 */
    private static boolean matches(EventSubscription subscription, EventEnvelope envelope) {
        return subscription.eventType().equals(envelope.eventType())
                && subscription.version() == envelope.version();
    }

    /** 订阅去重键：核心注册表已保证同 group 仅一种事件类型，这里再按三元组防御一次。 */
    private static String subscriptionKey(EventSubscription subscription) {
        return subscription.group() + '|' + subscription.eventType() + '|'
                + subscription.version();
    }

    /**
     * handler 异常继续上抛给 spring-amqp，由重试拦截器决定重试或拒绝，运输层不捕获打印，
     * 避免 payload 进入日志；受检异常仅做无 cause 的安全兜底包装（核心处理器正常只抛运行时异常）。
     */
    private static void dispatchToHandler(EventSubscription subscription, EventHandler handler,
            EventEnvelope envelope) {
        try {
            handler.handle(envelope);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new EventProcessingException("事件RabbitMQ消费业务处理失败，eventId="
                    + envelope.eventId() + "，group=" + subscription.group()
                    + "，errorType=" + e.getClass().getName());
        }
    }

    /** 单个容器关闭失败不影响其余容器关闭；只记录队列名与异常类型，不打印异常对象。 */
    private static void stopQuietly(SimpleMessageListenerContainer container) {
        try {
            container.stop();
        } catch (RuntimeException e) {
            String[] queueNames = container.getQueueNames();
            log.error("RabbitMQ事件消费容器停止失败，queue={}，errorType={}",
                    queueNames == null ? "" : String.join(",", queueNames),
                    e.getClass().getSimpleName());
        }
    }

    /**
     * 安全版拒绝恢复器：保持 {@link RejectAndDontRequeueRecoverer} 的拒绝语义不变，
     * 仅覆盖其重试耗尽日志——父类会打印 {@code Message.toString()}，
     * 而本运输的消息体是信封 JSON（含 payload/context），明文落盘违反敏感信息约束，
     * 因此只记录 routingKey（即 eventType）与异常类型，并抛出与父类一致的异常结构，
     * 保证容器仍然拒绝消息且不重新入队。
     */
    static class SafeRejectAndDontRequeueRecoverer extends RejectAndDontRequeueRecoverer {

        @Override
        public void recover(Message message, Throwable cause) {
            if (logger.isWarnEnabled()) {
                logger.warn("RabbitMQ事件消费重试次数耗尽，消息被拒绝且不重新入队，routingKey="
                        + safeRoutingKey(message) + "，errorType=" + cause.getClass().getName());
            }
            throw new ListenerExecutionFailedException("Retry Policy Exhausted",
                    new AmqpRejectAndDontRequeueException(cause), message);
        }

        /** routingKey 即 eventType，不属于敏感数据；入站消息优先取 receivedRoutingKey。 */
        private static String safeRoutingKey(Message message) {
            if (message == null || message.getMessageProperties() == null) {
                return "";
            }
            String receivedRoutingKey = message.getMessageProperties().getReceivedRoutingKey();
            return receivedRoutingKey == null ? "" : receivedRoutingKey;
        }
    }
}
