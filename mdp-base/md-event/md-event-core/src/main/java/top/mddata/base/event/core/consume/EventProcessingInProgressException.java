package top.mddata.base.event.core.consume;

/**
 * 事件正在其他实例处理（PROCESSING 租约未释放且未过期）时抛出。
 *
 * <p>运输层识别后不应确认丢弃消息，而应按各自机制稍后重新投递。</p>
 */
public class EventProcessingInProgressException extends RuntimeException {

    public EventProcessingInProgressException(String message) {
        super(message);
    }
}
