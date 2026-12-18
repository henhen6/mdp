package top.mddata.workbench.event.listener;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockitoAnnotations;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.common.entity.User;
import top.mddata.workbench.dto.LoginLogDto;
import top.mddata.workbench.enumeration.AuthTypeEnum;
import top.mddata.workbench.enumeration.LoginEventTypeEnum;
import top.mddata.workbench.enumeration.LoginStatusEnum;
import top.mddata.workbench.service.audit.LoginLogService;
import top.mddata.workbench.service.user.SsoUserService;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link LoginListener} 登录日志监听单测：直接以 {@link LoginLogDto} 载荷调用，
 * 验证成功登录重置密码错误次数、密码错误累计次数、用户不存在仍落库，
 * 以及 @MdpEventListener 消费契约声明。
 *
 * @author tangyh
 */
class LoginListenerTest {

    private static final Long USER_ID = 1L;

    private SsoUserService ssoUserService;
    private LoginLogService loginLogService;
    private LoginListener listener;

    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        // workbench-service 仅依赖 mockito-core，手动初始化与 MockitoExtension 等价
        mocks = MockitoAnnotations.openMocks(this);
        ssoUserService = mock(SsoUserService.class);
        loginLogService = mock(LoginLogService.class);
        listener = new LoginListener(ssoUserService, loginLogService);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void 成功登录重置密码错误次数并保存登录日志() {
        User user = user();
        when(ssoUserService.getByUsername("zhangsan")).thenReturn(user);
        LoginLogDto dto = dto()
                .setStatus(LoginStatusEnum.SUCCESS)
                .setStatusReason("登录成功");

        listener.saveSysLog(dto);

        verify(ssoUserService).getByUsername("zhangsan");
        verify(ssoUserService).resetPwErrorNum(USER_ID);
        verify(loginLogService).save(dto, user);
        verifyNoMoreInteractions(ssoUserService, loginLogService);
    }

    @Test
    void 密码错误时累计密码错误次数() {
        User user = user();
        when(ssoUserService.getByUsername("zhangsan")).thenReturn(user);
        LoginLogDto dto = dto()
                .setStatus(LoginStatusEnum.FAIL)
                .setPasswordError(true)
                .setStatusReason("用户名或密码错误");

        listener.saveSysLog(dto);

        verify(ssoUserService).getByUsername("zhangsan");
        verify(ssoUserService).incrPwErrorNumById(USER_ID);
        verify(loginLogService).save(dto, user);
        verifyNoMoreInteractions(ssoUserService, loginLogService);
    }

    @Test
    void 用户不存在时仍保存登录日志() {
        when(ssoUserService.getByUsername("ghost")).thenReturn(null);
        LoginLogDto dto = dto()
                .setStatus(LoginStatusEnum.SUCCESS)
                .setStatusReason("登录成功");

        listener.saveSysLog(dto);

        verify(loginLogService).save(dto, (User) null);
        verifyNoMoreInteractions(loginLogService);
    }

    @Test
    void 非登录事件不触发密码错误次数调整() {
        User user = user();
        when(ssoUserService.getByUsername("zhangsan")).thenReturn(user);
        LoginLogDto dto = dto()
                .setEventType(LoginEventTypeEnum.LOGOUT)
                .setStatus(LoginStatusEnum.SUCCESS)
                .setStatusReason("退出成功");

        listener.saveSysLog(dto);

        verify(ssoUserService).getByUsername("zhangsan");
        verify(loginLogService).save(dto, user);
        verifyNoMoreInteractions(ssoUserService, loginLogService);
    }

    @Test
    void 消费契约注解声明正确() throws Exception {
        Method method = LoginListener.class.getMethod("saveSysLog", LoginLogDto.class);
        MdpEventListener annotation = method.getAnnotation(MdpEventListener.class);
        assertNotNull(annotation, "saveSysLog 必须声明 @MdpEventListener");
        assertEquals("workbench.login.recorded", annotation.eventType());
        assertEquals(1, annotation.version());
        assertEquals(LoginLogDto.class, annotation.payloadType());
        assertEquals("workbench.login-log", annotation.group());
        // 线程模型已由统一事件运输接管，不再使用 Spring @Async
        assertFalse(method.isAnnotationPresent(org.springframework.scheduling.annotation.Async.class),
                "saveSysLog 不允许再声明 @Async");
        // 事件契约统一为 MdpEvent，不再是 Spring ApplicationEvent
        assertFalse(org.springframework.context.ApplicationEvent.class
                        .isAssignableFrom(top.mddata.workbench.event.LoginEvent.class),
                "LoginEvent 不应再继承 Spring ApplicationEvent");
    }

    private User user() {
        User user = new User();
        user.setId(USER_ID);
        user.setUsername("zhangsan");
        return user;
    }

    private LoginLogDto dto() {
        return new LoginLogDto()
                .setAccount("zhangsan")
                .setAuthType(AuthTypeEnum.USERNAME)
                .setEventType(LoginEventTypeEnum.LOGIN);
    }
}
