package top.mddata.base.log.event;

import org.junit.jupiter.api.Test;
import top.mddata.base.constant.BaseEventTypes;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.model.log.OptLogDTO;
import top.mddata.base.util.LogSuppressUtil;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link SysLogListener} 操作日志监听单测：直接以 {@link OptLogDTO} 载荷调用，
 * 验证 consumer 收到同一 payload、日志抑制标记必定释放，
 * 以及 @MdpEventListener 消费契约声明。
 *
 * @author tangyh
 */
class SysLogListenerTest {

    @Test
    void consumer收到同一载荷对象() {
        AtomicReference<OptLogDTO> received = new AtomicReference<>();
        SysLogListener listener = new SysLogListener(received::set);
        OptLogDTO optLog = new OptLogDTO().setTrace("trace-1").setUserId(1L);

        listener.saveSysLog(optLog);

        assertThat(received.get()).isSameAs(optLog);
    }

    @Test
    void 正常处理后释放日志抑制标记() {
        SysLogListener listener = new SysLogListener(dto -> {
            // 执行期间抑制标记应处于开启状态
            assertThat(LogSuppressUtil.isSuppressed()).isTrue();
        });

        listener.saveSysLog(new OptLogDTO());

        assertThat(LogSuppressUtil.isSuppressed()).isFalse();
    }

    @Test
    void consumer抛异常时仍释放抑制标记() {
        @SuppressWarnings("unchecked")
        java.util.function.Consumer<OptLogDTO> consumer = mock(java.util.function.Consumer.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("落库失败"))
                .when(consumer).accept(org.mockito.ArgumentMatchers.any());
        SysLogListener listener = new SysLogListener(consumer);

        assertThatThrownBy(() -> listener.saveSysLog(new OptLogDTO()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("落库失败");
        assertThat(LogSuppressUtil.isSuppressed()).isFalse();
    }

    @Test
    void 消费契约注解声明正确() throws Exception {
        Method method = SysLogListener.class.getMethod("saveSysLog", OptLogDTO.class);
        MdpEventListener annotation = method.getAnnotation(MdpEventListener.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.eventType()).isEqualTo(BaseEventTypes.SYS_LOG_RECORDED);
        assertThat(annotation.eventType()).isEqualTo("base.sys-log.recorded");
        assertThat(annotation.group()).isEqualTo("base.sys-request-log-${mdp.log.type:LOGGER}");
        assertThat(annotation.payloadType()).isEqualTo(OptLogDTO.class);
        assertThat(annotation.version()).isEqualTo(1);

        // 线程模型由统一事件运输接管，不再使用 Spring @Async / @EventListener / @Order
        assertThat(method.isAnnotationPresent(org.springframework.scheduling.annotation.Async.class))
                .as("saveSysLog 不允许再声明 @Async").isFalse();
        assertThat(method.isAnnotationPresent(org.springframework.context.event.EventListener.class))
                .as("saveSysLog 不允许再声明 @EventListener").isFalse();
        assertThat(method.isAnnotationPresent(org.springframework.core.annotation.Order.class))
                .as("saveSysLog 不允许再声明 @Order").isFalse();
    }
}
