package top.mddata.workbench.event.listener;

import cn.hutool.core.util.StrUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.util.ContextUtil;
import top.mddata.common.entity.User;
import top.mddata.workbench.dto.LoginLogDto;
import top.mddata.workbench.enumeration.AuthTypeEnum;
import top.mddata.workbench.enumeration.LoginEventTypeEnum;
import top.mddata.workbench.enumeration.LoginStatusEnum;
import top.mddata.workbench.event.WorkbenchEventTypes;
import top.mddata.workbench.service.audit.LoginLogService;
import top.mddata.workbench.service.user.SsoUserService;

/**
 * 登录事件监听，用于记录登录日志
 *
 * @author henhen6
 * @date 2020年03月18日17:39:59
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class LoginListener {
    private final SsoUserService ssoUserService;
    private final LoginLogService loginLogService;

    /**
     * 载荷直接使用 LoginLogDto，线程模型由统一事件运输的执行器接管
     */
    @MdpEventListener(
            eventType = WorkbenchEventTypes.LOGIN_RECORDED,
            version = 1,
            payloadType = LoginLogDto.class,
            group = "workbench.login-log")
    public void saveSysLog(LoginLogDto loginLogDto) {
        String publishThread = MDC.get("publishThread");
        String currentThread = Thread.currentThread().getName();
        log.info("[事件消费] eventId={}，loginUserId={}，currentThread={}，publishThread={}，"
                        + "sameThread={}，traceId={}，userId={}，contextKeys={}",
                MDC.get("eventId"), loginLogDto.getUserId(), currentThread, publishThread,
                currentThread.equals(publishThread), MDC.get("trace"), ContextUtil.getUserId(),
                ContextUtil.getLocalMap().keySet());

        User user = resolveUser(loginLogDto);

        if (user != null) {
            // 重置/累计密码错误次数仅对登录事件有意义，退出、注销等事件不触发
            if (loginLogDto.getEventType() == LoginEventTypeEnum.LOGIN) {
                if (LoginStatusEnum.SUCCESS.eq(loginLogDto.getStatus())) {
                    // 重置错误次数 和 最后登录时间
                    this.ssoUserService.resetPwErrorNum(user.getId());
                } else if (loginLogDto.isPasswordError()) {
                    // 密码错误
                    this.ssoUserService.incrPwErrorNumById(user.getId());
                }
            }
        } else {
            log.warn("登录事件未找到用户，eventId={}，loginUserId={}，authType={}",
                    MDC.get("eventId"), loginLogDto.getUserId(), loginLogDto.getAuthType());
        }

        loginLogService.save(loginLogDto, user);
    }

    /**
     * 按认证方式反查用户：优先按账号精确匹配，其次按 userId 回查
     */
    private User resolveUser(LoginLogDto loginLogDto) {
        if (StrUtil.isNotEmpty(loginLogDto.getAccount())) {
            AuthTypeEnum authType = loginLogDto.getAuthType();
            if (authType == AuthTypeEnum.PHONE) {
                return ssoUserService.getByPhone(loginLogDto.getAccount());
            }
            if (authType == AuthTypeEnum.EMAIL) {
                return ssoUserService.getByEmail(loginLogDto.getAccount());
            }
            return ssoUserService.getByUsername(loginLogDto.getAccount());
        }
        if (loginLogDto.getUserId() != null) {
            return ssoUserService.getByIdCache(loginLogDto.getUserId());
        }
        return null;
    }

}
