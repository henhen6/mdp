package top.mddata.worker.processors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.annotation.Transactional;
import tech.powerjob.worker.core.processor.ProcessResult;
import tech.powerjob.worker.core.processor.TaskContext;
import top.mddata.base.exception.ArgumentException;
import top.mddata.console.service.message.strategy.MsgTaskContext;
import top.mddata.console.service.message.strategy.MsgTaskSendGuard;
import top.mddata.console.service.message.strategy.MsgTaskSendResult;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 定时消息发送 processor 单元测试：验证占位守卫复用、
 * RETRYABLE_ERROR 释放占位并返回失败（不抛异常回滚 FAIL/InterfaceLog）。
 */
class MsgTaskSendProcessorTest {

    private final MsgTaskContext msgTaskContext = mock(MsgTaskContext.class);
    private final MsgTaskSendGuard msgTaskSendGuard = mock(MsgTaskSendGuard.class);

    private MsgTaskSendProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new MsgTaskSendProcessor(msgTaskContext, msgTaskSendGuard);
    }

    private TaskContext contextOf(String instanceParams) {
        TaskContext context = mock(TaskContext.class);
        when(context.getInstanceParams()).thenReturn(instanceParams);
        when(context.getJobParams()).thenReturn("");
        return context;
    }

    @Test
    void 未获占位且任务已成功时返回成功跳过() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(false);
        when(msgTaskContext.isSuccess(9L)).thenReturn(true);

        ProcessResult result = processor.process(contextOf("9"));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).contains("已成功");
    }

    @Test
    void 任务已成功时占位前直接跳过避免过期重发() {
        when(msgTaskContext.isSuccess(9L)).thenReturn(true);

        ProcessResult result = processor.process(contextOf("9"));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).contains("已成功");
        // 占位 TTL 过期后重投的场景：不重新占位、不重复发送
        verify(msgTaskSendGuard, never()).tryAcquire(9L);
        verify(msgTaskContext, never()).execSend(9L);
    }

    @Test
    void 未获占位且任务未成功时保持成功跳过() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(false);
        when(msgTaskContext.isSuccess(9L)).thenReturn(false);

        ProcessResult result = processor.process(contextOf("9"));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).contains("跳过重复触发");
    }

    @Test
    void retryableError时应释放占位且返回失败() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(true);
        when(msgTaskContext.execSend(9L)).thenReturn(MsgTaskSendResult.RETRYABLE_ERROR);

        ProcessResult result = processor.process(contextOf("9"));

        // 不抛异常：保证 execSend 内部已提交的 FAIL 状态与接口日志不被回滚
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMsg()).contains("可重试异常");
        verify(msgTaskSendGuard).release(9L);
    }

    @Test
    void businessFail时释放占位且返回完成不触发重试() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(true);
        when(msgTaskContext.execSend(9L)).thenReturn(MsgTaskSendResult.BUSINESS_FAIL);

        ProcessResult result = processor.process(contextOf("9"));

        // 失败即释放：业务失败以成功结果返回，PowerJob 不自动重试
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).contains("定时消息发送完成");
        verify(msgTaskSendGuard).release(9L);
    }

    @Test
    void nonRetryableError时释放占位且返回完成() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(true);
        when(msgTaskContext.execSend(9L)).thenReturn(MsgTaskSendResult.NON_RETRYABLE_ERROR);

        ProcessResult result = processor.process(contextOf("9"));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).contains("定时消息发送完成");
        verify(msgTaskSendGuard).release(9L);
    }

    @Test
    void 前置配置ArgumentException时释放占位且返回失败() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(true);
        when(msgTaskContext.execSend(9L)).thenThrow(new ArgumentException("请配置消息模板"));

        ProcessResult result = processor.process(contextOf("9"));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMsg()).contains("配置错误");
        verify(msgTaskSendGuard).release(9L);
    }

    @Test
    void execSend抛运行时异常时释放占位并原样抛出() {
        when(msgTaskSendGuard.tryAcquire(9L)).thenReturn(true);
        RuntimeException boom = new RuntimeException("接口调用崩溃");
        when(msgTaskContext.execSend(9L)).thenThrow(boom);

        assertThatThrownBy(() -> processor.process(contextOf("9"))).isSameAs(boom);
        verify(msgTaskSendGuard).release(9L);
    }

    @Test
    void process方法不应声明事务注解() throws NoSuchMethodException {
        // processor 不直接写库，execSend 自带事务；误加 @Transactional 会破坏
        // RETRYABLE_ERROR 时不抛异常返回失败的语义（无异常可回滚），反射断言防回归
        Method method = MsgTaskSendProcessor.class.getMethod("process", TaskContext.class);
        assertThat(method.getAnnotation(Transactional.class)).isNull();
    }
}
