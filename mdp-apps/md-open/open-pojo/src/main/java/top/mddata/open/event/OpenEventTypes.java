package top.mddata.open.event;

/**
 * open 模块事件类型常量：与 @MdpEventDefinition(type) 和
 * @MdpEventListener(eventType) 共用，纯 String 常量，不引入 MQ 或 Spring 依赖。
 *
 * @author henhen
 * @since 2026/12/15
 */
public final class OpenEventTypes {

    /** 网关接口调用日志记录事件 */
    public static final String API_CALL_LOG_RECORDED = "open.api-call-log.recorded";

    private OpenEventTypes() {
    }
}
