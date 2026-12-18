package top.mddata.base.event.core.consume;

import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.subscription.EventSubscription;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import top.mddata.base.event.api.NonRetryableEventException;
import top.mddata.base.util.ContextUtil;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EventProcessorTest {

    private static final String GROUP = "group-a";

    private static final String SECRET_BUSINESS_MESSAGE = "业务异常 secret-payload token=abc";

    @AfterEach
    void clearThreadContext() {
        ContextUtil.remove();
        MDC.clear();
        Thread.interrupted();
    }

    // ---------- 远端消费：防重窗口 ----------

    @Test
    void remoteShouldSkipWhenGuardReportsSuccess() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ALREADY_SUCCESS);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        EventSubscription subscription = subscription(GROUP, listener);
        EventEnvelope envelope = envelope("event-1", "value");

        processor.processRemote(envelope, subscription);

        verify(listener, never()).handle(any());
        verify(guard, never()).markSuccess(anyString(), anyString());
        verify(guard, never()).release(anyString(), anyString());
    }

    @Test
    void remoteAcquiredShouldInvokeBusinessConvertPayloadAndMarkSuccess() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        List<ExamplePayload> received = new ArrayList<>();
        doAnswer(invocation -> {
            received.add(invocation.getArgument(0));
            return null;
        }).when(listener).handle(any());

        processor.processRemote(envelope("event-1", "hello"), subscription(GROUP, listener));

        assertThat(received).hasSize(1);
        assertThat(received.get(0).value()).isEqualTo("hello");
        verify(guard).markSuccess(GROUP, "event-1");
        verify(guard, never()).release(anyString(), anyString());
    }

    @Test
    void remoteProcessingShouldThrowInProgressWithoutInvokingBusiness() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.PROCESSING);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isInstanceOf(EventProcessingInProgressException.class)
                .hasMessageContaining(GROUP)
                .hasMessageContaining("event-1");

        verify(listener, never()).handle(any());
        verify(guard, never()).markSuccess(anyString(), anyString());
        verify(guard, never()).release(anyString(), anyString());
    }

    @Test
    void remoteIdempotencyEnabledWithoutGuardShouldFailFast() throws Exception {
        EventProcessor processor = processor(null);
        ExampleListener listener = mock(ExampleListener.class);

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("md-event-idempotent-redis");

        verify(listener, never()).handle(any());
    }

    @Test
    void remoteIdempotencyDisabledShouldBypassGuardEvenWhenGuardAbsent() throws Exception {
        EventProperties properties = new EventProperties();
        properties.getIdempotency().setEnabled(false);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);

        processor.processRemote(envelope("event-1", "value"), subscription(GROUP, listener));

        verify(listener).handle(any());
    }

    @Test
    void remoteIdempotencyDisabledShouldNeverTouchGuard() throws Exception {
        EventProperties properties = new EventProperties();
        properties.getIdempotency().setEnabled(false);
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        EventProcessor processor = processor(guard, properties);
        ExampleListener listener = mock(ExampleListener.class);

        processor.processRemote(envelope("event-1", "value"), subscription(GROUP, listener));

        verify(listener).handle(any());
        verifyNoInteractions(guard);
    }

    @Test
    void remoteGuardAcquireFailureMustNotInvokeBusiness() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        RuntimeException redisFailure = new RuntimeException("redis 连接失败 10.0.0.1:6379");
        when(guard.acquire(GROUP, "event-1")).thenThrow(redisFailure);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);

        // Redis/CacheOps 异常必须转换为无 cause 的安全异常：保留操作名与 errorType，
        // 不允许把含连接地址的原始异常或其消息传播给运输层
        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isExactlyInstanceOf(EventProcessingException.class)
                .hasMessageContaining("操作=acquire")
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageContaining("errorType=" + RuntimeException.class.getName())
                .hasMessageNotContaining("10.0.0.1:6379")
                .hasNoCause();

        verify(listener, never()).handle(any());
        verify(guard, never()).markSuccess(anyString(), anyString());
        verify(guard, never()).release(anyString(), anyString());
    }

    // ---------- 远端消费：异常脱敏与类型语义 ----------

    @Test
    void remoteBusinessFailureShouldReleaseAndPropagateSanitizedException() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .when(listener).handle(any());

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "secret-payload"), subscription(GROUP, listener)))
                .isExactlyInstanceOf(EventProcessingException.class)
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageContaining("errorType=" + RuntimeException.class.getName())
                .hasMessageNotContaining(SECRET_BUSINESS_MESSAGE)
                .hasMessageNotContaining("secret-payload")
                .hasNoCause();

        verify(guard).release(GROUP, "event-1");
        verify(guard, never()).markSuccess(anyString(), anyString());
    }

    @Test
    void remoteNonRetryableFailureShouldKeepTypeSemanticsWithoutLeakingMessage() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        NonRetryableEventException business =
                new NonRetryableEventException(SECRET_BUSINESS_MESSAGE);
        doThrow(business).when(listener).handle(any());

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isExactlyInstanceOf(NonRetryableEventException.class)
                .isNotSameAs(business)
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageContaining("errorType="
                        + NonRetryableEventException.class.getName())
                .hasMessageNotContaining(SECRET_BUSINESS_MESSAGE)
                .hasNoCause();

        verify(guard).release(GROUP, "event-1");
        verify(guard, never()).markSuccess(anyString(), anyString());
    }

    @Test
    void remotePayloadConversionFailureShouldReleaseAndThrowSafeException() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-bad")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        EventEnvelope badEnvelope = new EventEnvelope(
                "event-bad", "example.changed", 1, "test-app", null, Instant.now(),
                Map.of(), TextNode.valueOf("not-an-object"));

        assertThatThrownBy(() -> processor.processRemote(
                badEnvelope, subscription(GROUP, listener)))
                .isInstanceOf(EventSerializationException.class);

        verify(listener, never()).handle(any());
        verify(guard).release(GROUP, "event-bad");
        verify(guard, never()).markSuccess(anyString(), anyString());
    }

    @Test
    void remoteMarkSuccessFailureMustPropagateSafeExceptionAndNeverRelease() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        RuntimeException redisFailure = new RuntimeException("markSuccess 失败 10.0.0.1:6379");
        doThrow(redisFailure).when(guard).markSuccess(GROUP, "event-1");
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isExactlyInstanceOf(EventProcessingException.class)
                .hasMessageContaining("操作=markSuccess")
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageNotContaining("10.0.0.1:6379")
                .hasNoCause();

        verify(listener).handle(any());
        // markSuccess 失败不得 release：否则 PROCESSING 被删、SUCCESS 未写，消息会被并发重复消费
        verify(guard, never()).release(anyString(), anyString());
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    @Test
    void remoteReleaseFailureShouldStillFailWithSafeException() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        doThrow(new RuntimeException("release 失败 10.0.0.1:6379")).when(guard)
                .release(GROUP, "event-1");
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .when(listener).handle(any());

        // 业务失败与 release 失败同时发生时，运输层仍必须收到安全的失败异常并触发重试，
        // 业务消息、Redis 原始消息都不能外泄，且不能携带 cause
        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .isExactlyInstanceOf(EventProcessingException.class)
                .hasMessageContaining("操作=release")
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageContaining("errorType=" + RuntimeException.class.getName())
                .hasMessageNotContaining("release 失败")
                .hasMessageNotContaining("10.0.0.1:6379")
                .hasMessageNotContaining(SECRET_BUSINESS_MESSAGE)
                .hasNoCause();
    }

    // ---------- 上下文恢复与清理 ----------

    @Test
    void remoteShouldRestoreFullContextAndClearAfterProcess() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-ctx")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        List<String> seenInBusiness = new ArrayList<>();
        doAnswer(invocation -> {
            seenInBusiness.add(ContextUtil.get("trace"));
            seenInBusiness.add(MDC.get("trace"));
            return null;
        }).when(listener).handle(any());

        processor.processRemote(envelope("event-ctx", "value",
                Map.of("trace", "trace-remote-1")), subscription(GROUP, listener));

        assertThat(seenInBusiness).containsExactly("trace-remote-1", "trace-remote-1");
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    @Test
    void localShouldRestoreFullContextAndClearAfterProcess() throws Exception {
        EventProperties properties = retryProperties(1, Duration.ofMillis(1), 1.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        List<String> seenInBusiness = new ArrayList<>();
        doAnswer(invocation -> {
            seenInBusiness.add(ContextUtil.get("trace"));
            seenInBusiness.add(MDC.get("trace"));
            return null;
        }).when(listener).handle(any());

        processor.processLocal(envelope("event-ctx", "value",
                Map.of("trace", "trace-local-1")), subscription(GROUP, listener));

        assertThat(seenInBusiness).containsExactly("trace-local-1", "trace-local-1");
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    @Test
    void localShouldRestoreCallerContextWhenRunningOnPublisherThread() throws Exception {
        EventProperties properties = retryProperties(1, Duration.ofMillis(1), 1.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        ContextUtil.getLocalMap().put("trace", "caller-context");
        ContextUtil.getLocalMap().put("callerOnly", "keep");
        MDC.put("trace", "caller-mdc");
        MDC.put("callerOnly", "keep-mdc");

        processor.processLocal(envelope("event-ctx", "value",
                Map.of("trace", "event-trace")), subscription(GROUP, listener));

        assertThat(ContextUtil.getLocalMap())
                .containsEntry("trace", "caller-context")
                .containsEntry("callerOnly", "keep");
        assertThat(MDC.get("trace")).isEqualTo("caller-mdc");
        assertThat(MDC.get("callerOnly")).isEqualTo("keep-mdc");
    }

    @Test
    @SuppressWarnings("unchecked")
    void remoteContextWithNullValueShouldIgnoreNullEntryInvokeAndClear() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-null")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        List<String> seenInBusiness = new ArrayList<>();
        doAnswer(invocation -> {
            seenInBusiness.add(ContextUtil.get("trace"));
            seenInBusiness.add(MDC.get("trace"));
            seenInBusiness.add(ContextUtil.get("nullish"));
            seenInBusiness.add(MDC.get("nullish"));
            return null;
        }).when(listener).handle(any());
        // ConcurrentHashMap 不允许 null 键值，恢复时必须先过滤，否则直接 NPE、业务无法执行
        Map<String, String> context = new java.util.HashMap<>();
        context.put("trace", "trace-null-1");
        context.put("nullish", null);

        processor.processRemote(envelope("event-null", "value", context),
                subscription(GROUP, listener));

        assertThat(seenInBusiness).containsExactly(
                "trace-null-1", "trace-null-1", "", null);
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
        assertThat(MDC.get("nullish")).isNull();
        verify(guard).markSuccess(GROUP, "event-null");
    }

    @Test
    void remoteFailureAfterAcquireButBeforeSuccessShouldReleaseAndClearContext() throws Exception {
        // 用受控异常模拟 acquire 成功后、业务成功前（恢复后载荷转换阶段）失败：
        // 必须 release、清理 ContextUtil/MDC，并传播无敏感内容的安全异常
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventSerializer serializer = mock(EventSerializer.class);
        RuntimeException conversionFailure =
                new RuntimeException("载荷处理失败 secret-token 10.0.0.1:6379");
        when(serializer.convertPayload(any(EventEnvelope.class), any(Class.class)))
                .thenThrow(conversionFailure);
        EventProcessor processor = processor(serializer, guard, new EventProperties());
        ExampleListener listener = mock(ExampleListener.class);

        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value", Map.of("trace", "trace-restore-1")),
                subscription(GROUP, listener)))
                .isExactlyInstanceOf(EventProcessingException.class)
                .hasMessageContaining("event-1")
                .hasMessageContaining(GROUP)
                .hasMessageContaining("errorType=" + RuntimeException.class.getName())
                .hasMessageNotContaining("secret-token")
                .hasMessageNotContaining("10.0.0.1")
                .hasNoCause();

        verify(listener, never()).handle(any());
        verify(guard).release(GROUP, "event-1");
        verify(guard, never()).markSuccess(anyString(), anyString());
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    @Test
    void localFailureAfterRestoreShouldStillClearContextAndLogSafely() throws Exception {
        EventProperties properties = retryProperties(2, Duration.ofMillis(1), 1.0);
        EventSerializer serializer = mock(EventSerializer.class);
        when(serializer.convertPayload(any(EventEnvelope.class), any(Class.class)))
                .thenThrow(new RuntimeException("载荷处理失败 secret-token 10.0.0.1:6379"));
        EventProcessor processor = processor(serializer, null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        ListAppender<ILoggingEvent> appender = attachAppender();

        try {
            assertThatCode(() -> processor.processLocal(
                    envelope("event-1", "value", Map.of("trace", "trace-local-restore")),
                    subscription(GROUP, listener)))
                    .doesNotThrowAnyException();

            verify(listener, never()).handle(any());
            assertThat(ContextUtil.getLocalMap()).isEmpty();
            assertThat(MDC.get("trace")).isNull();
            ILoggingEvent logEvent = appender.list.get(0);
            assertThat(logEvent.getThrowableProxy()).isNull();
            assertThat(logEvent.getFormattedMessage())
                    .contains("event-1").contains(GROUP)
                    .doesNotContain("secret-token").doesNotContain("10.0.0.1");
        } finally {
            detachAppender(appender);
        }
    }

    // ---------- Bean 与方法匹配校验 ----------

    @Test
    void beanNotInstanceOfDeclaringClassShouldFailFastBeforeConsume() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        EventProcessor processor = processor(guard);
        Method method = ExampleListener.class.getMethod("handle", ExamplePayload.class);
        Object unrelatedBean = new Object();
        EventSubscription mismatch = new EventSubscription(
                "example.changed", 1, ExamplePayload.class, GROUP, "", unrelatedBean, method);

        assertThatThrownBy(() -> processor.processRemote(envelope("event-1", "value"), mismatch))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不匹配");
        assertThatThrownBy(() -> processor.processLocal(envelope("event-1", "value"), mismatch))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不匹配");

        verifyNoInteractions(guard);
    }

    @Test
    void nonPublicListenerMethodShouldBeMadeAccessibleBeforeAcquire() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        PrivateMethodHandleTarget listener = new PrivateMethodHandleTarget();
        Method method = PrivateMethodHandleTarget.class.getDeclaredMethod(
                "handle", ExamplePayload.class);
        // 故意不调用 setAccessible(true)，由处理器自行 canAccess + trySetAccessible
        assertThat(method.canAccess(listener)).isFalse();
        EventSubscription subscription = new EventSubscription(
                "example.changed", 1, ExamplePayload.class, GROUP, "", listener, method);

        processor.processRemote(envelope("event-1", "hello"), subscription);

        assertThat(listener.received).hasSize(1);
        assertThat(listener.received.get(0).value()).isEqualTo("hello");
        verify(guard).markSuccess(GROUP, "event-1");
    }

    // ---------- Error 不包装 ----------

    @Test
    void remoteBusinessErrorShouldPropagateRawAfterReleaseAndCleanup() throws Exception {
        EventConsumeGuard guard = mock(EventConsumeGuard.class);
        when(guard.acquire(GROUP, "event-1")).thenReturn(EventConsumeOutcome.ACQUIRED);
        EventProcessor processor = processor(guard);
        ExampleListener listener = mock(ExampleListener.class);
        Error fatal = new OutOfMemoryError("致命错误 secret-token");
        doThrow(fatal).when(listener).handle(any());

        // Error 属于 JVM 致命错误，不得包装成 EventProcessingException，原样抛出
        assertThatThrownBy(() -> processor.processRemote(
                envelope("event-1", "value", Map.of("trace", "trace-error")),
                subscription(GROUP, listener)))
                .isExactlyInstanceOf(OutOfMemoryError.class)
                .isSameAs(fatal)
                .hasMessageContaining("secret-token");

        verify(guard).release(GROUP, "event-1");
        verify(guard, never()).markSuccess(anyString(), anyString());
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    @Test
    void localBusinessErrorShouldPropagateRawWithoutRetryAndCleanup() throws Exception {
        EventProperties properties = retryProperties(3, Duration.ofHours(1), 2.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        Error fatal = new StackOverflowError("致命错误 secret-token");
        doThrow(fatal).when(listener).handle(any());

        assertThatThrownBy(() -> processor.processLocal(
                envelope("event-1", "value", Map.of("trace", "trace-local-error")),
                subscription(GROUP, listener)))
                .isExactlyInstanceOf(StackOverflowError.class)
                .isSameAs(fatal)
                .hasMessageContaining("secret-token");

        // Error 不参与本地重试，只调用一次
        verify(listener, times(1)).handle(any());
        assertThat(ContextUtil.getLocalMap()).isEmpty();
        assertThat(MDC.get("trace")).isNull();
    }

    // ---------- 本地重试 ----------

    @Test
    void localShouldRetryUntilSuccessWithBackoff() throws Exception {
        EventProperties properties = retryProperties(3, Duration.ofMillis(10), 2.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .doNothing()
                .when(listener).handle(any());

        long start = System.nanoTime();
        assertThatCode(() -> processor.processLocal(
                envelope("event-1", "value"), subscription(GROUP, listener)))
                .doesNotThrowAnyException();
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        verify(listener, times(3)).handle(any());
        // 首次退避 10ms，第二次退避 20ms
        assertThat(elapsedMillis).isGreaterThanOrEqualTo(25);
    }

    @Test
    void localNonRetryableShouldNotInvokeSecondTime() throws Exception {
        EventProperties properties = retryProperties(3, Duration.ofHours(1), 2.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new NonRetryableEventException(SECRET_BUSINESS_MESSAGE))
                .when(listener).handle(any());
        ListAppender<ILoggingEvent> appender = attachAppender();

        try {
            processor.processLocal(envelope("event-1", "value"),
                    subscription(GROUP, listener));

            verify(listener, times(1)).handle(any());
            assertThat(appender.list).hasSize(1);
            ILoggingEvent logEvent = appender.list.get(0);
            assertThat(logEvent.getThrowableProxy()).isNull();
            assertThat(logEvent.getFormattedMessage())
                    .contains("event-1").contains(GROUP).contains("attempt=1")
                    .contains("errorType=" + NonRetryableEventException.class.getName())
                    .doesNotContain(SECRET_BUSINESS_MESSAGE);
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void localRetryExhaustedShouldLogSafeFieldsAndReturn() throws Exception {
        EventProperties properties = retryProperties(2, Duration.ofMillis(1), 2.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .when(listener).handle(any());
        ListAppender<ILoggingEvent> appender = attachAppender();

        try {
            assertThatCode(() -> processor.processLocal(
                    envelope("event-1", "secret-payload"), subscription(GROUP, listener)))
                    .doesNotThrowAnyException();

            verify(listener, times(2)).handle(any());
            assertThat(appender.list).hasSize(1);
            ILoggingEvent logEvent = appender.list.get(0);
            // 日志事件不得携带原始异常对象，其 message 可能含 payload/token
            assertThat(logEvent.getThrowableProxy()).isNull();
            assertThat(logEvent.getFormattedMessage())
                    .contains("event-1").contains(GROUP).contains("attempt=2")
                    .contains("errorType=" + RuntimeException.class.getName())
                    .doesNotContain(SECRET_BUSINESS_MESSAGE)
                    .doesNotContain("secret-payload");
            assertThat(ContextUtil.getLocalMap()).isEmpty();
            assertThat(MDC.get("trace")).isNull();
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void localInterruptedDuringBackoffShouldRestoreInterruptFlagAndStop() throws Exception {
        EventProperties properties = retryProperties(3, Duration.ofSeconds(30), 2.0);
        EventProcessor processor = processor(null, properties);
        ExampleListener listener = mock(ExampleListener.class);
        doThrow(new RuntimeException(SECRET_BUSINESS_MESSAGE))
                .when(listener).handle(any());

        Thread.currentThread().interrupt();
        try {
            processor.processLocal(envelope("event-1", "value"),
                    subscription(GROUP, listener));

            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(listener, times(1)).handle(any());
        } finally {
            Thread.interrupted();
        }
    }

    // ---------- 辅助方法 ----------

    private EventProcessor processor(EventConsumeGuard guard) {
        return processor(guard, new EventProperties());
    }

    private EventProcessor processor(EventConsumeGuard guard, EventProperties properties) {
        return processor(new EventSerializer(), guard, properties);
    }

    @SuppressWarnings("unchecked")
    private EventProcessor processor(EventSerializer serializer, EventConsumeGuard guard,
            EventProperties properties) {
        ObjectProvider<EventConsumeGuard> guardProvider = mock(ObjectProvider.class);
        if (guard != null) {
            doReturn(guard).when(guardProvider).getIfAvailable();
        }
        return new EventProcessor(serializer, properties, guardProvider);
    }

    private static EventProperties retryProperties(int maxAttempts, Duration initialBackoff,
            double multiplier) {
        EventProperties properties = new EventProperties();
        EventProperties.Consumer consumer = new EventProperties.Consumer();
        consumer.setMaxAttempts(maxAttempts);
        consumer.setInitialBackoff(initialBackoff);
        consumer.setMultiplier(multiplier);
        properties.getConsumer().getGroups().put(GROUP, consumer);
        return properties;
    }

    private static EventSubscription subscription(String group, ExampleListener listener)
            throws Exception {
        Method method = ExampleListener.class.getMethod("handle", ExamplePayload.class);
        method.setAccessible(true);
        return new EventSubscription(
                "example.changed", 1, ExamplePayload.class, group, "", listener, method);
    }

    private static EventEnvelope envelope(String eventId, String value) {
        return envelope(eventId, value, Map.of());
    }

    private static EventEnvelope envelope(String eventId, String value,
            Map<String, String> context) {
        com.fasterxml.jackson.databind.JsonNode payload =
                new EventSerializer().valueToTree(new ExamplePayload(value));
        return new EventEnvelope(eventId, "example.changed", 1, "test-app", null,
                Instant.now(), context, payload);
    }

    private static ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(EventProcessor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(EventProcessor.class)).detachAppender(appender);
    }

    interface ExampleListener {

        void handle(ExamplePayload payload);
    }

    record ExamplePayload(String value) {
    }
}

/**
 * 同包独立顶层类，private 监听方法对 EventProcessorTest（调用方）不可直接访问，
 * 用于验证处理器在 acquire 前执行 canAccess/trySetAccessible。
 */
final class PrivateMethodHandleTarget {

    final List<EventProcessorTest.ExamplePayload> received = new ArrayList<>();

    private void handle(EventProcessorTest.ExamplePayload payload) {
        received.add(payload);
    }
}
