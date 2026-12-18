package top.mddata.console.service.message.event.listener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.exception.ArgumentException;
import top.mddata.base.util.ContextUtil;
import top.mddata.console.dto.message.MsgSendEventPayload;
import top.mddata.console.event.ConsoleEventTypes;
import top.mddata.console.service.message.strategy.MsgTaskContext;
import top.mddata.console.service.message.strategy.MsgTaskSendGuard;
import top.mddata.console.service.message.strategy.MsgTaskSendResult;

/**
 * 消息发送事件监听：经统一事件传输投递（事务提交后），
 * 依赖任务级占位守卫防多实例重复发送。
 *
 * <p>重试语义：RETRYABLE_ERROR 或未获占位时抛出安全异常（IllegalStateException）
 * 触发运输层重试；BUSINESS_FAIL/NON_RETRYABLE_ERROR 属"失败即释放"——释放占位并 ACK，
 * 不触发自动重试；SUCCESS 保留占位至 1 小时 TTL。
 *
 * @author henhen
 * @date 2020年03月18日17:39:59
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class MsgSendListener {
    private final MsgTaskContext msgTaskContext;
    private final MsgTaskSendGuard msgTaskSendGuard;

    /**
     * 消息任务发送处理
     *
     * @param payload 事件载荷（只含消息任务ID）
     */
    @MdpEventListener(
            eventType = ConsoleEventTypes.MSG_SEND_REQUESTED,
            version = 1,
            payloadType = MsgSendEventPayload.class,
            group = "console.msg-send")
    public void handleMsgSend(MsgSendEventPayload payload) {
        Long msgTaskId = payload.getMsgTaskId();
        String publishThread = MDC.get("publishThread");
        String currentThread = Thread.currentThread().getName();
        log.info("[事件消费] eventId={}，msgTaskId={}，currentThread={}，publishThread={}，"
                        + "sameThread={}，traceId={}，userId={}，contextKeys={}",
                MDC.get("eventId"), msgTaskId, currentThread, publishThread,
                currentThread.equals(publishThread), MDC.get("trace"), ContextUtil.getUserId(),
                ContextUtil.getLocalMap().keySet());
        if (msgTaskContext.isSuccess(msgTaskId)) {
            return;
        }
        if (!msgTaskSendGuard.tryAcquire(msgTaskId)) {
            if (msgTaskContext.isSuccess(msgTaskId)) {
                return;
            }
            // 双重检查仍未成功，说明其他实例正在发送，抛出安全异常触发重试
            throw new IllegalStateException("消息任务正在其他实例执行，msgTaskId=" + msgTaskId);
        }

        MsgTaskSendResult result;
        try {
            result = msgTaskContext.execSend(msgTaskId);
        } catch (ArgumentException e) {
            // execSend 事务外的前置校验失败（任务/模板/接口配置缺失）：释放占位并 ACK，不触发自动重试
            msgTaskSendGuard.release(msgTaskId);
            log.warn("消息任务配置错误，跳过重试, msgTaskId={}", msgTaskId, e);
            return;
        } catch (RuntimeException e) {
            // 释放占位，允许重试重新进入发送流程
            msgTaskSendGuard.release(msgTaskId);
            throw e;
        }
        if (result == MsgTaskSendResult.RETRYABLE_ERROR) {
            msgTaskSendGuard.release(msgTaskId);
            throw new IllegalStateException("消息发送存在可重试异常，msgTaskId=" + msgTaskId);
        }
        // BUSINESS_FAIL / NON_RETRYABLE_ERROR：失败即释放，允许后续手动重发，不自动重试
        if (result == MsgTaskSendResult.BUSINESS_FAIL || result == MsgTaskSendResult.NON_RETRYABLE_ERROR) {
            msgTaskSendGuard.release(msgTaskId);
        }
    }

}
