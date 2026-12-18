package top.mddata.base.event.core.publish;

import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.transport.EventTransport;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import top.mddata.base.event.api.EventPublisher;
import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.base.event.api.PublishPhase;
import top.mddata.base.util.ContextUtil;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 统一事件发布器实现。
 *
 * <p>发布时即生成 eventId 并复制上下文快照构造信封：{@link PublishPhase#IMMEDIATE} 无视事务
 * 立即发送；{@link PublishPhase#AFTER_COMMIT_OR_IMMEDIATE} 有事务时注册 afterCommit 回调、
 * 无事务时立即发送；{@link PublishPhase#AFTER_COMMIT_REQUIRED} 无事务直接 fail fast，
 * 事务回滚时 afterCommit 不会执行，事件自然不发送。</p>
 *
 * <p>运输发送异常只记录 eventId、eventType、aggregateId，不影响业务调用方返回；
 * 第一期没有 Outbox 与自动补偿，消息未发出时仅通过错误日志暴露。</p>
 */
public class EventPublisherImpl implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(EventPublisherImpl.class);

    private final EventTransport transport;
    private final EventSerializer serializer;
    private final Environment environment;

    public EventPublisherImpl(EventTransport transport, EventSerializer serializer,
            Environment environment) {
        this.transport = Objects.requireNonNull(transport, "事件运输不能为空");
        this.serializer = Objects.requireNonNull(serializer, "事件序列化器不能为空");
        this.environment = Objects.requireNonNull(environment, "环境配置不能为空");
    }

    @Override
    public void publish(MdpEvent<?> event) {
        publish(event, null);
    }

    @Override
    public void publish(MdpEvent<?> event, PublishPhase phaseOverride) {
        if (event == null) {
            throw new IllegalArgumentException("发布的事件不能为空");
        }
        MdpEventDefinition definition = event.getClass().getAnnotation(MdpEventDefinition.class);
        if (definition == null) {
            throw new IllegalArgumentException(
                    "事件缺少 @MdpEventDefinition：" + event.getClass().getName());
        }
        PublishPhase phase = phaseOverride == null ? definition.phase() : phaseOverride;
        // 先确定发送时机再构造信封：强制事务的事件在无事务时必须 fail fast，
        // 不能先做 JSON 序列化等无谓工作
        if (phase == PublishPhase.IMMEDIATE) {
            sendSafely(buildEnvelope(event, definition));
            return;
        }
        boolean txActive = TransactionSynchronizationManager.isActualTransactionActive();
        if (!txActive) {
            if (phase == PublishPhase.AFTER_COMMIT_REQUIRED) {
                throw new IllegalStateException("事件要求事务提交后发布，但当前不存在事务，phase="
                        + PublishPhase.AFTER_COMMIT_REQUIRED + "，eventType=" + definition.type());
            }
            sendSafely(buildEnvelope(event, definition));
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("当前事务未启用事务同步，无法注册提交后发布回调，"
                    + "eventType=" + definition.type());
        }
        // 信封必须在提交前构造：eventId 与上下文快照都取自发布调用时刻，afterCommit 复用
        EventEnvelope envelope = buildEnvelope(event, definition);
        registerAfterCommitSend(envelope);
    }

    private void registerAfterCommitSend(EventEnvelope envelope) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sendSafely(envelope);
            }
        });
    }

    private EventEnvelope buildEnvelope(MdpEvent<?> event, MdpEventDefinition definition) {
        String eventId = UUID.randomUUID().toString().replace("-", "");
        String source = environment.getProperty("spring.application.name", "unknown");
        Map<String, String> context = new HashMap<>(ContextUtil.getLocalMap());
        // 载荷序列化失败属于编程错误，直接抛出，不能被运输异常兜底逻辑吞掉
        JsonNode payload = serializer.valueToTree(event.getPayload());
        return new EventEnvelope(eventId, definition.type(), definition.version(), source,
                event.getAggregateId(), Instant.now(), context, payload,
                Thread.currentThread().getName());
    }

    /**
     * 发送失败只记录事件标识与异常类型，绝不能把异常对象或其 message 写入日志：
     * 第三方 MQ 异常的 message/cause 可能携带 payload、token 或连接凭证。
     */
    private void sendSafely(EventEnvelope envelope) {
        try {
            transport.send(envelope);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("事件发送失败，eventId={}，eventType={}，aggregateId={}，errorType={}",
                    envelope.eventId(), envelope.eventType(), envelope.aggregateId(),
                    e.getClass().getName());
        }
    }
}
