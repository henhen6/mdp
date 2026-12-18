package top.mddata.base.event.core.consume;

/**
 * 远端事件消费业务处理失败时向运输层传播的统一异常。
 *
 * <p>安全要求：业务异常的原始 message 可能含 payload、token 等敏感数据，
 * 因此本异常只携带 eventId、group、errorType，<b>刻意不保留 cause</b>，
 * 也不提供带 cause 的构造方法。运输层与日志只能据此做重试或死信决策。</p>
 */
public class EventProcessingException extends RuntimeException {

    public EventProcessingException(String message) {
        super(message);
    }
}
