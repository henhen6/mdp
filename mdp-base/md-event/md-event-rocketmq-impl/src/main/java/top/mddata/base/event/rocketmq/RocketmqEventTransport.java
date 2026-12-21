package top.mddata.base.event.rocketmq;


import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.remoting.RPCHook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.EventTransport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 基于 RocketMQ 原生客户端（rocketmq-client）的跨进程事件运输。
 *
 * <p>发送侧在首次发送时才懒创建并启动共享 {@link DefaultMQProducer}（构造函数不连接
 * NameServer），将信封 JSON 作为消息体、eventType 规范化后的 tag、aggregateId 作为 key
 * 发送到统一 Topic，并按 {@code mdp.event.rocketmq.send-timeout} 同步等待 Broker 应答；
 * 应答状态非 {@link SendStatus#SEND_OK} 一律按发送失败抛出安全异常。</p>
 *
 * <p>消费侧为每个订阅创建独立 {@link DefaultMQPushConsumer}，消费组取订阅的 group，
 * 订阅 {@code topic + tag(eventType)}，并发度与最大重投次数取核心消费组配置
 * （{@code maxReconsumeTimes = maxAttempts - 1}，因为 RocketMQ 的该参数不含首次执行）。
 * 监听器反序列化信封后仅回调 eventType/version 完全匹配的消息；不匹配、解析失败或
 * handler 异常统一返回 {@link ConsumeConcurrentlyStatus#RECONSUME_LATER}，
 * 由 Broker 按重投次数重试，耗尽后进入 RocketMQ 原生死信队列
 * （{@code %DLQ%<consumerGroup>}），绝不静默确认丢失事件。</p>
 *
 * <p>安全约定：RocketMQ 客户端异常的 message/cause 可能携带 payload、token 或
 * NameServer 地址凭证，发送与启动异常一律转换为只含 eventId/group 与 errorType、
 * 无 cause 的 {@link IllegalStateException}；消费日志只记录 eventId/group/errorType，
 * 不打印 payload/context/token/原始异常 message。</p>
 *
 * <p>投递语义为 at-least-once：发送超时不代表 Broker 未写入，消费重投也会导致重复，
 * 消费端必须依赖 eventId+group 的消费防重（md-event-idempotent-redis）保证幂等。</p>
 *
 * <p>生命周期：本类不注册 JVM 关闭钩子，容器关闭由核心模块
 * {@code EventSubscriptionRegistrar}（DisposableBean）在 Spring 容器销毁时调用
 * {@code SelectedEventTransport.stop()} 统一完成，stop 本身保持幂等。</p>
 */
public class RocketmqEventTransport implements EventTransport {

    /** 运输类型标识，对应 mdp.event.transport=rocketmq。 */
    public static final String TYPE = "rocketmq";

    private static final Logger log = LoggerFactory.getLogger(RocketmqEventTransport.class);

    private final EventSerializer serializer;
    private final EventProperties eventProperties;
    private final RocketmqEventProperties properties;

    /** ACL 签名钩子；未配置 AK/SK 时为 null，保持匿名连接。 */
    private final RPCHook rpcHook;

    /** 每个订阅对应一个独立消费者，stop 时逐个关闭。 */
    private final List<DefaultMQPushConsumer> consumers = new ArrayList<>();

    /** 已启动订阅的去重键（group|eventType|version），防止重复 start 建立多套消费者。 */
    private final Set<String> startedKeys = new HashSet<>();

    /**
     * 规范化 tag 到 eventType 的归属表：同一 tag 只允许对应一个 eventType，
     * 不同 eventType 归一化冲突时 start 直接失败，禁止互相误投后被静默确认进死信。
     */
    private final Map<String, String> tagEventTypeOwners = new HashMap<>();

    /** 规范化消费组到原始 group 的归属，防止不同原始名称归一化后产生同组订阅冲突。 */
    private final Map<String, String> consumerGroupOwners = new HashMap<>();

    /** 懒启动的共享生产者，首次 send 时创建并启动，构造函数不连接 NameServer。 */
    private DefaultMQProducer producer;

    public RocketmqEventTransport(EventSerializer serializer, EventProperties eventProperties,
            RocketmqEventProperties properties) {
        this.serializer = Objects.requireNonNull(serializer, "事件序列化器不能为空");
        this.eventProperties = Objects.requireNonNull(eventProperties, "事件配置不能为空");
        this.properties = Objects.requireNonNull(properties, "RocketMQ 事件配置不能为空");
        this.rpcHook = createRpcHook(properties);
    }

    /**
     * 创建 ACL 签名钩子。AK/SK 必须成对出现，只配置其一时在构造阶段 fail fast，
     * 避免客户端以不完整凭证启动后才在首次连接时暴露问题；异常信息不包含凭证值。
     */
    private static RPCHook createRpcHook(RocketmqEventProperties properties) {
        String accessKey = properties.getAccessKey();
        String secretKey = properties.getSecretKey();
        boolean hasAccessKey = accessKey != null && !accessKey.isBlank();
        boolean hasSecretKey = secretKey != null && !secretKey.isBlank();
        if (hasAccessKey != hasSecretKey) {
            throw new IllegalStateException("RocketMQ ACL 配置不完整，"
                    + "mdp.event.rocketmq.access-key 与 secret-key 必须同时配置或同时留空");
        }
        if (!hasAccessKey) {
            return null;
        }
        return new AclClientRPCHook(new SessionCredentials(accessKey, secretKey));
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
    public void send(EventEnvelope envelope) throws Exception {
        Objects.requireNonNull(envelope, "事件信封不能为空");
        DefaultMQProducer currentProducer = ensureProducer(envelope);
        Message message = toMessage(envelope);
        SendResult result;
        try {
            result = currentProducer.send(message, properties.getSendTimeout().toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw sendFailure(envelope, e);
        } catch (Exception e) {
            throw sendFailure(envelope, e);
        }
        if (result.getSendStatus() != SendStatus.SEND_OK) {
            log.error("RocketMQ事件发送状态异常，eventId={}，aggregateId={}，status={}",
                    envelope.eventId(), envelope.aggregateId(), result.getSendStatus());
            throw new IllegalStateException("RocketMQ事件发送状态异常，eventId="
                    + envelope.eventId() + "，status=" + result.getSendStatus());
        }
    }

    /**
     * 懒创建并启动共享生产者。synchronized 保证并发首次发送只启动一次；
     * 启动失败时关闭本次创建的实例并清空引用（不毒化状态，下一次发送会自动重试），
     * 避免 MQClientInstance 与内部线程泄漏，与 {@link #stop()} 通过同一把锁互斥。
     */
    private synchronized DefaultMQProducer ensureProducer(EventEnvelope envelope)
            throws Exception {
        if (producer != null) {
            return producer;
        }
        checkNameServer();
        DefaultMQProducer created = null;
        try {
            created = createProducer();
            created.setNamesrvAddr(properties.getNameServer());
            created.setProducerGroup(properties.getProducerGroup());
            created.setSendMsgTimeout((int) properties.getSendTimeout().toMillis());
            startProducer(created);
            producer = created;
            return producer;
        } catch (Exception e) {
            // 启动失败必须关闭已创建实例：客户端实例表按 namesrv+group 注册，不关闭会泄漏
            shutdownCreatedProducerQuietly(created);
            producer = null;
            throw sendFailure(envelope, e);
        }
    }

    /**
     * 校验 NameServer 配置。send/start 的首个动作就是本方法，保证任何客户端
     * 连接发生前配置缺失就 fail fast，并给出准确的配置键提示。
     */
    void checkNameServer() {
        if (properties.getNameServer() == null || properties.getNameServer().isBlank()) {
            throw new IllegalStateException("RocketMQ NameServer 未配置，请设置"
                    + " mdp.event.rocketmq.name-server，禁止在代码中硬编码地址");
        }
    }

    /**
     * 构造发送消息：topic 取配置，tag 为 eventType 规范化结果，
     * aggregateId 作为消息 key 用于按业务键保序，消息体为信封 JSON。
     */
    Message toMessage(EventEnvelope envelope) {
        return new Message(properties.getTopic(), tag(envelope.eventType()),
                envelope.aggregateId(), serializer.serialize(envelope));
    }

    /**
     * 事件类型规范化为 RocketMQ tag：非字母、数字、下划线统一替换为下划线，
     * 保证同一 eventType 在发送与订阅两侧得到同一 tag。生产者/消费者使用同一方法，
     * 订阅表达式必须是纯 tag 名，避免通配符注入。
     */
    static String tag(String eventType) {
        return eventType.replaceAll("[^a-zA-Z0-9_]", "_");
    }

    /**
     * RocketMQ 消费组只允许字母、数字、下划线、横线、百分号和竖线；
     * 事件 group 常含点号，统一替换为下划线，避免客户端本地校验失败。
     */
    static String normalizeGroup(String group) {
        return group.replaceAll("[^a-zA-Z0-9_%|\\-]", "_");
    }

    /**
     * 启动订阅消费。synchronized 与 {@link #stop()} 互斥：同一订阅只允许启动一次；
     * 先登记再启动消费者，启动失败时回滚去重键、摘除并关闭该消费者，
     * 修复配置后同一进程内可直接重新 start。
     */
    @Override
    public synchronized void start(EventSubscription subscription, EventHandler handler)
            throws Exception {
        Objects.requireNonNull(subscription, "事件订阅不能为空");
        Objects.requireNonNull(handler, "事件处理器不能为空");
        checkNameServer();
        String normalizedTag = tag(subscription.eventType());
        // 归一化冲突检查必须在创建客户端与去重登记之前：失败时无需回滚任何状态
        checkTagConflict(normalizedTag, subscription);
        checkGroupConflict(subscription.group(), normalizeGroup(subscription.group()));
        String key = subscriptionKey(subscription);
        // 配置校验放在去重登记之前：并发度非法的提示必须原样暴露，不能被启动失败
        // 包装吞掉，且失败时无需回滚去重键
        checkConcurrency(subscription);
        if (!startedKeys.add(key)) {
            throw new IllegalStateException("同一事件订阅重复启动RocketMQ消费者，group="
                    + subscription.group() + "，eventType=" + subscription.eventType()
                    + "，version=" + subscription.version());
        }
        try {
            DefaultMQPushConsumer consumer = buildConsumer(subscription, handler);
            // 先登记再启动：缩小与 stop 的竞态，启动异常时 stop 仍能关闭该消费者
            consumers.add(consumer);
            startConsumer(consumer);
            // 启动成功才登记 tag/group 归属：失败路径无需回滚归属表
            tagEventTypeOwners.put(normalizedTag, subscription.eventType());
            consumerGroupOwners.put(normalizeGroup(subscription.group()), subscription.group());
        } catch (Exception e) {
            startedKeys.remove(key);
            rollbackLastConsumer();
            throw new IllegalStateException("RocketMQ事件消费启动失败，group="
                    + subscription.group() + "，errorType=" + e.getClass().getSimpleName());
        }
    }

    /**
     * 同一规范化 tag 只允许对应一个 eventType：不同 eventType 归一化为同一 tag 时，
     * 消费者将收到不属于自己的事件并被迫重投至死信，属于静默误投，
     * 必须在 start 阶段 fail fast；同一 eventType 被不同 group 订阅不受限制。
     */
    /** 不同原始 group 规范化为同一 RocketMQ group 时必须 fail fast，避免同组订阅互相覆盖。 */
    private void checkGroupConflict(String rawGroup, String normalizedGroup) {
        String owner = consumerGroupOwners.get(normalizedGroup);
        if (owner != null && !owner.equals(rawGroup)) {
            throw new IllegalStateException("RocketMQ 消费组规范化冲突，rawGroup=" + rawGroup
                    + "，existingGroup=" + owner + "，normalizedGroup=" + normalizedGroup);
        }
    }

    private void checkTagConflict(String normalizedTag, EventSubscription subscription) {
        String owner = tagEventTypeOwners.get(normalizedTag);
        if (owner != null && !owner.equals(subscription.eventType())) {
            throw new IllegalStateException("RocketMQ事件tag归一化冲突，tag=" + normalizedTag
                    + " 已被eventType=" + owner + " 订阅，不能同时对应eventType="
                    + subscription.eventType() + "，group=" + subscription.group()
                    + "，请调整事件类型命名避免归一化后互相误投");
        }
    }

    /** start 回滚：摘除最后登记的消费者并尽力关闭，单个关闭失败不影响回滚流程。 */
    private void rollbackLastConsumer() {
        if (consumers.isEmpty()) {
            return;
        }
        shutdownQuietly(consumers.remove(consumers.size() - 1));
    }

    /**
     * 消费并发度必须在创建客户端前校验：非正数会让 RocketMQ 客户端内部线程池
     * 创建失败，且校验放在 start 的 try 块之前，保证配置键提示原样抛出。
     */
    private void checkConcurrency(EventSubscription subscription) {
        int concurrency = eventProperties.consumer(subscription.group()).getConcurrency();
        if (concurrency <= 0) {
            throw new IllegalStateException("RocketMQ消费并发度配置非法，请设置"
                    + " mdp.event.consumer.groups[" + subscription.group()
                    + "].concurrency 为正整数，当前值=" + concurrency);
        }
    }

    /**
     * 按订阅构造独立消费者，不执行 start，便于单元测试在不连接 NameServer 的前提下校验配置。
     * maxReconsumeTimes 取 maxAttempts - 1：RocketMQ 的该参数不含首次执行，
     * 负数一律归零（表示仅执行一次，失败即进死信）。
     */
    DefaultMQPushConsumer buildConsumer(EventSubscription subscription, EventHandler handler)
            throws Exception {
        EventProperties.Consumer consumer = eventProperties.consumer(subscription.group());
        int concurrency = consumer.getConcurrency();
        DefaultMQPushConsumer pushConsumer = createConsumer(normalizeGroup(subscription.group()));
        pushConsumer.setNamesrvAddr(properties.getNameServer());
        pushConsumer.setConsumeThreadMin(consumer.getConcurrency());
        pushConsumer.setConsumeThreadMax(consumer.getConcurrency());
        pushConsumer.setMaxReconsumeTimes(Math.max(0, consumer.getMaxAttempts() - 1));
        pushConsumer.subscribe(properties.getTopic(), tag(subscription.eventType()));
        pushConsumer.registerMessageListener(createMessageListener(subscription, handler));
        return pushConsumer;
    }

    /**
     * 创建消息监听器：逐条反序列化信封后仅处理 eventType/version 与订阅完全一致的消息。
     * 不匹配的消息不能静默确认——版本演进期间同一 tag 信道会收到新旧版本消息，
     * 静默丢弃会造成事件永久丢失；返回 RECONSUME_LATER 按 Broker 重投直至死信留档。
     * 解析失败（毒消息）与 handler 异常同样返回 RECONSUME_LATER，日志只记录
     * eventId/group/errorType，不打印 payload/context/token/原始异常 message。
     */
    MessageListenerConcurrently createMessageListener(EventSubscription subscription,
            EventHandler handler) {
        return (messages, context) -> {
            boolean consumed = true;
            for (MessageExt message : messages) {
                if (!consumeOne(subscription, handler, message)) {
                    consumed = false;
                }
            }
            return consumed ? ConsumeConcurrentlyStatus.CONSUME_SUCCESS
                    : ConsumeConcurrentlyStatus.RECONSUME_LATER;
        };
    }

    /** 单条消息消费：true 表示成功提交，false 表示需要 Broker 重投直至死信。 */
    private boolean consumeOne(EventSubscription subscription, EventHandler handler,
            MessageExt message) {
        // 解析失败时拿不到 eventId，用消息 key（aggregateId）兜底标识，二者均非敏感数据
        String eventId = message.getKeys();
        try {
            EventEnvelope envelope = serializer.deserialize(message.getBody());
            eventId = envelope.eventId();
            if (!matches(subscription, envelope)) {
                log.error("RocketMQ事件类型或版本与订阅不匹配，消息将重投直至死信，"
                                + "eventId={}，eventType={}，version={}，group={}",
                        envelope.eventId(), envelope.eventType(), envelope.version(),
                        subscription.group());
                return false;
            }
            handler.handle(envelope);
            return true;
        } catch (Exception e) {
            log.error("RocketMQ事件消费失败，eventId={}，group={}，errorType={}",
                    eventId, subscription.group(), e.getClass().getSimpleName());
            return false;
        }
    }

    /** 订阅与信封仅在 eventType、version 完全一致时匹配，版本不同的消息不处理。 */
    private static boolean matches(EventSubscription subscription, EventEnvelope envelope) {
        return subscription.eventType().equals(envelope.eventType())
                && subscription.version() == envelope.version();
    }

    @Override
    public synchronized void stop() {
        // 先摘表再关闭：未 start 或重复调用时第二次看到空集合即无操作，保证幂等
        List<DefaultMQPushConsumer> running = new ArrayList<>(consumers);
        consumers.clear();
        startedKeys.clear();
        tagEventTypeOwners.clear();
        consumerGroupOwners.clear();
        for (DefaultMQPushConsumer consumer : running) {
            shutdownQuietly(consumer);
        }
        DefaultMQProducer currentProducer = producer;
        producer = null;
        if (currentProducer != null) {
            try {
                currentProducer.shutdown();
            } catch (RuntimeException e) {
                log.error("RocketMQ事件生产者关闭失败，group={}，errorType={}",
                        properties.getProducerGroup(), e.getClass().getSimpleName());
            }
        }
    }

    /** 消费者关闭失败不影响其余资源关闭；只记录 group 与异常类型，不打印异常对象。 */
    private static void shutdownQuietly(DefaultMQPushConsumer consumer) {
        try {
            consumer.shutdown();
        } catch (RuntimeException e) {
            log.error("RocketMQ事件消费者关闭失败，group={}，errorType={}",
                    consumer.getConsumerGroup(), e.getClass().getSimpleName());
        }
    }

    /** 订阅去重键：核心注册表已保证同 group 仅一种事件类型，这里再按三元组防御一次。 */
    private static String subscriptionKey(EventSubscription subscription) {
        return subscription.group() + '|' + subscription.eventType() + '|'
                + subscription.version();
    }

    /**
     * 发送失败的观测日志与安全兜底：日志与异常均只含 eventId、aggregateId 与
     * errorType，刻意不传 Throwable、不拼接原始 message（客户端异常可能携带
     * payload、token 或 NameServer 地址凭证）。
     */
    private IllegalStateException sendFailure(EventEnvelope envelope, Exception cause) {
        log.error("RocketMQ事件发送失败，eventId={}，aggregateId={}，errorType={}",
                envelope.eventId(), envelope.aggregateId(),
                cause.getClass().getSimpleName());
        return new IllegalStateException("事件RocketMQ发送失败，eventId="
                + envelope.eventId() + "，errorType=" + cause.getClass().getSimpleName());
    }

    /** 启动失败的实例兜底关闭：失败只记录 group 与 errorType，不打印异常对象。 */
    private static void shutdownCreatedProducerQuietly(DefaultMQProducer created) {
        if (created == null) {
            return;
        }
        try {
            created.shutdown();
        } catch (RuntimeException e) {
            log.error("RocketMQ事件生产者启动失败后关闭失败，group={}，errorType={}",
                    created.getProducerGroup(), e.getClass().getSimpleName());
        }
    }

    /**
     * 实际创建生产者，抽成 protected 方法仅为单元测试可替换为 mock，
     * 生产环境语义就是 {@code new DefaultMQProducer(properties.getProducerGroup())}。
     */
    protected DefaultMQProducer createProducer() {
        return rpcHook == null
                ? new DefaultMQProducer(properties.getProducerGroup())
                : new DefaultMQProducer(properties.getProducerGroup(), rpcHook);
    }

    /** 实际启动生产者，抽成 protected 方法仅为单元测试可覆盖为不连接 NameServer。 */
    protected void startProducer(DefaultMQProducer producer) throws Exception {
        producer.start();
    }

    /** 实际创建消费者，抽成 protected 方法仅为单元测试可替换为 mock。 */
    protected DefaultMQPushConsumer createConsumer(String group) {
        return rpcHook == null
                ? new DefaultMQPushConsumer(group)
                : new DefaultMQPushConsumer(group, rpcHook);
    }

    /** 实际启动消费者，抽成 protected 方法仅为单元测试可覆盖为不连接 NameServer。 */
    protected void startConsumer(DefaultMQPushConsumer consumer) throws Exception {
        consumer.start();
    }

    /** 已登记消费者数量，仅供本包单元测试验证去重与回滚行为。 */
    int registeredConsumerCount() {
        return consumers.size();
    }
}
