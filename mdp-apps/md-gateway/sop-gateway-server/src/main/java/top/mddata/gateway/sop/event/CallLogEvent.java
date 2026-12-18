package top.mddata.gateway.sop.event;

import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.base.event.api.PublishPhase;
import top.mddata.open.entity.admin.ApiCallLog;
import top.mddata.open.event.OpenEventTypes;

/**
 * 网关接口调用日志事件：载荷为 {@link ApiCallLog}，
 * 经统一事件运输（EventPublisher）发布，由 open.api-call-log 消费组落库。
 *
 * @author henhen6
 * @date 2026年01月12日23:29:21
 */
@MdpEventDefinition(
        type = OpenEventTypes.API_CALL_LOG_RECORDED,
        version = 1,
        phase = PublishPhase.IMMEDIATE)
public class CallLogEvent implements MdpEvent<ApiCallLog> {

    private final ApiCallLog payload;

    public CallLogEvent(ApiCallLog source) {
        this.payload = source;
    }

    @Override
    public ApiCallLog getPayload() {
        return payload;
    }

    /**
     * 兼容旧 ApplicationEvent 用法，语义等同 {@link #getPayload()}
     */
    public ApiCallLog getSource() {
        return payload;
    }
}
