package top.mddata.base.event.spring;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.util.StringUtils;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.consume.EventProcessingException;
import top.mddata.base.event.core.subscription.EventSubscription;
import top.mddata.base.event.core.transport.EventTransport;
import top.mddata.base.event.core.transport.EventHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * 基于 Spring {@link ApplicationEventPublisher} 的进程内事件运输。
 *
 * <p>发送侧仅把信封包装成 {@link LocalEvent} 发布到本进程；消费侧通过 {@link EventListener}
 * 接收，按 eventType + version 匹配订阅后，在订阅声明的 executor 线程池中回调核心处理器。
 * 不创建任何 MQ 客户端，{@link #start} 只保存订阅与处理器。</p>
 *
 * <p>执行器在 {@link #start} 阶段解析并按订阅缓存：订阅 {@code executor} 指定名称时按名称
 * 获取（如网关的 apiCallLogExecutor），缺失或类型不符启动直接失败；未指定时优先 md-boot 的
 * {@code getAsyncExecutor} Bean，其次历史命名 {@code mdAsync}，再次容器中唯一
 * {@link AsyncConfigurer} 提供的默认执行器；都不存在时退化为发布线程内同步执行，
 * 仅作为未引入 md-boot 的测试兜底，并打印携带候选 bean 名与 errorType 的告警。</p>
 */
public class SpringEventTransport implements EventTransport {

    /** 运输类型标识，对应 mdp.event.transport=spring。 */
    public static final String TYPE = "spring";

    /** md-boot 中 DefaultAsyncTaskConfig 的 @Bean 方法名，项目实际的默认异步执行器。 */
    static final String PRIMARY_DEFAULT_EXECUTOR = "getAsyncExecutor";

    /** 历史命名的默认异步执行器，getAsyncExecutor 不存在时兜底。 */
    static final String LEGACY_DEFAULT_EXECUTOR = "mdAsync";

    private static final Logger log = LoggerFactory.getLogger(SpringEventTransport.class);

    private final ApplicationEventPublisher eventPublisher;
    private final BeanFactory beanFactory;
    private final List<SubscriptionEntry> subscriptions = new CopyOnWriteArrayList<>();

    /** 默认执行器只解析一次；未解析到时缓存同步执行器，告警也只打印一次。 */
    private volatile Executor resolvedDefaultExecutor;

    public SpringEventTransport(ApplicationEventPublisher eventPublisher,
            BeanFactory beanFactory) {
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "事件发布器不能为空");
        this.beanFactory = Objects.requireNonNull(beanFactory, "Bean 工厂不能为空");
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean remote() {
        return false;
    }

    @Override
    public void send(EventEnvelope envelope) {
        eventPublisher.publishEvent(new LocalEvent(envelope));
    }

    @Override
    public void start(EventSubscription subscription, EventHandler handler) {
        Objects.requireNonNull(subscription, "事件订阅不能为空");
        Objects.requireNonNull(handler, "事件处理器不能为空");
        // 启动阶段即解析并缓存执行器：具名执行器缺失或类型不符在此 fail fast，
        // 默认执行器也在首个订阅启动时解析一次，配置问题不能延迟到首条事件才暴露
        Executor executor = resolveExecutor(subscription);
        subscriptions.add(new SubscriptionEntry(subscription, handler, executor));
    }

    @Override
    public void stop() {
        subscriptions.clear();
    }

    /**
     * 接收本地事件并分发给 eventType、version 完全匹配的订阅。
     *
     * <p>每个订阅独立投递：某个执行器拒绝（如队列已满）或投递异常时只记录安全元数据，
     * 不中断对其他消费组的扇出。</p>
     *
     * @param event 本地事件
     */
    @EventListener(LocalEvent.class)
    public void onLocal(LocalEvent event) {
        EventEnvelope envelope = event.envelope();
        subscriptions.stream()
                .filter(item -> item.subscription().eventType().equals(envelope.eventType()))
                .filter(item -> item.subscription().version() == envelope.version())
                .forEach(item -> dispatchToExecutor(item, envelope));
    }

    /**
     * 投递单个订阅到其执行器。投递异常刻意不传播、不打印 Throwable：
     * 执行器实现异常的 message/cause 可能包含队列状态等内部信息，
     * 只记录 eventId、eventType、group 与异常类型，保证跨消费组扇出互不阻断。
     */
    private static void dispatchToExecutor(SubscriptionEntry item, EventEnvelope envelope) {
        try {
            item.executor().execute(() -> dispatch(item, envelope));
        } catch (RuntimeException e) {
            log.error("本地事件投递执行器失败，eventId={}，eventType={}，group={}，errorType={}",
                    envelope.eventId(), envelope.eventType(), item.subscription().group(),
                    e.getClass().getSimpleName());
        }
    }

    /** 处理器回调统一在执行器线程内完成；受检异常包装为安全异常后交给执行器的异常策略。 */
    private static void dispatch(SubscriptionEntry item, EventEnvelope envelope) {
        try {
            item.handler().handle(envelope);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new EventProcessingException("本地事件分发失败，eventId=" + envelope.eventId()
                    + "，group=" + item.subscription().group()
                    + "，errorType=" + e.getClass().getName());
        }
    }

    /**
     * 解析订阅使用的执行器：显式名称必须存在，缺失或类型不符直接 fail fast，
     * 避免静默退化为同步执行掩盖配置错误。
     */
    private Executor resolveExecutor(EventSubscription subscription) {
        String executorName = subscription.executor();
        if (StringUtils.hasText(executorName)) {
            return resolveNamedExecutor(executorName, subscription);
        }
        return resolveDefaultExecutor();
    }

    private Executor resolveNamedExecutor(String executorName, EventSubscription subscription) {
        try {
            Executor executor = beanFactory.getBean(executorName, Executor.class);
            if (executor == null) {
                throw missingExecutor(executorName, subscription);
            }
            return executor;
        } catch (NoSuchBeanDefinitionException e) {
            throw missingExecutor(executorName, subscription);
        } catch (BeansException e) {
            throw new IllegalStateException("订阅声明的 executor 类型不是 Executor，executor="
                    + executorName + "，group=" + subscription.group()
                    + "，eventType=" + subscription.eventType()
                    + "，errorType=" + e.getClass().getSimpleName());
        }
    }

    private static IllegalStateException missingExecutor(String executorName,
            EventSubscription subscription) {
        return new IllegalStateException("订阅声明的 executor Bean 不存在，executor="
                + executorName + "，group=" + subscription.group()
                + "，eventType=" + subscription.eventType());
    }

    /**
     * 默认执行器按 getAsyncExecutor → mdAsync → AsyncConfigurer 顺序查找。
     * 查找过程中每个失败候选的 bean 名与异常类型都会收集，最终兜底 warn 中输出，
     * 便于区分“Bean 不存在”与“类型不符”，日志不含任何上下文或载荷信息。
     */
    private Executor resolveDefaultExecutor() {
        Executor cached = resolvedDefaultExecutor;
        if (cached != null) {
            return cached;
        }
        List<String> failures = new ArrayList<>();
        Executor resolved = lookupExecutorBean(PRIMARY_DEFAULT_EXECUTOR, failures);
        if (resolved == null) {
            resolved = lookupExecutorBean(LEGACY_DEFAULT_EXECUTOR, failures);
        }
        if (resolved == null) {
            resolved = resolveAsyncConfigurerExecutor(failures);
        }
        if (resolved == null) {
            log.warn("未找到默认异步执行器（Bean 名称 {}、{} 或 AsyncConfigurer 均不可用{}），"
                            + "事件将在发布线程内同步执行；该兜底仅适用于未引入 md-boot 的测试环境",
                    PRIMARY_DEFAULT_EXECUTOR, LEGACY_DEFAULT_EXECUTOR,
                    failures.isEmpty() ? "" : "，查找失败详情=" + String.join("、", failures));
            resolved = Runnable::run;
        }
        resolvedDefaultExecutor = resolved;
        return resolved;
    }

    private Executor lookupExecutorBean(String beanName, List<String> failures) {
        try {
            return beanFactory.getBean(beanName, Executor.class);
        } catch (BeansException e) {
            // 同时覆盖“不存在”和“类型不符”，两者都以 bean 名 + errorType 安全呈现
            failures.add(beanName + ":" + e.getClass().getSimpleName());
            return null;
        }
    }

    /** AsyncConfigurer 允许返回 null（默认实现），多个实现导致歧义时同样视为不可用。 */
    private Executor resolveAsyncConfigurerExecutor(List<String> failures) {
        try {
            AsyncConfigurer configurer = beanFactory.getBean(AsyncConfigurer.class);
            Executor executor = configurer == null ? null : configurer.getAsyncExecutor();
            if (executor == null) {
                failures.add("AsyncConfigurer.getAsyncExecutor:NullExecutor");
            }
            return executor;
        } catch (BeansException e) {
            failures.add("AsyncConfigurer:" + e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 已启动订阅与其处理器、启动阶段解析出的执行器的运行时绑定。
     *
     * @param subscription 事件订阅
     * @param handler      收到匹配事件后的回调处理器
     * @param executor     该订阅专属的执行器，启动时解析并缓存
     */
    private record SubscriptionEntry(EventSubscription subscription, EventHandler handler,
            Executor executor) {
    }
}
