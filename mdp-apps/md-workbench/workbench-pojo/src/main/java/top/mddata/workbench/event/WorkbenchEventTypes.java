package top.mddata.workbench.event;

/**
 * workbench 模块事件类型常量：与 @MdpEventDefinition(type) 和
 * @MdpEventListener(eventType) 共用，纯 String 常量，不引入 MQ 或 Spring 依赖。
 *
 * @author tangyh
 * @since 2026/12/15
 */
public final class WorkbenchEventTypes {

    /** 登录日志记录事件 */
    public static final String LOGIN_RECORDED = "workbench.login.recorded";

    private WorkbenchEventTypes() {
    }
}
