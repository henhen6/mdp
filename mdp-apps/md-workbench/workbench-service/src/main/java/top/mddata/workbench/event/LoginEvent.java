package top.mddata.workbench.event;

import top.mddata.base.event.api.MdpEvent;
import top.mddata.base.event.api.MdpEventDefinition;
import top.mddata.workbench.dto.LoginLogDto;

/**
 * 登录事件：载荷只包含可跨进程序列化的 {@link LoginLogDto}，
 * 经统一事件运输（EventPublisher）发布，由 workbench.login-log 消费组落库。
 *
 * @author henhen6
 * @date 2020年03月18日17:22:55
 */
@MdpEventDefinition(type = WorkbenchEventTypes.LOGIN_RECORDED, version = 1)
public class LoginEvent implements MdpEvent<LoginLogDto> {

    private final LoginLogDto payload;

    public LoginEvent(LoginLogDto source) {
        this.payload = source;
    }

    @Override
    public LoginLogDto getPayload() {
        return payload;
    }

    /**
     * 兼容旧 ApplicationEvent 用法，语义等同 {@link #getPayload()}
     */
    public LoginLogDto getSource() {
        return payload;
    }
}
