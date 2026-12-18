package top.mddata.console.service.message.strategy;

import cn.hutool.core.exceptions.ExceptionUtil;
import cn.hutool.extra.spring.SpringUtil;
import com.alibaba.fastjson2.JSON;
import com.mybatisflex.core.util.UpdateEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import top.mddata.base.exception.ArgumentException;
import top.mddata.base.utils.ArgumentAssert;
import top.mddata.console.dto.message.InterfaceConfigJsonDto;
import top.mddata.console.entity.message.InterfaceConfig;
import top.mddata.console.entity.message.InterfaceLog;
import top.mddata.console.entity.message.InterfaceStat;
import top.mddata.console.entity.message.MsgTask;
import top.mddata.console.entity.message.MsgTaskRecipient;
import top.mddata.console.entity.message.MsgTemplate;
import top.mddata.console.enumeration.message.InterfaceExecModeEnum;
import top.mddata.console.enumeration.message.MsgInterfaceLogStatusEnum;
import top.mddata.console.enumeration.message.MsgTaskStatusEnum;
import top.mddata.console.service.message.InterfaceConfigService;
import top.mddata.console.service.message.InterfaceLogService;
import top.mddata.console.service.message.InterfaceStatService;
import top.mddata.console.service.message.MsgTaskRecipientService;
import top.mddata.console.service.message.MsgTaskService;
import top.mddata.console.service.message.MsgTemplateService;
import top.mddata.console.service.message.glue.GlueFactory;
import top.mddata.console.service.message.strategy.dto.MsgResult;
import top.mddata.console.service.message.strategy.dto.MsgTaskParam;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息任务执行策略上下文
 *
 * @author henhen
 * @since 2025/12/21 23:11
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class MsgTaskContext {
    private final MsgTaskService msgTaskService;
    private final MsgTaskRecipientService msgTaskRecipientService;
    private final MsgTemplateService msgTemplateService;
    private final InterfaceConfigService interfaceConfigService;
    private final InterfaceStatService interfaceStatService;
    private final InterfaceLogService interfaceLogService;

    /**
     * 任务是否已发送成功，事件防重与 worker 跳过逻辑共用
     * @param msgTaskId 消息任务ID
     * @return true 表示任务状态为 SUCCESS
     */
    public boolean isSuccess(Long msgTaskId) {
        MsgTask task = msgTaskService.getById(msgTaskId);
        return task != null && MsgTaskStatusEnum.SUCCESS.getCode().equals(task.getStatus());
    }

    /**
     * 根据消息任务发送消息：异常不向外抛出（避免事务回滚丢失 FAIL 状态与接口日志），
     * 以结果分类交由调用方决定是否重试
     * @param msgTaskId 消息任务ID
     * @return 发送结果分类
     */
    @Transactional(rollbackFor = Exception.class)
    public MsgTaskSendResult execSend(Long msgTaskId) {
        MsgTask msgTask = msgTaskService.getById(msgTaskId);
        ArgumentAssert.notNull(msgTask, "消息任务不存在");

        MsgTemplate msgTemplate = msgTemplateService.getById(msgTask.getTemplateId());
        ArgumentAssert.notNull(msgTemplate, "请配置消息模板");

        InterfaceConfig interfaceConfig = interfaceConfigService.getById(msgTemplate.getInterfaceConfigId());
        ArgumentAssert.notNull(interfaceConfig, "请配置消息模板【{}:{}】的接口", msgTemplate.getKey(), msgTemplate.getName());
        List<InterfaceConfigJsonDto> interfaceConfigList = interfaceConfig.getConfigJson();
        Map<String, String> propertyParam = new LinkedHashMap<>();
        interfaceConfigList.forEach(item -> propertyParam.put(item.getKey(), item.getValue()));

        // 任务接收人
        List<MsgTaskRecipient> msgTaskRecipientList = msgTaskRecipientService.listByMsgTaskId(msgTaskId);

        InterfaceStat interfaceStat = interfaceStatService.getById(interfaceConfig.getId());
        if (interfaceStat == null) {
            // 这里一般不会执行，因为：新增和删除 InterfaceConfig 时，会同时新增和删除 InterfaceStat
            interfaceStat = new InterfaceStat();
            interfaceStat.setId(interfaceConfig.getId());
            interfaceStat.setName(interfaceConfig.getName());
            interfaceStat.setFailCount(0);
            interfaceStat.setSuccessCount(0);
            interfaceStatService.save(interfaceStat);
        }

        InterfaceLog interfaceLog = new InterfaceLog();
        interfaceLog
                .setInterfaceStatId(interfaceStat.getId())
                .setMsgTaskId(msgTask.getId())
                .setStatus(MsgInterfaceLogStatusEnum.INIT.getCode())
                .setExecStartTime(LocalDateTime.now())
                .setParam(msgTask.getParam());

        MsgTaskParam msgTaskParam = MsgTaskParam.builder().msgTask(msgTask).msgTemplate(msgTemplate).interfaceConfig(interfaceConfig)
                .propertyParam(propertyParam).recipientList(msgTaskRecipientList)
                .build();

        MsgTask msgTaskUpdate = UpdateEntity.of(MsgTask.class, msgTaskId);
        try {

            MsgResult result;
            MsgTaskStrategy msgTaskStrategy;
            // TODO 扩展magic-api
            if (InterfaceExecModeEnum.IMPL_CLASS.eq(interfaceConfig.getExecMode())) {
                // 实现类
                String implClass = interfaceConfig.getImplClass();
                msgTaskStrategy = SpringUtil.getBean(implClass, MsgTaskStrategy.class);
                ArgumentAssert.notNull(msgTaskStrategy, "实现类[{}]不存在", implClass);
                result = msgTaskStrategy.exec(msgTaskParam);
            } else {
                /*
                 * 注意： 脚本中，不支持lombok注解
                 */
                msgTaskStrategy = GlueFactory.getInstance().loadNewInstance(interfaceConfig.getScript());
                ArgumentAssert.notNull(msgTaskStrategy, "实现类不存在");
                result = msgTaskStrategy.exec(msgTaskParam);
            }

            boolean success = msgTaskStrategy.isSuccess(result);
            if (success) {
                log.info("消息执行结果={}", JSON.toJSONString(result));
                interfaceLog.setStatus(MsgInterfaceLogStatusEnum.SUCCESS.getCode());
                msgTaskUpdate.setStatus(MsgTaskStatusEnum.SUCCESS.getCode());
                interfaceStatService.incrSuccessCount(interfaceStat.getId());
            } else {
                log.warn("消息执行结果={}", JSON.toJSONString(result));
                msgTaskUpdate.setStatus(MsgTaskStatusEnum.FAIL.getCode());
                interfaceLog.setStatus(MsgInterfaceLogStatusEnum.FAIL.getCode());
                interfaceStatService.incrFailCount(interfaceStat.getId());
            }

            interfaceLog.setResult(JSON.toJSONString(result));
            msgTaskUpdate.setRemarks(result.getRemarks());
            msgTaskUpdate.setTitle(result.getTitle());
            msgTaskUpdate.setContent(result.getContent());
            msgTaskUpdate.setSendTime(LocalDateTime.now());
            msgTaskService.updateById(msgTaskUpdate);
            return success ? MsgTaskSendResult.SUCCESS : MsgTaskSendResult.BUSINESS_FAIL;
        } catch (ArgumentException e) {
            // 永久性配置错误（如实现类缺失）：FAIL 状态与接口日志仍落库，但调用方不触发自动重试
            recordFailure(msgTaskUpdate, interfaceLog, interfaceStat, e);
            return MsgTaskSendResult.NON_RETRYABLE_ERROR;
        } catch (Exception e) {
            recordFailure(msgTaskUpdate, interfaceLog, interfaceStat, e);
            // 不重抛：吞掉本次异常换取 FAIL 状态与接口日志提交，调用方释放占位后可重试
            return MsgTaskSendResult.RETRYABLE_ERROR;
        } finally {
            interfaceLog.setExecEndTime(LocalDateTime.now());
            interfaceLogService.save(interfaceLog);
        }

    }

    /**
     * 记录失败结果：更新任务为 FAIL、接口日志标记失败并累计失败统计
     */
    private void recordFailure(MsgTask msgTaskUpdate, InterfaceLog interfaceLog,
                               InterfaceStat interfaceStat, Exception e) {
        msgTaskUpdate.setStatus(MsgTaskStatusEnum.FAIL.getCode());
        msgTaskService.updateById(msgTaskUpdate);

        log.error("执行发送消息失败", e);
        interfaceLog.setStatus(MsgInterfaceLogStatusEnum.FAIL.getCode());
        interfaceLog.setErrorMsg(ExceptionUtil.getRootCauseMessage(e));
        interfaceStatService.incrFailCount(interfaceStat.getId());
    }
}
