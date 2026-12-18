package top.mddata.base.event.core.envelope;

/**
 * 事件信封或载荷序列化失败时抛出。
 *
 * <p>仅保留无 cause 的 String 构造器：Jackson 原始异常的 message 可能回显
 * payload 中的敏感字段值，因此严禁把原始异常或其消息透传出来。</p>
 */
public class EventSerializationException extends RuntimeException {

    public EventSerializationException(String message) {
        super(message);
    }
}
