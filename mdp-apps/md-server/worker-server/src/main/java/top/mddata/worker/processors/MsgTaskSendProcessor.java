package top.mddata.worker.processors;

import cn.hutool.core.util.StrUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tech.powerjob.worker.core.processor.ProcessResult;
import tech.powerjob.worker.core.processor.TaskContext;
import tech.powerjob.worker.core.processor.sdk.BasicProcessor;
import top.mddata.base.exception.ArgumentException;
import top.mddata.console.service.message.strategy.MsgTaskContext;
import top.mddata.console.service.message.strategy.MsgTaskSendGuard;
import top.mddata.console.service.message.strategy.MsgTaskSendResult;

/**
 * 定时消息任务发送：PowerJob 延迟实例到点触发（instanceParams = 消息任务ID）。
 *
 * <p>链路：MsgTaskServiceImpl.submitTimingJob 经 OpenAPI runJob 创建延迟实例，
 * 本 processor 到点执行发送（与即时发送共用 MsgTaskContext.execSend 链路）。
 *
 * <p>配套常驻 job 在 PowerJob 控制台创建一次：
 * timeExpressionType=API、processor=本类全限定名，jobId 配置于 powerjob.server.msg-job-id。
 *
 * <p>幂等：InstanceStatusChecker 超时重投可能造成双触发，先查持久化成功状态，
 * 再经 MsgTaskSendGuard 统一占位（与即时发送共用同一 key）；可重试异常与配置错误
 * 释放占位，以支持 PowerJob 手动重试 instance。
 *
 * <p>本类不直接写库，无需事务；execSend 自带事务，
 * RETRYABLE_ERROR 的 FAIL 状态与接口日志在 execSend 事务内提交不受影响。
 *
 * @author henhen6
 * @since 2026-10-31
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MsgTaskSendProcessor implements BasicProcessor {

    private final MsgTaskContext msgTaskContext;
    private final MsgTaskSendGuard msgTaskSendGuard;

    @Override
    public ProcessResult process(TaskContext context) {
        String msgTaskIdStr = StrUtil.blankToDefault(context.getInstanceParams(), context.getJobParams());
        if (StrUtil.isBlank(msgTaskIdStr)) {
            return new ProcessResult(false, "instanceParams 为空，缺少消息任务ID");
        }
        long msgTaskId;
        try {
            msgTaskId = Long.parseLong(msgTaskIdStr.trim());
        } catch (NumberFormatException e) {
            return new ProcessResult(false, "消息任务ID不合法: " + msgTaskIdStr);
        }

        // 先查持久化成功状态：占位 1 小时 TTL 过期后重投时，避免已成功任务被重复发送
        if (msgTaskContext.isSuccess(msgTaskId)) {
            return new ProcessResult(true, "消息任务已成功，跳过重复触发");
        }

        // SETNX 占位：重投的双触发只有一个能进入发送流程
        if (!msgTaskSendGuard.tryAcquire(msgTaskId)) {
            if (msgTaskContext.isSuccess(msgTaskId)) {
                return new ProcessResult(true, "消息任务已成功，跳过重复触发");
            }
            log.warn("[MsgTaskSend] 消息任务[{}]已在发送流程中，本次触发跳过", msgTaskId);
            return new ProcessResult(true, "消息任务已在发送流程中，跳过重复触发");
        }

        MsgTaskSendResult result;
        try {
            result = msgTaskContext.execSend(msgTaskId);
        } catch (ArgumentException e) {
            // execSend 事务外的前置校验失败（任务/模板/接口配置缺失）：释放占位并以失败结果返回
            msgTaskSendGuard.release(msgTaskId);
            log.warn("[MsgTaskSend] 消息任务配置错误, msgTaskId={}", msgTaskId, e);
            return new ProcessResult(false, "消息任务存在不可重试的配置错误: " + msgTaskId);
        } catch (RuntimeException e) {
            // 释放占位，允许通过 PowerJob 重试 instance 重新发送
            msgTaskSendGuard.release(msgTaskId);
            log.error("[MsgTaskSend] 定时消息发送失败, msgTaskId={}", msgTaskId, e);
            throw e;
        }
        if (result == MsgTaskSendResult.RETRYABLE_ERROR) {
            // 释放占位并以失败结果返回（不抛异常），保证 execSend 内部已提交的 FAIL 状态与接口日志不被回滚
            msgTaskSendGuard.release(msgTaskId);
            return new ProcessResult(false, "消息发送存在可重试异常: " + msgTaskId);
        }
        // BUSINESS_FAIL / NON_RETRYABLE_ERROR：失败即释放，以成功结果返回避免 PowerJob 自动重试
        if (result == MsgTaskSendResult.BUSINESS_FAIL || result == MsgTaskSendResult.NON_RETRYABLE_ERROR) {
            msgTaskSendGuard.release(msgTaskId);
        }
        return new ProcessResult(true, "定时消息发送完成: " + msgTaskId);
    }
}
