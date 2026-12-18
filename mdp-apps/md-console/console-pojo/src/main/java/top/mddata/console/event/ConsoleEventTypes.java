package top.mddata.console.event;

/**
 * console 模块事件类型常量：与 @MdpEventDefinition(type) 和
 * @MdpEventListener(eventType) 共用，纯 String 常量，不引入 MQ 或 Spring 依赖。
 *
 * @author henhen
 * @since 2026/12/15
 */
public final class ConsoleEventTypes {

    /** 消息发送请求事件 */
    public static final String MSG_SEND_REQUESTED = "console.msg-send.requested";

    private ConsoleEventTypes() {
    }
}
