package top.mddata.base.event.core.subscription;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 订阅注册表。
 *
 * <p>一个消费组对应 MQ 中一个队列或消费组实体，只能绑定唯一的 eventType + version；
 * 同一事件也不允许两个方法重复订阅，避免消息被静默瓜分或轮流消费。</p>
 *
 * <p>注册只发生在容器启动扫描阶段，{@code register} 加锁保证检查与写入原子；
 * 读取使用 {@link CopyOnWriteArrayList} 保证运输启动遍历时的可见性。</p>
 */
public class EventSubscriptionRegistry {

    private final CopyOnWriteArrayList<EventSubscription> subscriptions = new CopyOnWriteArrayList<>();

    /**
     * 注册订阅，冲突时启动阶段直接失败。
     *
     * @param candidate 待注册的订阅
     * @throws IllegalStateException 同组绑定不同事件，或同一事件被重复注册
     */
    public synchronized void register(EventSubscription candidate) {
        for (EventSubscription existing : subscriptions) {
            if (!existing.group().equals(candidate.group())) {
                continue;
            }
            if (isSameEvent(existing, candidate)) {
                throw new IllegalStateException(
                        "同一消费组对同一事件重复注册，不允许两个方法瓜分一个队列，group="
                                + candidate.group() + "，eventType=" + candidate.eventType()
                                + "，version=" + candidate.version() + "，已有方法="
                                + describeMethod(existing) + "，冲突方法="
                                + describeMethod(candidate));
            }
            throw new IllegalStateException(
                    "同一消费组只能订阅一个事件类型和版本，group=" + candidate.group()
                            + "，已订阅 eventType=" + existing.eventType() + "，version="
                            + existing.version() + "，新订阅 eventType=" + candidate.eventType()
                            + "，version=" + candidate.version());
        }
        subscriptions.add(candidate);
    }

    /**
     * 按事件类型和版本查询全部消费组订阅。
     *
     * @param eventType 事件类型
     * @param version   事件版本
     * @return 匹配的订阅列表，不同消费组各有一项
     */
    public List<EventSubscription> find(String eventType, int version) {
        return subscriptions.stream()
                .filter(item -> item.version() == version)
                .filter(item -> item.eventType().equals(eventType))
                .toList();
    }

    /** 返回全部已注册订阅的快照。 */
    public List<EventSubscription> all() {
        return List.copyOf(subscriptions);
    }

    private boolean isSameEvent(EventSubscription existing, EventSubscription candidate) {
        return existing.eventType().equals(candidate.eventType())
                && existing.version() == candidate.version();
    }

    private String describeMethod(EventSubscription subscription) {
        return subscription.method().getDeclaringClass().getName() + "#"
                + subscription.method().getName();
    }
}
