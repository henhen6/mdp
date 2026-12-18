package top.mddata.base.event.core.envelope;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Map;

/**
 * 跨进程传输的统一事件信封，payload 不携带 Java 类名。
 *
 * @param eventId     事件唯一标识，用于幂等与链路追踪
 * @param eventType   事件类型，消费者据此选择处理器
 * @param version     事件契约版本，支持 payload 结构演进
 * @param source      事件来源应用或模块
 * @param aggregateId 聚合标识，用于按业务键保序
 * @param occurredAt  事件发生时间
 * @param context     透传上下文，如 traceId 等字符串键值
 * @param payload       以 JSON 树承载的事件载荷，类型由 eventType 决定
 * @param publishThread 发布事件时的线程名，用于排查本地同步/异步执行差异
 */
public record EventEnvelope(
        String eventId,
        String eventType,
        int version,
        String source,
        String aggregateId,
        Instant occurredAt,
        Map<String, String> context,
        JsonNode payload,
        String publishThread) {

    /** 兼容未提供发布线程的旧消息和测试构造。 */
    public EventEnvelope(String eventId, String eventType, int version, String source,
            String aggregateId, Instant occurredAt, Map<String, String> context,
            JsonNode payload) {
        this(eventId, eventType, version, source, aggregateId, occurredAt,
                context, payload, null);
    }
}
