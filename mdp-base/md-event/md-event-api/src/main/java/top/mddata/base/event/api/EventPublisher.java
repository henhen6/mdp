package top.mddata.base.event.api;

/** 业务模块唯一的事件发布入口。 */
public interface EventPublisher {

    /**
     * 按事件定义的默认事务阶段发布事件。
     *
     * @param event 待发布事件，事件类必须标注 {@link MdpEventDefinition}
     */
    void publish(MdpEvent<?> event);

    /**
     * 发布事件，并临时覆盖事件定义的默认事务阶段。
     *
     * @param event         待发布事件，事件类必须标注 {@link MdpEventDefinition}
     * @param phaseOverride 本次发布使用的事务阶段，为 {@code null} 时使用事件默认值
     */
    void publish(MdpEvent<?> event, PublishPhase phaseOverride);
}
