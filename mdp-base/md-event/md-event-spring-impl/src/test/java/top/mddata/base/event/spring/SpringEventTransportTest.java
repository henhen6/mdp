package top.mddata.base.event.spring;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.NestedExceptionUtils;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.event.core.consume.EventConsumeGuard;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.EventTransport;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.transport.SelectedEventTransport;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SpringEventTransport} 单元测试与核心/本地运输自动装配的容器测试。
 */
class SpringEventTransportTest {

    private final ApplicationContextRunner coreRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(EventCoreAutoConfiguration.class));

    private final ApplicationContextRunner fullRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    EventCoreAutoConfiguration.class, SpringEventAutoConfiguration.class));

    @BeforeEach
    void resetStaticCounters() {
        CountingListener.CALLS.set(0);
        NamedExecutorConfiguration.RUNS.set(0);
        LocalEventCaptureConfiguration.RECEIVED.set(null);
    }

    // ---------- 本地运输单元测试 ----------

    @Test
    void localEventShouldOnlyInvokeMatchingSubscription() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        Executor executor = Runnable::run;
        when(beanFactory.getBean("mdAsync", Executor.class)).thenReturn(executor);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        EventSubscription subscription = subscription("group-a", "example.changed", "");
        AtomicInteger calls = new AtomicInteger();
        transport.start(subscription, envelope -> calls.incrementAndGet());

        transport.onLocal(new LocalEvent(envelope("example.changed")));

        assertThat(calls).hasValue(1);
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void localEventShouldIgnoreDifferentEventTypeAndVersion() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        when(beanFactory.getBean("getAsyncExecutor", Executor.class))
                .thenReturn((Executor) Runnable::run);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        AtomicInteger calls = new AtomicInteger();
        transport.start(subscription("group-a", "example.changed", ""),
                envelope -> calls.incrementAndGet());

        transport.onLocal(new LocalEvent(envelope("example.deleted")));
        transport.onLocal(new LocalEvent(envelope("example.changed", 2)));

        assertThat(calls).hasValue(0);
    }

    @Test
    void sendShouldPublishLocalEvent() throws Exception {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        EventEnvelope envelope = envelope("example.changed");

        transport.send(envelope);

        verify(publisher).publishEvent(new LocalEvent(envelope));
    }

    @Test
    void customExecutorShouldBeResolvedByBeanName() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        Executor customExecutor = mock(Executor.class);
        when(beanFactory.getBean("apiCallLogExecutor", Executor.class))
                .thenReturn(customExecutor);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        transport.start(subscription("group-a", "example.changed", "apiCallLogExecutor"),
                envelope -> { });

        transport.onLocal(new LocalEvent(envelope("example.changed")));

        verify(customExecutor).execute(any(Runnable.class));
        verify(beanFactory, never()).getBean(eq("getAsyncExecutor"), eq(Executor.class));
        verify(beanFactory, never()).getBean(eq("mdAsync"), eq(Executor.class));
    }

    @Test
    void defaultExecutorShouldPreferGetAsyncExecutorBean() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        Executor primaryExecutor = mock(Executor.class);
        when(beanFactory.getBean("getAsyncExecutor", Executor.class))
                .thenReturn(primaryExecutor);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        transport.start(subscription("group-a", "example.changed", ""), envelope -> { });

        transport.onLocal(new LocalEvent(envelope("example.changed")));

        verify(primaryExecutor).execute(any(Runnable.class));
        verify(beanFactory, never()).getBean(eq("mdAsync"), eq(Executor.class));
    }

    @Test
    void startWithMissingNamedExecutorShouldFailFastBeforeAnyEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        when(beanFactory.getBean("missing-executor", Executor.class))
                .thenThrow(new org.springframework.beans.factory
                        .NoSuchBeanDefinitionException("missing-executor"));

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        AtomicInteger calls = new AtomicInteger();

        // 配置错误必须在启动订阅时暴露，不能延迟到首条事件
        assertThatThrownBy(() -> transport.start(
                subscription("group-a", "example.changed", "missing-executor"),
                envelope -> calls.incrementAndGet()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing-executor")
                .hasMessageContaining("group-a");

        transport.onLocal(new LocalEvent(envelope("example.changed")));
        assertThat(calls).hasValue(0);
    }

    @Test
    void startWithWrongTypedNamedExecutorShouldFailFast() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        when(beanFactory.getBean("wrong-executor", Executor.class))
                .thenThrow(new org.springframework.beans.factory.BeanNotOfRequiredTypeException(
                        "wrong-executor", Executor.class, String.class));

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);

        assertThatThrownBy(() -> transport.start(
                subscription("group-a", "example.changed", "wrong-executor"),
                envelope -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("wrong-executor")
                .hasMessageContaining("group-a");
    }

    @Test
    void rejectedExecutorShouldNotBlockOtherMatchingSubscriptions() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        Executor rejecting = mock(Executor.class);
        doThrow(new java.util.concurrent.RejectedExecutionException("队列已满"))
                .when(rejecting).execute(any(Runnable.class));
        Executor working = mock(Executor.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(working).execute(any(Runnable.class));
        when(beanFactory.getBean("rejecting", Executor.class)).thenReturn(rejecting);
        when(beanFactory.getBean("working", Executor.class)).thenReturn(working);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        AtomicInteger groupACalls = new AtomicInteger();
        AtomicInteger groupBCalls = new AtomicInteger();
        transport.start(subscription("group-a", "example.changed", "rejecting"),
                envelope -> groupACalls.incrementAndGet());
        transport.start(subscription("group-b", "example.changed", "working"),
                envelope -> groupBCalls.incrementAndGet());

        // 第一个执行器拒绝投递时异常不得传播，也不得阻断第二个消费组
        transport.onLocal(new LocalEvent(envelope("example.changed")));

        assertThat(groupACalls).hasValue(0);
        assertThat(groupBCalls).hasValue(1);
    }

    @Test
    void defaultExecutorLookupFailureWarnShouldContainBeanNameAndErrorType() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(SpringEventTransport.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
            ConfigurableListableBeanFactory beanFactory =
                    mock(ConfigurableListableBeanFactory.class);
            when(beanFactory.getBean("getAsyncExecutor", Executor.class))
                    .thenThrow(new org.springframework.beans.factory
                            .BeanNotOfRequiredTypeException(
                                    "getAsyncExecutor", Executor.class, String.class));
            when(beanFactory.getBean("mdAsync", Executor.class))
                    .thenThrow(new org.springframework.beans.factory
                            .NoSuchBeanDefinitionException("mdAsync"));

            SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
            transport.start(subscription("group-a", "example.changed", ""), envelope -> { });

            assertThat(appender.list).hasSize(1);
            String message = appender.list.get(0).getFormattedMessage();
            assertThat(message).contains("getAsyncExecutor")
                    .contains("BeanNotOfRequiredTypeException");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void noExecutorBeanShouldRunOnPublishingThreadAsTestBackstop() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        // 未打桩的 getBean 一律返回 null，模拟未引入 md-boot 的最小测试环境

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        AtomicInteger calls = new AtomicInteger();
        transport.start(subscription("group-a", "example.changed", ""),
                envelope -> calls.incrementAndGet());

        transport.onLocal(new LocalEvent(envelope("example.changed")));

        assertThat(calls).hasValue(1);
    }

    @Test
    void stopShouldClearAllSubscriptions() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ConfigurableListableBeanFactory beanFactory =
                mock(ConfigurableListableBeanFactory.class);
        when(beanFactory.getBean("mdAsync", Executor.class))
                .thenReturn((Executor) Runnable::run);

        SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
        AtomicInteger calls = new AtomicInteger();
        transport.start(subscription("group-a", "example.changed", ""),
                envelope -> calls.incrementAndGet());

        transport.stop();
        transport.onLocal(new LocalEvent(envelope("example.changed")));

        assertThat(calls).hasValue(0);
    }

    // ---------- 自动装配容器测试 ----------

    @Test
    void singleFakeTransportShouldBeAutoSelected() {
        coreRunner.withUserConfiguration(SingleFakeTransportConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SelectedEventTransport.class);
                    SelectedEventTransport selected =
                            context.getBean(SelectedEventTransport.class);
                    assertThat(selected.type()).isEqualTo("fake");
                    assertThat(selected.remote()).isFalse();
                });
    }

    @Test
    void noTransportShouldFailWithServerPomHint() {
        coreRunner.run(context -> {
            assertThat(context).hasFailed();
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(
                    context.getStartupFailure());
            assertThat(cause.getMessage()).contains("Server POM");
        });
    }

    @Test
    void disabledConsumerGroupShouldNotStartSubscription() {
        coreRunner.withUserConfiguration(SingleFakeTransportConfiguration.class,
                        ListenerConfiguration.class)
                .withPropertyValues("mdp.event.consumer.groups.group-a.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingTransport transport = context.getBean(RecordingTransport.class);
                    assertThat(transport.starts).isEmpty();
                });
    }

    @Test
    void enabledConsumerGroupShouldStartSubscriptionWithSelectedTransport() {
        coreRunner.withUserConfiguration(SingleFakeTransportConfiguration.class,
                        ListenerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingTransport transport = context.getBean(RecordingTransport.class);
                    assertThat(transport.starts).hasSize(1);
                    EventSubscription subscription = transport.starts.get(0);
                    assertThat(subscription.group()).isEqualTo("group-a");
                    assertThat(subscription.eventType()).isEqualTo("example.changed");
                });
    }

    @Test
    void remoteTransportWithIdempotencyEnabledButNoGuardShouldFailFast() {
        coreRunner.withUserConfiguration(RemoteFakeTransportConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    Throwable cause = NestedExceptionUtils.getMostSpecificCause(
                            context.getStartupFailure());
                    assertThat(cause.getMessage())
                            .contains("md-event-idempotent-redis")
                            .contains("Server POM");
                });
    }

    @Test
    void remoteTransportWithGuardShouldStartWithoutRedisFailure() {
        coreRunner.withUserConfiguration(RemoteFakeTransportConfiguration.class,
                        GuardConfiguration.class, ListenerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingTransport transport = context.getBean(RecordingTransport.class);
                    assertThat(transport.starts).hasSize(1);
                });
    }

    @Test
    void nonSelectedTransportMustNotStartConsumer() {
        coreRunner.withUserConfiguration(TwoFakeTransportsConfiguration.class,
                        ListenerConfiguration.class)
                .withPropertyValues("mdp.event.transport=fake-a")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("fakeBTransport");
                    RecordingTransport selected =
                            (RecordingTransport) context.getBean("fakeATransport");
                    RecordingTransport ignored =
                            (RecordingTransport) context.getBean("fakeBTransport");
                    assertThat(selected.starts).hasSize(1);
                    assertThat(ignored.starts).isEmpty();
                });
    }

    @Test
    void contextCloseShouldStopOnlySelectedTransport() {
        coreRunner.withUserConfiguration(TwoFakeTransportsConfiguration.class,
                        ListenerConfiguration.class)
                .withPropertyValues("mdp.event.transport=fake-a")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingTransport selected =
                            (RecordingTransport) context.getBean("fakeATransport");
                    RecordingTransport ignored =
                            (RecordingTransport) context.getBean("fakeBTransport");

                    // 触发 DisposableBean.destroy，注册器只应停止选中运输
                    context.close();

                    assertThat(selected.stops).hasValue(1);
                    assertThat(ignored.stops).hasValue(0);
                });
    }

    @Test
    void springContextCloseShouldStopSpringTransport() {
        fullRunner.withUserConfiguration(CountingListenerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SpringEventTransport transport = context.getBean(SpringEventTransport.class);
                    transport.onLocal(new LocalEvent(envelope("example.changed")));
                    assertThat(CountingListener.CALLS).hasValue(1);

                    // 触发 DisposableBean.destroy：选中运输（即 Spring 本地运输）被停止
                    context.close();

                    // stop 清空订阅，关闭后到达的本地事件不再分发到监听方法
                    transport.onLocal(new LocalEvent(envelope("example.changed")));
                    assertThat(CountingListener.CALLS).hasValue(1);
                });
    }

    @Test
    void springSendShouldPublishLocalEventThroughContainer() {
        fullRunner.withUserConfiguration(LocalEventCaptureConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SelectedEventTransport selected =
                            context.getBean(SelectedEventTransport.class);
                    assertThat(selected.type()).isEqualTo("spring");
                    assertThat(selected.remote()).isFalse();

                    EventEnvelope envelope = envelope("example.changed");
                    selected.send(envelope);

                    assertThat(LocalEventCaptureConfiguration.RECEIVED.get())
                            .isEqualTo(new LocalEvent(envelope));
                });
    }

    @Test
    void springTransportShouldUseGetAsyncExecutorBeanWhenPresent() {
        fullRunner.withUserConfiguration(NamedExecutorConfiguration.class,
                        CountingListenerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SelectedEventTransport selected =
                            context.getBean(SelectedEventTransport.class);
                    selected.send(envelope("example.changed"));

                    // md-boot 的 DefaultAsyncTaskConfig 即产出名为 getAsyncExecutor 的 Bean，
                    // 这里按同名契约验证本地事件走项目线程池而非发布线程兜底
                    assertThat(NamedExecutorConfiguration.RUNS).hasValue(1);
                    assertThat(CountingListener.CALLS).hasValue(1);
                });
    }

    @Test
    void autoConfigurationImportsFilesMustBePackagedAndEffective() throws Exception {
        assertThat(readImports())
                .contains(EventCoreAutoConfiguration.class.getName(),
                        SpringEventAutoConfiguration.class.getName());
        assertThat(EventCoreAutoConfiguration.class)
                .hasAnnotation(org.springframework.boot.autoconfigure.AutoConfiguration.class);
        assertThat(SpringEventAutoConfiguration.class)
                .hasAnnotation(org.springframework.boot.autoconfigure.AutoConfiguration.class);
    }

    private static java.util.List<String> readImports() throws Exception {
        String path = "META-INF/spring/org.springframework.boot.autoconfigure"
                + ".AutoConfiguration.imports";
        java.util.List<String> lines = new java.util.ArrayList<>();
        ClassLoader classLoader = SpringEventTransportTest.class.getClassLoader();
        java.util.Enumeration<java.net.URL> resources = classLoader.getResources(path);
        while (resources.hasMoreElements()) {
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(resources.nextElement().openStream(),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                reader.lines()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .forEach(lines::add);
            }
        }
        return lines;
    }

    // ---------- 辅助方法与测试夹具 ----------

    private static EventSubscription subscription(String group, String eventType,
            String executor) {
        try {
            Method method = TestListener.class.getDeclaredMethod("handle", String.class);
            return new EventSubscription(eventType, 1, String.class, group, executor,
                    new TestListener(), method);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static EventEnvelope envelope(String eventType) {
        return envelope(eventType, 1);
    }

    private static EventEnvelope envelope(String eventType, int version) {
        return new EventEnvelope("event-1", eventType, version, "test-app", "aggregate-1",
                Instant.now(), Map.of(), TextNode.valueOf("payload-value"));
    }

    /** 单元测试中用于生成订阅反射方法、容器测试中作为事件监听 Bean 的监听类。 */
    static class TestListener {

        @MdpEventListener(eventType = "example.changed", payloadType = String.class,
                group = "group-a")
        public void handle(String payload) {
        }
    }

    /** 容器测试中带事件注解、统计真实调用次数的监听类。 */
    static class CountingListener {

        static final AtomicInteger CALLS = new AtomicInteger();

        @MdpEventListener(eventType = "example.changed", payloadType = String.class,
                group = "group-a")
        public void handle(String payload) {
            CALLS.incrementAndGet();
        }
    }

    /** 记录 start/stop 调用的假运输，便于断言只有选中运输启动与停止消费者。 */
    static class RecordingTransport implements EventTransport {

        private final String type;
        private final boolean remote;
        private final List<EventSubscription> starts = new CopyOnWriteArrayList<>();
        private final AtomicInteger stops = new AtomicInteger();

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
        }

        @Override
        public void start(EventSubscription subscription, EventHandler handler) {
            starts.add(subscription);
        }

        @Override
        public void stop() {
            stops.incrementAndGet();
        }
    }

    @Configuration
    static class SingleFakeTransportConfiguration {
        @Bean
        RecordingTransport fakeTransport() {
            return new RecordingTransport("fake", false);
        }
    }

    @Configuration
    static class RemoteFakeTransportConfiguration {
        @Bean
        RecordingTransport fakeTransport() {
            return new RecordingTransport("fake", true);
        }
    }

    @Configuration
    static class TwoFakeTransportsConfiguration {
        @Bean
        RecordingTransport fakeATransport() {
            return new RecordingTransport("fake-a", false);
        }

        @Bean
        RecordingTransport fakeBTransport() {
            return new RecordingTransport("fake-b", false);
        }
    }

    @Configuration
    static class ListenerConfiguration {
        @Bean
        TestListener testListener() {
            return new TestListener();
        }
    }

    @Configuration
    static class CountingListenerConfiguration {
        @Bean
        CountingListener countingListener() {
            return new CountingListener();
        }
    }

    @Configuration
    static class GuardConfiguration {
        @Bean
        EventConsumeGuard eventConsumeGuard() {
            return mock(EventConsumeGuard.class);
        }
    }

    /** 模拟 md-boot：DefaultAsyncTaskConfig 的 @Bean 方法名即 getAsyncExecutor。 */
    @Configuration
    static class NamedExecutorConfiguration {

        static final AtomicInteger RUNS = new AtomicInteger();

        @Bean(name = "getAsyncExecutor")
        Executor getAsyncExecutor() {
            return command -> {
                RUNS.incrementAndGet();
                command.run();
            };
        }
    }

    @Configuration
    static class LocalEventCaptureConfiguration {

        static final AtomicReference<LocalEvent> RECEIVED = new AtomicReference<>();

        @Bean
        CaptureListener localEventCaptureListener() {
            return new CaptureListener();
        }

        /** LocalEvent 不继承 ApplicationEvent，不能用 ApplicationListener 泛型接收。 */
        static class CaptureListener {

            @EventListener(LocalEvent.class)
            void onLocal(LocalEvent event) {
                RECEIVED.set(event);
            }
        }
    }
}
