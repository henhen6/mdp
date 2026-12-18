package top.mddata.base.event.core.envelope;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 基于 Jackson 的事件信封序列化器。
 *
 * <p>时间统一以 ISO-8601 字符串传输，载荷以 JsonNode 承载，
 * 保证信封本身不依赖任何具体事件的 Java 类型。</p>
 *
 * <p>安全要求：Jackson 原始异常的 message 可能回显 payload 中的敏感字段值，
 * 因此对外抛出的 {@link EventSerializationException} 一律不保留原始 cause 与
 * 原始 message，只保留事件标识、异常类型名和安全的字段名路径。</p>
 */
public class EventSerializer {

    private final ObjectMapper objectMapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** 将业务载荷对象转换为 JSON 树，构造信封时使用。 */
    public JsonNode valueToTree(Object payload) {
        try {
            return objectMapper.valueToTree(payload);
        } catch (IllegalArgumentException e) {
            // ObjectMapper 内部已把 Jackson 异常包进 IllegalArgumentException，
            // 其 message 可能含敏感值，只保留异常类型名
            throw new EventSerializationException(
                    "事件载荷转换JSON树失败，异常类型=" + e.getClass().getSimpleName());
        }
    }

    public byte[] serialize(EventEnvelope envelope) {
        try {
            return objectMapper.writeValueAsBytes(envelope);
        } catch (JsonProcessingException e) {
            throw new EventSerializationException(
                    buildFailureMessage("事件序列化失败", envelope, null, e));
        }
    }

    public EventEnvelope deserialize(byte[] body) {
        try {
            return objectMapper.readValue(body, EventEnvelope.class);
        } catch (JsonProcessingException e) {
            // 信封解析失败时无法获取 eventId/eventType，消息只含异常类型
            throw new EventSerializationException(
                    buildFailureMessage("事件信封反序列化失败", null, null, e));
        } catch (IOException e) {
            // 非 JSON 处理类 IO 异常同样不透传原始 message
            throw new EventSerializationException(
                    "事件信封反序列化失败，异常类型=" + e.getClass().getSimpleName());
        }
    }

    public <T> T convertPayload(EventEnvelope envelope, Class<T> payloadType) {
        try {
            return objectMapper.treeToValue(envelope.payload(), payloadType);
        } catch (JsonProcessingException e) {
            throw new EventSerializationException(
                    buildFailureMessage("事件载荷反序列化失败", envelope, payloadType, e));
        }
    }

    /**
     * 组装安全的失败消息：只含事件标识、异常类名与字段名路径，不含任何字段值。
     *
     * @param action      序列化动作描述
     * @param envelope    信封，能取得时提供 eventId/eventType
     * @param payloadType 载荷类型，仅转换载荷时可提供
     * @param cause       Jackson 异常，只提取类名与安全的字段路径
     */
    private static String buildFailureMessage(String action, EventEnvelope envelope,
            Class<?> payloadType, JsonProcessingException cause) {
        StringBuilder message = new StringBuilder(action);
        if (envelope != null) {
            appendPart(message, "eventId", envelope.eventId());
            appendPart(message, "eventType", envelope.eventType());
        }
        if (payloadType != null) {
            appendPart(message, "payloadType", payloadType.getName());
        }
        message.append("，异常类型=").append(cause.getClass().getSimpleName());
        appendSafeFieldPath(message, cause);
        return message.toString();
    }

    /** 仅在值非空时追加键值片段，避免拼出 null。 */
    private static void appendPart(StringBuilder message, String key, String value) {
        if (value != null) {
            message.append("，").append(key).append('=').append(value);
        }
    }

    /**
     * 只提取 JsonMappingException 的字段名路径，绝不提取字段值，
     * 因为字段值可能是密钥、token 等敏感数据。
     */
    private static void appendSafeFieldPath(StringBuilder message, JsonProcessingException cause) {
        if (!(cause instanceof JsonMappingException mappingException)) {
            return;
        }
        String path = mappingException.getPath().stream()
                .map(JsonMappingException.Reference::getFieldName)
                .filter(Objects::nonNull)
                .collect(Collectors.joining("."));
        if (!path.isEmpty()) {
            message.append("，字段=").append(path);
        }
    }
}
