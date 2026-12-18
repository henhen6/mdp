package top.mddata.base.event.core.consume;

import top.mddata.base.event.core.config.EventProperties;
import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.envelope.EventSerializer;
import top.mddata.base.event.core.envelope.EventSerializationException;
import top.mddata.base.event.core.subscription.EventSubscription;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import top.mddata.base.event.api.NonRetryableEventException;
import top.mddata.base.util.ContextUtil;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 核心事件消费处理器：统一负责上下文恢复、载荷转换、反射调用监听方法、
 * Redis 防重窗口协调（远端）和有限次数本地重试。
 *
 * <p>安全约定：业务异常或 Redis/CacheOps 异常的 message/cause 可能包含 payload、token、
 * 连接地址等敏感数据，远端路径向运输层传播前一律脱敏为只含 eventId、group、errorType
 * （守卫异常额外带操作名）的异常，且不保留 cause；失败日志同样只记录这些标识，
 * 绝不打印信封、上下文、载荷或原始异常对象。</p>
 *
 * <p>唯一例外是 {@link Error}：属于 JVM 致命错误，不做包装，清理上下文后原样抛出。</p>
 */
public class EventProcessor {

    private static final Logger log = LoggerFactory.getLogger(EventProcessor.class);

    private final EventSerializer serializer;
    private final EventProperties properties;
    private final ObjectProvider<EventConsumeGuard> guardProvider;

    public EventProcessor(EventSerializer serializer, EventProperties properties,
            ObjectProvider<EventConsumeGuard> guardProvider) {
        this.serializer = Objects.requireNonNull(serializer, "事件序列化器不能为空");
        this.properties = Objects.requireNonNull(properties, "事件配置不能为空");
        this.guardProvider = Objects.requireNonNull(guardProvider, "消费防重守卫提供者不能为空");
    }

    /**
     * 本地 Spring 运输消费入口：不使用 Redis 防重，按消费组配置做有限次数重试。
     *
     * <p>遇到 {@link NonRetryableEventException} 或达到最大尝试次数后，
     * 记录脱敏的 error 日志并结束；重试退避期间线程被中断时恢复中断标记并停止。
     * 最终失败不抛出，由本地运输以日志暴露。上下文恢复与重试全程处于同一 try/finally，
     * 任何阶段失败（含 Error）都会恢复调用线程原有的 ContextUtil 与 MDC。</p>
     *
     * @param envelope     事件信封
     * @param subscription 消费订阅
     */
    public void processLocal(EventEnvelope envelope, EventSubscription subscription) {
        Objects.requireNonNull(envelope, "事件信封不能为空");
        Objects.requireNonNull(subscription, "事件订阅不能为空");
        validateInvocable(subscription);

        EventProperties.Consumer consumer = properties.consumer(subscription.group());
        int maxAttempts = Math.max(1, consumer.getMaxAttempts());
        Duration backoff = consumer.getInitialBackoff();
        ContextSnapshot previousContext = ContextSnapshot.capture();

        try {
            restoreContext(envelope);
            int attempt = 0;
            while (true) {
                attempt++;
                try {
                    invokeForLocal(envelope, subscription);
                    return;
                } catch (NonRetryableEventException e) {
                    logGiveUp(envelope, subscription.group(), attempt,
                            e.getClass().getName(), "业务显式不可重试");
                    return;
                } catch (Exception e) {
                    if (attempt >= maxAttempts) {
                        logGiveUp(envelope, subscription.group(), attempt,
                                e.getClass().getName(), "重试次数已耗尽");
                        return;
                    }
                    if (!sleepBeforeRetry(backoff)) {
                        log.warn("事件本地消费退避期间线程被中断，停止重试，"
                                        + "eventId={}，group={}，attempt={}",
                                envelope.eventId(), subscription.group(), attempt);
                        return;
                    }
                    backoff = nextBackoff(consumer, backoff);
                }
                // Error 不捕获：不包装、不重试，直接走 finally 清理后原样抛出
            }
        } finally {
            previousContext.restore();
        }
    }

    /**
     * MQ 远端运输消费入口：先经 Redis 防重窗口判定，再恢复上下文并调用业务方法。
     *
     * <p>守卫的 acquire/markSuccess/release 异常统一转换为无 cause 的
     * {@link EventProcessingException}（消息只含操作名、eventId、group、errorType），
     * 仍然失败以触发运输层重试：acquire 失败不执行业务，markSuccess 失败不 release；
     * 业务异常脱敏后传播，{@link NonRetryableEventException} 保留其类型语义；
     * {@link Error} 不包装。restoreContext 也在守卫 try/finally 范围内，
     * 恢复到业务成功前任一阶段失败都会 release 并还原线程上下文。</p>
     *
     * @param envelope     事件信封
     * @param subscription 消费订阅
     */
    public void processRemote(EventEnvelope envelope, EventSubscription subscription) {
        Objects.requireNonNull(envelope, "事件信封不能为空");
        Objects.requireNonNull(subscription, "事件订阅不能为空");
        validateInvocable(subscription);

        String group = subscription.group();
        String eventId = envelope.eventId();
        EventConsumeGuard guard = guardProvider.getIfAvailable();
        boolean idempotent = properties.getIdempotency().isEnabled();
        if (idempotent) {
            if (guard == null) {
                throw new IllegalStateException(
                        "MQ 事件消费已启用幂等，但未引入 md-event-idempotent-redis，group="
                                + group + "，eventId=" + eventId);
            }
            EventConsumeOutcome outcome = safeAcquire(guard, group, eventId);
            if (outcome == EventConsumeOutcome.ALREADY_SUCCESS) {
                return;
            }
            if (outcome == EventConsumeOutcome.PROCESSING) {
                throw new EventProcessingInProgressException(
                        "事件正在其他实例处理，group=" + group + "，eventId=" + eventId);
            }
            if (outcome != EventConsumeOutcome.ACQUIRED) {
                throw new IllegalStateException(
                        "未知的消费防重抢占结果：" + outcome + "，group=" + group
                                + "，eventId=" + eventId);
            }
        }

        // acquire 成功后所有动作（含上下文恢复）都在保护范围内：
        // 业务未成功前任一异常都要 release，并保证进入前的 ContextUtil/MDC 被恢复
        boolean businessSucceeded = false;
        ContextSnapshot previousContext = ContextSnapshot.capture();
        try {
            restoreContext(envelope);
            invokeOnce(envelope, subscription);
            businessSucceeded = true;
            if (idempotent) {
                // markSuccess 失败直接外抛安全异常，不能 release，
                // 否则 PROCESSING 被删而 SUCCESS 未写，消息会被并发重复消费
                safeMarkSuccess(guard, group, eventId);
            }
        } catch (InvocationTargetException e) {
            releaseIfBusinessNotSucceeded(idempotent, businessSucceeded, guard, group, eventId);
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof Error error) {
                throw error;
            }
            throw toRemoteException(cause, envelope, group);
        } catch (IllegalAccessException e) {
            releaseIfBusinessNotSucceeded(idempotent, businessSucceeded, guard, group, eventId);
            throw new EventProcessingException(safeMessage(envelope, group, e));
        } catch (EventSerializationException e) {
            // 序列化器已自行脱敏，release 后原样传播
            releaseIfBusinessNotSucceeded(idempotent, businessSucceeded, guard, group, eventId);
            throw e;
        } catch (RuntimeException e) {
            releaseIfBusinessNotSucceeded(idempotent, businessSucceeded, guard, group, eventId);
            if (e instanceof EventProcessingException) {
                // markSuccess 等守卫失败已转换为带操作名的安全异常，不能二次包装丢失操作名
                throw e;
            }
            // 上下文恢复等阶段的未脱敏异常，统一转换后再传播，避免敏感内容外泄
            throw new EventProcessingException(safeMessage(envelope, group, e));
        } catch (Error e) {
            releaseIfBusinessNotSucceeded(idempotent, businessSucceeded, guard, group, eventId);
            throw e;
        } finally {
            previousContext.restore();
        }
    }

    /**
     * 反射调用前做最终校验，全部位于 acquire 之前：
     * method 由 selectInvocableMethod 选出，正常情况 bean 一定是其声明类实例；
     * JDK 代理等异常装配下类型不匹配，或方法不可访问且无法提升访问权限时，
     * 在此 fail fast，避免问题延迟到反射调用期或白白占用防重窗口。
     */
    private static void validateInvocable(EventSubscription subscription) {
        Method method = subscription.method();
        Object bean = subscription.bean();
        if (!method.getDeclaringClass().isInstance(bean)) {
            throw new IllegalStateException("事件订阅 Bean 与监听方法声明类型不匹配，无法反射调用，"
                    + "eventType=" + subscription.eventType() + "，group=" + subscription.group()
                    + "，bean=" + bean.getClass().getName()
                    + "，declaringClass=" + method.getDeclaringClass().getName());
        }
        if (!method.canAccess(bean) && !tryMakeAccessible(method, subscription)) {
            throw new IllegalStateException("事件监听方法不可访问且无法提升访问权限，"
                    + "eventType=" + subscription.eventType() + "，group=" + subscription.group()
                    + "，method=" + method.getDeclaringClass().getName() + "#" + method.getName());
        }
    }

    /** 提升反射访问权限，安全管理器禁止时按不可访问处理。 */
    private static boolean tryMakeAccessible(Method method, EventSubscription subscription) {
        try {
            return method.trySetAccessible();
        } catch (SecurityException e) {
            log.warn("事件监听方法访问权限提升被安全管理器拒绝，eventType={}，group={}，method={}",
                    subscription.eventType(), subscription.group(),
                    method.getDeclaringClass().getName() + "#" + method.getName());
            return false;
        }
    }

    /**
     * 恢复发布时的完整上下文快照到线程上下文与 MDC，供审计与日志链路使用。
     * 先过滤 null 键值：ConcurrentHashMap 不允许 null，不过滤会直接 NPE 导致业务无法执行。
     */
    private static void restoreContext(EventEnvelope envelope) {
        Map<String, String> context = envelope.context();
        Map<String, String> snapshot = new ConcurrentHashMap<>();
        if (context != null) {
            context.forEach((key, value) -> {
                if (key != null && value != null) {
                    snapshot.put(key, value);
                }
            });
        }
        ContextUtil.setLocalMap(snapshot);
        MDC.clear();
        snapshot.forEach(MDC::put);
        MDC.put("eventId", envelope.eventId());
        MDC.put("eventType", envelope.eventType());
        if (envelope.publishThread() != null) {
            MDC.put("publishThread", envelope.publishThread());
        }
    }

    /**
     * 保存调用线程原有上下文，兼容 CallerRunsPolicy 和同步运输，避免误清发布线程。
     *
     * @param context 原有 ContextUtil 快照，null 表示原本不存在
     * @param mdc     原有 MDC 快照，null 表示原本不存在
     */
    private record ContextSnapshot(Map<String, String> context, Map<String, String> mdc) {

        private static ContextSnapshot capture() {
            Map<String, String> current = ContextUtil.getLocalMapOrNull();
            Map<String, String> context = null;
            if (current != null) {
                Map<String, String> copied = new ConcurrentHashMap<>();
                current.forEach((key, value) -> {
                    if (key != null && value != null) {
                        copied.put(key, value);
                    }
                });
                context = copied;
            }
            return new ContextSnapshot(context, MDC.getCopyOfContextMap());
        }

        private void restore() {
            if (context == null) {
                ContextUtil.remove();
            } else {
                ContextUtil.setLocalMap(context);
            }
            if (mdc == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(mdc);
            }
        }
    }

    /** 转换载荷并反射调用监听方法，业务异常包装在 InvocationTargetException 中。 */
    private void invokeOnce(EventEnvelope envelope, EventSubscription subscription)
            throws InvocationTargetException, IllegalAccessException {
        Object payload = serializer.convertPayload(envelope, subscription.payloadType());
        subscription.method().invoke(subscription.bean(), payload);
    }

    /**
     * 本地重试使用的调用入口：解包反射异常，让业务异常类型直接参与重试判定；
     * Error 不包装，清理上下文后原样抛出。
     */
    private void invokeForLocal(EventEnvelope envelope, EventSubscription subscription)
            throws Exception {
        try {
            invokeOnce(envelope, subscription);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    /** 仅在业务未成功时释放 PROCESSING 标记；markSuccess 失败（业务已成功）绝不释放。 */
    private void releaseIfBusinessNotSucceeded(boolean idempotent, boolean businessSucceeded,
            EventConsumeGuard guard, String group, String eventId) {
        if (idempotent && !businessSucceeded) {
            safeRelease(guard, group, eventId);
        }
    }

    /**
     * 守卫操作异常统一转换：只提取异常类型名，不保留 cause 与原始消息
     * （Redis/CacheOps 异常消息可能含连接地址、密钥），转换后仍然失败以触发运输层重试。
     */
    private static EventConsumeOutcome safeAcquire(EventConsumeGuard guard,
            String group, String eventId) {
        EventConsumeOutcome outcome;
        try {
            outcome = guard.acquire(group, eventId);
        } catch (RuntimeException e) {
            throw guardFailure("acquire", group, eventId, e);
        }
        if (outcome == null) {
            throw new IllegalStateException(
                    "消费防重守卫返回了空的抢占结果，group=" + group + "，eventId=" + eventId);
        }
        return outcome;
    }

    private static void safeMarkSuccess(EventConsumeGuard guard,
            String group, String eventId) {
        try {
            guard.markSuccess(group, eventId);
        } catch (RuntimeException e) {
            throw guardFailure("markSuccess", group, eventId, e);
        }
    }

    private static void safeRelease(EventConsumeGuard guard,
            String group, String eventId) {
        try {
            guard.release(group, eventId);
        } catch (RuntimeException e) {
            throw guardFailure("release", group, eventId, e);
        }
    }

    private static EventProcessingException guardFailure(String operation, String group,
            String eventId, RuntimeException failure) {
        return new EventProcessingException("事件消费防重操作失败，操作=" + operation
                + "，eventId=" + eventId + "，group=" + group
                + "，errorType=" + failure.getClass().getName());
    }

    /**
     * 业务异常脱敏：只保留 eventId、group、errorType，不保留原始 message 与 cause；
     * NonRetryableEventException 仍以原类型重新抛出，保留运输层可识别的类型语义。
     */
    private static RuntimeException toRemoteException(Throwable failure,
            EventEnvelope envelope, String group) {
        String message = safeMessage(envelope, group, failure);
        if (failure instanceof NonRetryableEventException) {
            return new NonRetryableEventException(message);
        }
        return new EventProcessingException(message);
    }

    private static String safeMessage(EventEnvelope envelope, String group, Throwable failure) {
        return "事件消费业务处理失败，eventId=" + envelope.eventId()
                + "，group=" + group + "，errorType=" + failure.getClass().getName();
    }

    /** 本地消费最终失败日志：只记录标识字段，不携带原始异常对象。 */
    private void logGiveUp(EventEnvelope envelope, String group, int attempt,
            String errorType, String reason) {
        log.error("事件本地消费最终失败，eventId={}，group={}，attempt={}，errorType={}，reason={}",
                envelope.eventId(), group, attempt, errorType, reason);
    }

    private boolean sleepBeforeRetry(Duration backoff) {
        try {
            Thread.sleep(backoff.toMillis());
            return true;
        } catch (InterruptedException e) {
            // 恢复中断标记并交由上层停止重试
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 按倍数计算下一次退避时间，不超过该消费组配置的退避上限。 */
    private static Duration nextBackoff(EventProperties.Consumer consumer, Duration current) {
        long nextMillis = Math.max(0L, Math.round(current.toMillis() * consumer.getMultiplier()));
        long maxMillis = consumer.getMaxBackoff().toMillis();
        return Duration.ofMillis(Math.min(nextMillis, maxMillis));
    }
}
