package top.mddata.base.log.event;


import top.mddata.base.constant.BaseEventTypes;
import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.base.event.api.PublishPhase;
import top.mddata.base.model.log.OptLogDTO;

/**
 * 系统日志事件：载荷只包含可跨进程序列化的 {@link OptLogDTO}，
 * 经统一事件运输（EventPublisher）发布，由 base.sys-request-log 消费组落库或打印。
 *
 * @author henhen6
 * @date 2019-07-01 15:13
 */
@MdpEventDefinition(type = BaseEventTypes.SYS_LOG_RECORDED, version = 1, phase = PublishPhase.IMMEDIATE)
public class SysLogEvent implements MdpEvent<OptLogDTO> {

    private final OptLogDTO payload;

    public SysLogEvent(OptLogDTO source) {
        this.payload = source;
    }

    @Override
    public OptLogDTO getPayload() {
        return payload;
    }

    /**
     * 兼容旧 ApplicationEvent 用法，语义等同 {@link #getPayload()}
     */
    public OptLogDTO getSource() {
        return payload;
    }
}
