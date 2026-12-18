package top.mddata.base.event.spring;

import top.mddata.base.event.core.envelope.EventEnvelope;

/**
 * 进程内事件载体，包装统一事件信封。
 *
 * <p>刻意不继承 {@code ApplicationEvent}：Spring 4.2 起允许发布任意对象作为事件，
 * 不继承可避免携带发布时间等多余语义，事件的唯一事实来源是 {@link EventEnvelope}。</p>
 *
 * @param envelope 事件信封
 */
public record LocalEvent(EventEnvelope envelope) {

    public LocalEvent {
        if (envelope == null) {
            throw new IllegalArgumentException("本地事件的信封不能为空");
        }
    }
}
