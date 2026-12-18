package top.mddata.console.service.message.event;

import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.base.event.api.PublishPhase;
import top.mddata.console.dto.message.MsgSendEventPayload;
import top.mddata.console.event.ConsoleEventTypes;

/**
 * 消息发送请求事件：必须等发布事务提交后再投递，
 * 否则消费端可能读到未提交的消息任务数据。
 *
 * @author henhen
 * @date 2020年03月18日17:22:55
 */
@MdpEventDefinition(
        type = ConsoleEventTypes.MSG_SEND_REQUESTED,
        version = 1,
        phase = PublishPhase.AFTER_COMMIT_REQUIRED)
public class MsgSendEvent implements MdpEvent<MsgSendEventPayload> {

    private final MsgSendEventPayload payload;

    public MsgSendEvent(MsgSendEventPayload payload) {
        this.payload = payload;
    }

    @Override
    public MsgSendEventPayload getPayload() {
        return payload;
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(payload.getMsgTaskId());
    }

    /**
     * 兼容旧 ApplicationEvent 用法，语义等同 {@link #getPayload()}
     */
    public MsgSendEventPayload getSource() {
        return payload;
    }
}
