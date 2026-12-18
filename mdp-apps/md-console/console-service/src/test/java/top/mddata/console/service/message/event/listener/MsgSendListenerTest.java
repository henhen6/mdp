package top.mddata.console.service.message.event.listener;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import top.mddata.base.exception.ArgumentException;
import top.mddata.console.dto.message.MsgSendEventPayload;
import top.mddata.console.service.message.strategy.MsgTaskContext;
import top.mddata.console.service.message.strategy.MsgTaskSendGuard;
import top.mddata.console.service.message.strategy.MsgTaskSendResult;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 消息发送事件监听单元测试：验证防重跳过与失败即释放策略。
 * RETRYABLE_ERROR 抛安全异常触发运输层重试；BUSINESS_FAIL/NON_RETRYABLE_ERROR
 * 释放占位后 ACK，不触发自动重试；前置配置错误 ACK 不重试。
 */
class MsgSendListenerTest {

    private static final Long TASK_ID = 9L;

    private final MsgTaskContext msgTaskContext = mock(MsgTaskContext.class);
    private final MsgTaskSendGuard msgTaskSendGuard = mock(MsgTaskSendGuard.class);

    private final MsgSendListener listener = new MsgSendListener(msgTaskContext, msgTaskSendGuard);

    private MsgSendEventPayload payload() {
        return new MsgSendEventPayload().setMsgTaskId(TASK_ID);
    }

    @Test
    void 已成功任务直接跳过且不触碰占位() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(true);

        listener.handleMsgSend(payload());

        verifyNoInteractions(msgTaskSendGuard);
        verify(msgTaskContext, never()).execSend(TASK_ID);
    }

    @Test
    void 发送成功时保留占位且不抛异常() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(true);
        when(msgTaskContext.execSend(TASK_ID)).thenReturn(MsgTaskSendResult.SUCCESS);

        assertThatCode(() -> listener.handleMsgSend(payload())).doesNotThrowAnyException();

        Mockito.verify(msgTaskSendGuard, never()).release(TASK_ID);
    }

    @Test
    void businessFail时释放占位且不抛异常() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(true);
        when(msgTaskContext.execSend(TASK_ID)).thenReturn(MsgTaskSendResult.BUSINESS_FAIL);

        assertThatCode(() -> listener.handleMsgSend(payload())).doesNotThrowAnyException();

        verify(msgTaskSendGuard).release(TASK_ID);
    }

    @Test
    void nonRetryableError时释放占位且不抛异常() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(true);
        when(msgTaskContext.execSend(TASK_ID)).thenReturn(MsgTaskSendResult.NON_RETRYABLE_ERROR);

        assertThatCode(() -> listener.handleMsgSend(payload())).doesNotThrowAnyException();

        verify(msgTaskSendGuard).release(TASK_ID);
    }

    @Test
    void retryableError时释放占位并抛出安全异常触发重试() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(true);
        when(msgTaskContext.execSend(TASK_ID)).thenReturn(MsgTaskSendResult.RETRYABLE_ERROR);

        assertThatThrownBy(() -> listener.handleMsgSend(payload()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("可重试");

        verify(msgTaskSendGuard).release(TASK_ID);
    }

    @Test
    void 前置配置ArgumentException时释放占位并ACK() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(true);
        when(msgTaskContext.execSend(TASK_ID)).thenThrow(new ArgumentException("请配置消息模板"));

        assertThatCode(() -> listener.handleMsgSend(payload())).doesNotThrowAnyException();

        verify(msgTaskSendGuard).release(TASK_ID);
    }

    @Test
    void 未获占位且任务未成功时抛出安全异常() {
        when(msgTaskContext.isSuccess(TASK_ID)).thenReturn(false);
        when(msgTaskSendGuard.tryAcquire(TASK_ID)).thenReturn(false);

        assertThatThrownBy(() -> listener.handleMsgSend(payload()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("其他实例");

        verify(msgTaskContext, never()).execSend(TASK_ID);
        Mockito.verify(msgTaskSendGuard, never()).release(TASK_ID);
    }
}
