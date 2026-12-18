package top.mddata.base.event.core.publish;

import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.transport.EventTransport;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.subscription.EventSubscription;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.base.event.api.PublishPhase;
import top.mddata.base.util.ContextUtil;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventPublisherImplTest {

    @AfterEach
    void clearThreadContext() {
        ContextUtil.remove();
    }

    private EventPublisherImpl publisher(RecordingTransport transport) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.application.name", "test-app");
        return new EventPublisherImpl(transport, new EventSerializer(), environment);
    }

    private static void beginTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private static void clearTransaction() {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private static void fireAfterCommit() {
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
    }

    @Test
    void afterCommitRequiredShouldSendOnlyAfterCommit() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);
        ExampleEvent event = new ExampleEvent("payload");

        beginTransaction();
        try {
            publisher.publish(event);
            assertThat(transport.envelopes).isEmpty();

            fireAfterCommit();
            assertThat(transport.envelopes).hasSize(1);
        } finally {
            clearTransaction();
        }
    }

    @Test
    void afterCommitRequiredWithoutTransactionMustFailFast() {
        EventPublisherImpl publisher = publisher(new RecordingTransport("spring", false));

        assertThatThrownBy(() -> publisher.publish(new ExampleEvent("payload")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AFTER_COMMIT_REQUIRED")
                .hasMessageContaining("example.changed");
    }

    @Test
    void afterCommitRequiredWithoutTransactionShouldFailBeforeSerializingPayload() {
        EventPublisherImpl publisher = publisher(new RecordingTransport("spring", false));

        // 若先构造信封会触发载荷序列化并抛 EventSerializationException，
        // 事务判断前移后必须只抛事务异常
        assertThatThrownBy(() -> publisher.publish(new ExampleEvent(new SelfReference())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AFTER_COMMIT_REQUIRED")
                .hasMessageContaining("example.changed");
    }

    @Test
    void activeTransactionWithoutSynchronizationShouldFailFastBeforeBuildingEnvelope() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> publisher.publish(new FlexibleEvent(new SelfReference())))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("事务同步")
                    .hasMessageContaining("example.flexible");
            assertThat(transport.envelopes).isEmpty();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void afterCommitRequiredShouldNotSendOnRollback() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        beginTransaction();
        try {
            publisher.publish(new ExampleEvent("payload"));

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(synchronization -> synchronization.afterCompletion(
                            TransactionSynchronization.STATUS_ROLLED_BACK));

            assertThat(transport.envelopes).isEmpty();
        } finally {
            clearTransaction();
        }
    }

    @Test
    void immediateShouldSendAtOnceEvenWithinTransaction() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        beginTransaction();
        try {
            publisher.publish(new ImmediateEvent("payload"));

            assertThat(transport.envelopes).hasSize(1);
            // IMMEDIATE 不注册事务回调，提交动作不会导致重复发送
            fireAfterCommit();
            assertThat(transport.envelopes).hasSize(1);
        } finally {
            clearTransaction();
        }
    }

    @Test
    void afterCommitOrImmediateShouldSendAtOnceWithoutTransaction() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        publisher.publish(new FlexibleEvent("payload"));

        assertThat(transport.envelopes).hasSize(1);
    }

    @Test
    void afterCommitOrImmediateShouldWaitForCommitWithinTransaction() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        beginTransaction();
        try {
            publisher.publish(new FlexibleEvent("payload"));
            assertThat(transport.envelopes).isEmpty();

            fireAfterCommit();
            assertThat(transport.envelopes).hasSize(1);
        } finally {
            clearTransaction();
        }
    }

    @Test
    void phaseOverrideShouldWinOverDefinition() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        // 定义为 IMMEDIATE 的事件，被覆盖为 AFTER_COMMIT_REQUIRED 后无事务必须失败
        assertThatThrownBy(() -> publisher.publish(
                new ImmediateEvent("payload"), PublishPhase.AFTER_COMMIT_REQUIRED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AFTER_COMMIT_REQUIRED");

        // 定义为 AFTER_COMMIT_REQUIRED 的事件，被覆盖为 IMMEDIATE 后无事务直接发送
        assertThatCode(() -> publisher.publish(
                new ExampleEvent("payload"), PublishPhase.IMMEDIATE)).doesNotThrowAnyException();
        assertThat(transport.envelopes).hasSize(1);
    }

    @Test
    void eventWithoutDefinitionShouldFailFast() {
        EventPublisherImpl publisher = publisher(new RecordingTransport("spring", false));

        assertThatThrownBy(() -> publisher.publish(new UnannotatedEvent("payload")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("@MdpEventDefinition")
                .hasMessageContaining(UnannotatedEvent.class.getName());
    }

    @Test
    void nullEventShouldFailFast() {
        EventPublisherImpl publisher = publisher(new RecordingTransport("spring", false));

        assertThatThrownBy(() -> publisher.publish(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("事件不能为空");
    }

    @Test
    void envelopeShouldCarrySourceVersionAggregateContextPayloadAndEventId() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);
        ContextUtil.set("trace", "trace-1");

        publisher.publish(new AggregateEvent("agg-1", "hello"));

        EventEnvelope envelope = transport.envelopes.get(0);
        assertThat(envelope.source()).isEqualTo("test-app");
        assertThat(envelope.eventType()).isEqualTo("example.aggregate");
        assertThat(envelope.version()).isEqualTo(2);
        assertThat(envelope.aggregateId()).isEqualTo("agg-1");
        assertThat(envelope.context()).containsEntry("trace", "trace-1");
        assertThat(envelope.payload().get("value").asText()).isEqualTo("hello");
        assertThat(envelope.eventId()).matches("[0-9a-f]{32}");
        assertThat(envelope.occurredAt()).isNotNull();
    }

    @Test
    void eventIdAndContextShouldBeCapturedAtPublishTimeAndReusedAfterCommit() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        beginTransaction();
        try {
            ContextUtil.set("trace", "trace-at-publish");
            publisher.publish(new ExampleEvent("payload"));
            assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);

            // 发布返回后再改上下文，提交时发出的信封必须复用发布时刻生成的信封
            ContextUtil.set("trace", "trace-after-publish");
            fireAfterCommit();

            EventEnvelope envelope = transport.envelopes.get(0);
            assertThat(envelope.eventId()).matches("[0-9a-f]{32}");
            assertThat(envelope.context()).containsEntry("trace", "trace-at-publish");
        } finally {
            clearTransaction();
        }
    }

    @Test
    void twoPublishesShouldGenerateDistinctEventIds() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        publisher.publish(new ImmediateEvent("a"));
        publisher.publish(new ImmediateEvent("b"));

        assertThat(transport.envelopes).hasSize(2);
        assertThat(transport.envelopes.get(0).eventId())
                .isNotEqualTo(transport.envelopes.get(1).eventId());
    }

    @Test
    void sendFailureShouldBeSwallowedAndLogOnlyIdentifiers() {
        Logger logger = (Logger) LoggerFactory.getLogger(EventPublisherImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            RecordingTransport transport = new RecordingTransport("spring", false);
            transport.failure = new RuntimeException("运输故障");
            EventPublisherImpl publisher = publisher(transport);
            ContextUtil.set("trace", "secret-context-value");

            assertThatCode(() -> publisher.publish(
                    new ImmediateEvent("secret-payload-value", "agg-1")))
                    .doesNotThrowAnyException();

            assertThat(appender.list).hasSize(1);
            ILoggingEvent loggingEvent = appender.list.get(0);
            // 第三方 MQ 异常的 message/cause 可能含 payload 或凭证，日志事件不得携带异常对象
            assertThat(loggingEvent.getThrowableProxy()).isNull();
            String message = loggingEvent.getFormattedMessage();
            assertThat(message).contains("事件发送失败")
                    .contains(transport.envelopes.get(0).eventId())
                    .contains("example.immediate").contains("agg-1")
                    .contains("errorType=" + RuntimeException.class.getName())
                    .doesNotContain("运输故障")
                    .doesNotContain("secret-payload-value")
                    .doesNotContain("secret-context-value");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void payloadSerializationFailureShouldPropagateAndNothingSent() {
        RecordingTransport transport = new RecordingTransport("spring", false);
        EventPublisherImpl publisher = publisher(transport);

        assertThatThrownBy(() -> publisher.publish(new ImmediateEvent(new SelfReference())))
                .isInstanceOf(EventSerializationException.class);
        assertThat(transport.envelopes).isEmpty();
    }

    static final class RecordingTransport implements EventTransport {

        private final String type;
        private final boolean remote;
        private final List<EventEnvelope> envelopes = new ArrayList<>();
        private RuntimeException failure;

        RecordingTransport(String type, boolean remote) {
            this.type = type;
            this.remote = remote;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public boolean remote() {
            return remote;
        }

        @Override
        public void send(EventEnvelope envelope) {
            envelopes.add(envelope);
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void start(EventSubscription subscription, EventHandler handler) {
        }
    }

    @MdpEventDefinition(type = "example.changed", phase = PublishPhase.AFTER_COMMIT_REQUIRED)
    static final class ExampleEvent implements MdpEvent<Object> {

        private final Object payload;

        ExampleEvent(Object payload) {
            this.payload = payload;
        }

        @Override
        public Object getPayload() {
            return payload;
        }
    }

    @MdpEventDefinition(type = "example.immediate", phase = PublishPhase.IMMEDIATE)
    static final class ImmediateEvent implements MdpEvent<Object> {

        private final Object payload;
        private final String aggregateId;

        ImmediateEvent(Object payload) {
            this(payload, null);
        }

        ImmediateEvent(Object payload, String aggregateId) {
            this.payload = payload;
            this.aggregateId = aggregateId;
        }

        @Override
        public Object getPayload() {
            return payload;
        }

        @Override
        public String getAggregateId() {
            return aggregateId;
        }
    }

    @MdpEventDefinition(type = "example.flexible",
            phase = PublishPhase.AFTER_COMMIT_OR_IMMEDIATE)
    static final class FlexibleEvent implements MdpEvent<Object> {

        private final Object payload;

        FlexibleEvent(Object payload) {
            this.payload = payload;
        }

        @Override
        public Object getPayload() {
            return payload;
        }
    }

    @MdpEventDefinition(type = "example.aggregate", version = 2, phase = PublishPhase.IMMEDIATE)
    static final class AggregateEvent implements MdpEvent<ExamplePayload> {

        private final String aggregateId;
        private final ExamplePayload payload;

        AggregateEvent(String aggregateId, String value) {
            this.aggregateId = aggregateId;
            this.payload = new ExamplePayload(value);
        }

        @Override
        public ExamplePayload getPayload() {
            return payload;
        }

        @Override
        public String getAggregateId() {
            return aggregateId;
        }
    }

    record ExamplePayload(String value) {
    }

    static final class UnannotatedEvent implements MdpEvent<String> {

        private final String payload;

        UnannotatedEvent(String payload) {
            this.payload = payload;
        }

        @Override
        public String getPayload() {
            return payload;
        }
    }

    /** 直接自引用触发 Jackson 循环引用错误，用于模拟载荷序列化失败。 */
    static final class SelfReference {

        private final SelfReference self = this;
    }
}
