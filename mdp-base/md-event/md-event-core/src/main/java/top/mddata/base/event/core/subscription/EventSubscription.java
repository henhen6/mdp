package top.mddata.base.event.core.subscription;

import java.lang.reflect.Method;

/**
 * 单个消费方法的订阅描述，注册表据此做冲突校验，运输实现据此建立队列和处理器。
 *
 * @param eventType   订阅的事件类型
 * @param version     事件契约版本，从 1 开始
 * @param payloadType 消息载荷反序列化的目标类型
 * @param group       消费组，同组竞争消费、跨组各收一份
 * @param executor    仅本地 Spring 运输使用的线程池名称，空串表示默认执行器
 * @param bean        监听方法所在的目标 bean
 * @param method      被反射调用的监听方法
 */
public record EventSubscription(
        String eventType,
        int version,
        Class<?> payloadType,
        String group,
        String executor,
        Object bean,
        Method method) {

    public EventSubscription {
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("订阅的 eventType 不能为空");
        }
        if (group == null || group.isBlank()) {
            throw new IllegalArgumentException("订阅的 group 不能为空，eventType=" + eventType);
        }
        if (version < 1) {
            throw new IllegalArgumentException(
                    "订阅的 version 必须为正整数，eventType=" + eventType + "，group=" + group);
        }
        if (payloadType == null) {
            throw new IllegalArgumentException(
                    "订阅的 payloadType 不能为空，eventType=" + eventType + "，group=" + group);
        }
        if (bean == null) {
            throw new IllegalArgumentException(
                    "订阅的 bean 不能为空，eventType=" + eventType + "，group=" + group);
        }
        if (method == null) {
            throw new IllegalArgumentException(
                    "订阅的 method 不能为空，eventType=" + eventType + "，group=" + group);
        }
        // 统一空值语义，避免运输实现按 null 与空串分别判断执行器
        if (executor == null) {
            executor = "";
        }
    }
}
