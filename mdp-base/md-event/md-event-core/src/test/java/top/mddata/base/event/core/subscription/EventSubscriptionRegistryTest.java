package top.mddata.base.event.core.subscription;

import top.mddata.base.event.core.config.EventProperties;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import top.mddata.base.event.api.MdpEventListener;

import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventSubscriptionRegistryTest {

    /** 注册表冲突与查询行为测试。 */
    @Nested
    class RegistryTest {

        @Test
        void sameGroupCannotSubscribeDifferentEventTypes() throws Exception {
            EventSubscription first = subscription("group-a", "event.one", 1, new FirstListener());
            EventSubscription second = subscription("group-a", "event.two", 1, new SecondListener());
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            registry.register(first);

            assertThatThrownBy(() -> registry.register(second))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("group-a")
                    .hasMessageContaining("event.one")
                    .hasMessageContaining("event.two");
        }

        @Test
        void sameGroupCannotSubscribeDifferentVersions() throws Exception {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            registry.register(subscription("group-a", "event.one", 1, new FirstListener()));

            assertThatThrownBy(() -> registry
                    .register(subscription("group-a", "event.one", 2, new SecondListener())))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("group-a")
                    .hasMessageContaining("event.one");
        }

        @Test
        void duplicateSubscriptionMustFailInsteadOfSilentlySplittingQueue() throws Exception {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            registry.register(subscription("group-a", "event.one", 1, new FirstListener()));

            assertThatThrownBy(() -> registry
                    .register(subscription("group-a", "event.one", 1, new SecondListener())))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("group-a")
                    .hasMessageContaining("event.one");
        }

        @Test
        void findShouldReturnSubscriptionsFromDifferentGroups() throws Exception {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            registry.register(subscription("group-a", "event.one", 1, new FirstListener()));
            registry.register(subscription("group-b", "event.one", 1, new SecondListener()));
            registry.register(subscription("group-c", "event.two", 1, new FirstListener()));

            assertThat(registry.find("event.one", 1)).hasSize(2)
                    .extracting(EventSubscription::group)
                    .containsExactly("group-a", "group-b");
            assertThat(registry.find("event.two", 1)).hasSize(1);
            assertThat(registry.find("event.one", 2)).isEmpty();
            assertThat(registry.all()).hasSize(3);
        }

        @Test
        void conflictShouldNotRemovePreviousSubscription() throws Exception {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscription first = subscription("group-a", "event.one", 1, new FirstListener());
            registry.register(first);

            assertThatThrownBy(() -> registry
                    .register(subscription("group-a", "event.two", 1, new SecondListener())))
                    .isInstanceOf(IllegalStateException.class);

            assertThat(registry.all()).containsExactly(first);
        }
    }

    /** 订阅描述构造校验测试。 */
    @Nested
    class SubscriptionTest {

        @Test
        void blankEventTypeShouldFailFast() throws Exception {
            assertThatThrownBy(() -> subscription("group-a", " ", 1, new FirstListener()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("eventType");
        }

        @Test
        void blankGroupShouldFailFast() throws Exception {
            assertThatThrownBy(() -> subscription(" ", "event.one", 1, new FirstListener()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("group");
        }

        @Test
        void nonPositiveVersionShouldFailFast() throws Exception {
            assertThatThrownBy(() -> subscription("group-a", "event.one", 0, new FirstListener()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("version");
        }

        @Test
        void nullPayloadTypeBeanOrMethodShouldFailFast() throws Exception {
            Method method = FirstListener.class.getDeclaredMethod("handle", String.class);
            assertThatThrownBy(() -> new EventSubscription(
                    "event.one", 1, null, "group-a", "", new FirstListener(), method))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("payloadType");
            assertThatThrownBy(() -> new EventSubscription(
                    "event.one", 1, String.class, "group-a", "", null, method))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("bean");
            assertThatThrownBy(() -> new EventSubscription(
                    "event.one", 1, String.class, "group-a", "", new FirstListener(), null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("method");
        }

        @Test
        void nullExecutorShouldNormalizeToEmpty() throws Exception {
            EventSubscription subscription = new EventSubscription(
                    "event.one", 1, String.class, "group-a", null, new FirstListener(),
                    FirstListener.class.getDeclaredMethod("handle", String.class));

            assertThat(subscription.executor()).isEmpty();
        }
    }

    /** mdp.event 配置默认值测试。 */
    @Nested
    class PropertiesTest {

        @Test
        void defaultsShouldMatchIdempotencyAndConsumerContract() {
            EventProperties properties = new EventProperties();
            EventProperties.Idempotency idempotency = properties.getIdempotency();

            assertThat(properties.getTransport()).isNull();
            assertThat(idempotency.isEnabled()).isTrue();
            assertThat(idempotency.getProcessingTtl()).isEqualTo(Duration.ofMinutes(5));
            assertThat(idempotency.getSuccessTtl()).isEqualTo(Duration.ofDays(7));

            EventProperties.Consumer consumer = properties.consumer("console.msg-send");
            assertThat(consumer.isEnabled()).isTrue();
            assertThat(consumer.getMaxAttempts()).isEqualTo(3);
            assertThat(consumer.getInitialBackoff()).isEqualTo(Duration.ofSeconds(1));
            assertThat(consumer.getMultiplier()).isEqualTo(2.0);
            assertThat(consumer.getMaxBackoff()).isEqualTo(Duration.ofSeconds(30));
            assertThat(consumer.getConcurrency()).isEqualTo(1);
            assertThat(consumer.isDeadLetter()).isTrue();
        }

        @Test
        void consumerShouldReturnConfiguredOverrideOtherwiseDefaults() {
            EventProperties properties = new EventProperties();
            EventProperties.Consumer configured = new EventProperties.Consumer();
            configured.setMaxAttempts(5);
            configured.setConcurrency(4);
            properties.getConsumer().getGroups().put("group-a", configured);

            assertThat(properties.consumer("group-a").getMaxAttempts()).isEqualTo(5);
            assertThat(properties.consumer("group-a").getConcurrency()).isEqualTo(4);
            assertThat(properties.consumer("missing-group").getMaxAttempts()).isEqualTo(3);
            assertThat(properties.consumer("missing-group").getMaxBackoff())
                    .isEqualTo(Duration.ofSeconds(30));
        }
    }

    /** BeanPostProcessor 订阅扫描测试。 */
    @Nested
    class RegistrarTest {

        @Test
        void annotatedMethodShouldRegisterSubscriptionWithMetadata() {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);
            SampleListener bean = new SampleListener();

            Object returned = registrar.postProcessAfterInitialization(bean, "sampleListener");

            assertThat(returned).isSameAs(bean);
            assertThat(registry.all()).hasSize(1);
            EventSubscription subscription = registry.all().get(0);
            assertThat(subscription.eventType()).isEqualTo("event.one");
            assertThat(subscription.version()).isEqualTo(1);
            assertThat(subscription.payloadType()).isEqualTo(String.class);
            assertThat(subscription.group()).isEqualTo("group-a");
            assertThat(subscription.executor()).isEqualTo("customExecutor");
            assertThat(subscription.bean()).isSameAs(bean);
            assertThat(subscription.method().getName()).isEqualTo("handle");
            assertThat(subscription.method().canAccess(bean)).isTrue();
        }

        @Test
        void beanWithoutAnnotationShouldBeIgnored() {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);

            registrar.postProcessAfterInitialization(new PlainBean(), "plainBean");

            assertThat(registry.all()).isEmpty();
        }

        @Test
        void methodWithoutParameterShouldFailFast() {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);

            assertThatThrownBy(() -> registrar
                    .postProcessAfterInitialization(new NoArgListener(), "noArgListener"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("event.no-arg")
                    .hasMessageContaining("group-bad");
        }

        @Test
        void mismatchedParameterTypeShouldFailFast() {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);

            assertThatThrownBy(() -> registrar
                    .postProcessAfterInitialization(new MismatchListener(), "mismatchListener"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("event.mismatch")
                    .hasMessageContaining(String.class.getName())
                    .hasMessageContaining(Integer.class.getName());
        }

        @Test
        void overriddenListenerMethodWithoutRepeatedAnnotationShouldRegisterOnce() {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);

            registrar.postProcessAfterInitialization(new OverridingListener(), "overridingListener");

            assertThat(registry.all()).hasSize(1);
            EventSubscription subscription = registry.all().get(0);
            assertThat(subscription.eventType()).isEqualTo("event.inherited");
            assertThat(subscription.group()).isEqualTo("group-inherited");
            // 去重后必须保留子类最具体方法，而不是父类声明方法
            assertThat(subscription.method().getDeclaringClass())
                    .isEqualTo(OverridingListener.class);
        }

        @Test
        void subscriptionShouldKeepProxyBeanAndInvokeThroughAdvisor() throws Exception {
            EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
            EventSubscriptionRegistrar registrar = newRegistrar(registry);
            AopCountingListener target = new AopCountingListener();
            AtomicInteger adviceInvocations = new AtomicInteger();
            ProxyFactory factory = new ProxyFactory(target);
            factory.setProxyTargetClass(true);
            factory.addAdvice((org.aopalliance.intercept.MethodInterceptor) invocation -> {
                adviceInvocations.incrementAndGet();
                return invocation.proceed();
            });
            Object proxy = factory.getProxy();

            registrar.postProcessAfterInitialization(proxy, "aopCountingListener");

            assertThat(registry.all()).hasSize(1);
            EventSubscription subscription = registry.all().get(0);
            // 保存的是 Spring 代理而不是原始 target，避免后续反射调用绕过 advisor
            assertThat(subscription.bean()).isSameAs(proxy);
            assertThat(AopUtils.isAopProxy(subscription.bean())).isTrue();

            subscription.method().invoke(subscription.bean(), "payload");

            assertThat(adviceInvocations.get()).isEqualTo(1);
            assertThat(target.businessInvocations.get()).isEqualTo(1);
        }
    }

    @Test
    void shouldResolveGroupPlaceholderFromEnvironment() {
        EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
        org.springframework.mock.env.MockEnvironment environment =
                new org.springframework.mock.env.MockEnvironment();
        environment.setProperty("mdp.log.type", "DB");
        EventSubscriptionRegistrar registrar = newRegistrar(registry, environment);

        registrar.postProcessAfterInitialization(new PlaceholderListener(), "placeholderListener");

        assertThat(registry.all()).hasSize(1);
        assertThat(registry.all().get(0).group()).isEqualTo("base.sys-request-log-DB");
    }

    /**
     * 构造只用于扫描测试的注册器：容器依赖以空 ObjectProvider 填充，
     * 这些单测不经过 Spring 容器，不会触发 afterSingletonsInstantiated。
     */
    @SuppressWarnings("unchecked")
    private static EventSubscriptionRegistrar newRegistrar(EventSubscriptionRegistry registry) {
        return newRegistrar(registry, new org.springframework.core.env.StandardEnvironment());
    }

    @SuppressWarnings("unchecked")
    private static EventSubscriptionRegistrar newRegistrar(EventSubscriptionRegistry registry,
            org.springframework.core.env.Environment environment) {
        return new EventSubscriptionRegistrar(registry,
                mock(ObjectProvider.class), mock(ObjectProvider.class),
                mock(ObjectProvider.class), mock(ObjectProvider.class), environment);
    }

    private static EventSubscription subscription(String group, String eventType, int version,
            Object bean) throws Exception {
        Method method = bean.getClass().getDeclaredMethod("handle", String.class);
        return new EventSubscription(eventType, version, String.class, group, "", bean, method);
    }

    /** 第一个测试监听方法。 */
    static class FirstListener {
        public void handle(String payload) {
        }
    }

    /** 模拟同组另一个监听方法。 */
    static class SecondListener {
        public void handle(String payload) {
        }
    }

    /** 携带完整注解属性的监听方法。 */
    static class SampleListener {
        @MdpEventListener(eventType = "event.one", version = 1, payloadType = String.class,
                group = "group-a", executor = "customExecutor")
        public void handle(String payload) {
        }
    }

    /** 不含事件注解的普通 Bean。 */
    static class PlainBean {
        public void handle(String payload) {
        }
    }

    /** 错误示范：监听方法没有参数。 */
    static class NoArgListener {
        @MdpEventListener(eventType = "event.no-arg", payloadType = String.class,
                group = "group-bad")
        public void handle() {
        }
    }

    /** 错误示范：方法参数类型与声明载荷类型不兼容。 */
    static class MismatchListener {
        @MdpEventListener(eventType = "event.mismatch", payloadType = Integer.class,
                group = "group-mismatch")
        public void handle(String payload) {
        }
    }

    /** 父类声明监听注解，子类通过重写替换处理逻辑。 */
    static class ParentListener {
        @MdpEventListener(eventType = "event.inherited", payloadType = String.class,
                group = "group-inherited")
        public void handle(String payload) {
        }
    }

    /** 重写父类监听方法但不重复标注注解，扫描时只应注册一次且保留子类方法。 */
    static class OverridingListener extends ParentListener {
        @Override
        public void handle(String payload) {
        }
    }

    /** AOP 场景下统计业务方法执行次数的监听 Bean。 */
    static class AopCountingListener {
        private final AtomicInteger businessInvocations = new AtomicInteger();

        @MdpEventListener(eventType = "event.aop", payloadType = String.class,
                group = "group-aop")
        public void handle(String payload) {
            businessInvocations.incrementAndGet();
        }
    }

    /** 消费组支持从 Spring 环境解析占位符。 */
    static class PlaceholderListener {
        @MdpEventListener(eventType = "base.sys-log.recorded", payloadType = String.class,
                group = "base.sys-request-log-${mdp.log.type:LOGGER}")
        public void handle(String payload) {
        }
    }
}
