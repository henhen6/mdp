package top.mddata.base.event.core.subscription;

import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.transport.EventHandler;
import top.mddata.base.event.core.transport.SelectedEventTransport;
import top.mddata.base.event.core.consume.EventProcessor;
import top.mddata.base.event.core.consume.EventConsumeGuard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.Environment;
import org.springframework.util.ReflectionUtils;
import top.mddata.base.event.api.MdpEventListener;

import java.lang.reflect.Method;
import java.util.Objects;

/**
 * 扫描容器 Bean 上的 {@link MdpEventListener} 方法并注册到 {@link EventSubscriptionRegistry}，
 * 全部单例就绪后启动选中运输的消费者。
 *
 * <p>在 afterInitialization 阶段执行，AOP 代理已生成：</p>
 * <ul>
 *     <li>扫描类通过 {@link AopProxyUtils#ultimateTargetClass(Object)} 确定，
 *     只读取 TargetSource 的类型元数据，不取出目标实例，避免 releaseTarget 泄漏；</li>
 *     <li>使用 {@link ReflectionUtils#getUniqueDeclaredMethods(Class)} 按方法名和参数签名去重，
 *     子类重写方法只处理子类版本，{@link AnnotationUtils#findAnnotation} 仍能识别父类上的注解；</li>
 *     <li>订阅保存传入的 Spring 代理 bean，并通过
 *     {@link AopUtils#selectInvocableMethod(Method, Class)} 选取可在代理上调用的方法，
 *     保证反射调用时经过 advisor 链，而不是绕过事务、缓存等切面。</li>
 * </ul>
 *
 * <p>本类是 BeanPostProcessor，会在容器早期实例化，因此对
 * {@link SelectedEventTransport}、{@link EventProcessor}、{@link EventProperties} 的依赖
 * 全部通过 {@link ObjectProvider} 持有，直到 {@link #afterSingletonsInstantiated()} 才获取，
 * 避免这些常规 Bean 被提前实例化而绕过后置处理与配置绑定。</p>
 *
 * <p>同时实现 {@link DisposableBean}：容器关闭时停止启动阶段缓存的选中运输，
 * 不经过容器重新查找，规避单例逆序销毁期间运输 Bean 已不存在的问题。</p>
 */
public class EventSubscriptionRegistrar
        implements BeanPostProcessor, SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(EventSubscriptionRegistrar.class);

    private final EventSubscriptionRegistry registry;
    private final ObjectProvider<SelectedEventTransport> selectedTransportProvider;
    private final ObjectProvider<EventProcessor> processorProvider;
    private final ObjectProvider<EventProperties> propertiesProvider;
    private final ObjectProvider<EventConsumeGuard> guardProvider;
    private final Environment environment;

    /**
     * 启动完成后缓存选中运输引用：本注册器是早期创建的 BeanPostProcessor，
     * 容器按逆序销毁单例时运输 Bean 可能已被销毁，destroy 阶段不能再向容器获取，
     * 直接复用启动时 start 的同一实例调用 stop。启动失败或未进入启动阶段时为 null。
     */
    private volatile SelectedEventTransport startedTransport;

    public EventSubscriptionRegistrar(EventSubscriptionRegistry registry,
            ObjectProvider<SelectedEventTransport> selectedTransportProvider,
            ObjectProvider<EventProcessor> processorProvider,
            ObjectProvider<EventProperties> propertiesProvider,
            ObjectProvider<EventConsumeGuard> guardProvider,
            Environment environment) {
        this.registry = Objects.requireNonNull(registry, "事件订阅注册表不能为空");
        this.selectedTransportProvider = Objects.requireNonNull(selectedTransportProvider,
                "选中运输提供者不能为空");
        this.processorProvider = Objects.requireNonNull(processorProvider,
                "事件处理器提供者不能为空");
        this.propertiesProvider = Objects.requireNonNull(propertiesProvider,
                "事件配置提供者不能为空");
        this.guardProvider = Objects.requireNonNull(guardProvider,
                "消费防重守卫提供者不能为空");
        this.environment = Objects.requireNonNull(environment, "Spring 环境不能为空");
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        // 只取目标类型用于扫描，不调用 TargetSource.getTarget() 获取实例
        Class<?> targetClass = AopProxyUtils.ultimateTargetClass(bean);
        // 重写方法在类层级中只保留最具体的一个，避免重复注册
        Method[] methods = ReflectionUtils.getUniqueDeclaredMethods(targetClass);
        for (Method method : methods) {
            if (method.isBridge() || method.isSynthetic()) {
                continue;
            }
            MdpEventListener listener = AnnotationUtils.findAnnotation(method, MdpEventListener.class);
            if (listener == null) {
                continue;
            }
            validateSignature(method, listener);
            // 选取代理类上可调用的方法对象，反射调用时进入 advisor 链
            Method invocableMethod = AopUtils.selectInvocableMethod(method, bean.getClass());
            ReflectionUtils.makeAccessible(invocableMethod);
            String group = environment.resolvePlaceholders(listener.group());
            registry.register(new EventSubscription(
                    listener.eventType(),
                    listener.version(),
                    listener.payloadType(),
                    group,
                    listener.executor(),
                    bean,
                    invocableMethod));
        }
        return bean;
    }

    /**
     * 所有单例实例化完成后启动消费：远端运输绑定 processRemote（Redis 防重），
     * Spring 本地运输绑定 processLocal（本地重试）；消费组 enabled=false 时跳过。
     * 启动异常只保留订阅标识与异常类型，避免 MQ 客户端异常消息携带连接地址等敏感信息。
     */
    @Override
    public void afterSingletonsInstantiated() {
        EventProperties properties = propertiesProvider.getObject();
        SelectedEventTransport selectedTransport = selectedTransportProvider.getObject();
        EventProcessor processor = processorProvider.getObject();
        verifyRemoteIdempotencyGuard(properties, selectedTransport);
        startedTransport = selectedTransport;

        for (EventSubscription subscription : registry.all()) {
            if (!properties.consumer(subscription.group()).isEnabled()) {
                log.info("消费组已禁用，跳过事件订阅启动，group={}，eventType={}",
                        subscription.group(), subscription.eventType());
                continue;
            }
            EventHandler handler = selectedTransport.remote()
                    ? envelope -> processor.processRemote(envelope, subscription)
                    : envelope -> processor.processLocal(envelope, subscription);
            try {
                selectedTransport.start(subscription, handler);
            } catch (Exception e) {
                throw new IllegalStateException("事件订阅启动失败，group=" + subscription.group()
                        + "，eventType=" + subscription.eventType()
                        + "，transport=" + selectedTransport.type()
                        + "，errorType=" + e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 容器关闭时停止选中运输，释放 MQ 客户端等资源；未选中运输从未启动，不在此处理。
     *
     * <p>停止异常只记录运输类型与异常类型：MQ 客户端关闭异常的 message 可能包含
     * 连接地址等敏感信息，刻意不打印异常对象与原始消息，也不向外抛出影响关闭流程。</p>
     */
    @Override
    public void destroy() {
        SelectedEventTransport selectedTransport = startedTransport;
        if (selectedTransport == null) {
            return;
        }
        startedTransport = null;
        try {
            selectedTransport.stop();
        } catch (RuntimeException e) {
            log.error("事件运输停止失败，transport={}，errorType={}",
                    selectedTransport.type(), e.getClass().getSimpleName());
        }
    }

    /**
     * MQ 远端运输开启幂等但容器中没有 {@link EventConsumeGuard} 时直接 fail fast，
     * 避免运行到消费时才暴露；Spring 本地运输不走防重窗口，不要求 Redis 实现。
     */
    private void verifyRemoteIdempotencyGuard(EventProperties properties,
            SelectedEventTransport selectedTransport) {
        if (!selectedTransport.remote() || !properties.getIdempotency().isEnabled()) {
            return;
        }
        if (guardProviderAvailable(selectedTransport)) {
            return;
        }
        throw new IllegalStateException("事件运输为远端 MQ 且已启用消费幂等，"
                + "但容器中不存在 EventConsumeGuard，请在 Server POM 引入 "
                + "md-event-idempotent-redis 模块，transport=" + selectedTransport.type());
    }

    private boolean guardProviderAvailable(SelectedEventTransport selectedTransport) {
        try {
            return guardProvider.getIfAvailable() != null;
        } catch (BeansException e) {
            throw new IllegalStateException("事件消费防重守卫获取失败，transport="
                    + selectedTransport.type() + "，errorType=" + e.getClass().getSimpleName());
        }
    }

    /** 监听方法必须恰好一个参数，且声明的载荷类型实例能传入该参数。 */
    private void validateSignature(Method method, MdpEventListener listener) {
        Class<?>[] parameterTypes = method.getParameterTypes();
        if (parameterTypes.length != 1) {
            throw new IllegalStateException(
                    "事件监听方法必须且只能有一个参数，eventType=" + listener.eventType()
                            + "，group=" + listener.group() + "，method="
                            + method.getDeclaringClass().getName() + "#" + method.getName());
        }
        Class<?> parameterType = parameterTypes[0];
        if (!parameterType.isAssignableFrom(listener.payloadType())) {
            throw new IllegalStateException(
                    "事件监听方法参数类型与声明的 payloadType 不兼容，eventType="
                            + listener.eventType() + "，group=" + listener.group()
                            + "，参数类型=" + parameterType.getName() + "，payloadType="
                            + listener.payloadType().getName());
        }
    }
}
