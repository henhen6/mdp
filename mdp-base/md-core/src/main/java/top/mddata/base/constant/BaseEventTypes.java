package top.mddata.base.constant;

/**
 * base 基础模块事件类型常量：与 @MdpEventDefinition(type) 和
 * @MdpEventListener(eventType) 共用，纯 String 常量，不引入 MQ 或 Spring 依赖。
 *
 * @author tangyh
 * @since 2026/12/15
 */
public final class BaseEventTypes {

    /** 操作日志（请求/响应日志）记录事件 */
    public static final String SYS_LOG_RECORDED = "base.sys-log.recorded";

    private BaseEventTypes() {
    }
}
