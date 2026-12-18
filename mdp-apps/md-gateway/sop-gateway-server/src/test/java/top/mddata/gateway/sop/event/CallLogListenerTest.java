package top.mddata.gateway.sop.event;

import org.junit.jupiter.api.Test;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.open.entity.admin.ApiCallLog;
import top.mddata.open.event.OpenEventTypes;
import top.mddata.open.mapper.admin.ApiCallLogMapper;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link CallLogListener} 调用日志监听单测：直接以 {@link ApiCallLog} 载荷调用，
 * 验证落库成功、mapper 异常向上抛给统一分发器，以及 @MdpEventListener 消费契约声明。
 *
 * @author tangyh
 */
class CallLogListenerTest {

    @Test
    void 调用日志正常落库() {
        ApiCallLogMapper mapper = mock(ApiCallLogMapper.class);
        CallLogListener listener = new CallLogListener(mapper);
        ApiCallLog apiCallLog = new ApiCallLog();

        listener.saveApiCallLog(apiCallLog);

        verify(mapper).insert(apiCallLog);
    }

    @Test
    void insert失败时异常应传播给统一分发器() {
        ApiCallLogMapper mapper = mock(ApiCallLogMapper.class);
        when(mapper.insert(any(ApiCallLog.class)))
                .thenThrow(new RuntimeException("数据库不可用"));
        CallLogListener listener = new CallLogListener(mapper);

        assertThatThrownBy(() -> listener.saveApiCallLog(new ApiCallLog()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("数据库不可用");
    }

    @Test
    void 消费契约注解声明正确() throws Exception {
        Method method = CallLogListener.class.getMethod("saveApiCallLog", ApiCallLog.class);
        MdpEventListener annotation = method.getAnnotation(MdpEventListener.class);
        assertNotNull(annotation, "saveApiCallLog 必须声明 @MdpEventListener");
        assertEquals(OpenEventTypes.API_CALL_LOG_RECORDED, annotation.eventType());
        assertEquals(1, annotation.version());
        assertEquals(ApiCallLog.class, annotation.payloadType());
        assertEquals("open.api-call-log", annotation.group());
        assertEquals("apiCallLogExecutor", annotation.executor());
        // 线程模型已由统一事件运输接管，不再使用 Spring @Async
        assertFalse(method.isAnnotationPresent(org.springframework.scheduling.annotation.Async.class),
                "saveApiCallLog 不允许再声明 @Async");
        // 事件契约统一为 MdpEvent，不再是 Spring ApplicationEvent
        assertFalse(org.springframework.context.ApplicationEvent.class
                        .isAssignableFrom(CallLogEvent.class),
                "CallLogEvent 不应再继承 Spring ApplicationEvent");
        assertThat(CallLogEvent.class)
                .isAssignableTo(top.mddata.base.event.api.MdpEvent.class);
    }
}
