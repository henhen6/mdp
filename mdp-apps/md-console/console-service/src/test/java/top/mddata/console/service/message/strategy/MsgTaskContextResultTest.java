package top.mddata.console.service.message.strategy;

import cn.hutool.extra.spring.SpringUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import top.mddata.console.dto.message.InterfaceConfigJsonDto;
import top.mddata.console.entity.message.InterfaceConfig;
import top.mddata.console.entity.message.InterfaceStat;
import top.mddata.console.entity.message.MsgTask;
import top.mddata.console.entity.message.MsgTemplate;
import top.mddata.console.enumeration.message.MsgTaskStatusEnum;
import top.mddata.console.service.message.InterfaceConfigService;
import top.mddata.console.service.message.InterfaceLogService;
import top.mddata.console.service.message.InterfaceStatService;
import top.mddata.console.service.message.MsgTaskRecipientService;
import top.mddata.console.service.message.MsgTaskService;
import top.mddata.console.service.message.MsgTemplateService;
import top.mddata.console.service.message.strategy.dto.MsgResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MsgTaskContext#execSend(Long)} 发送结果分类单元测试：
 * 成功/BUSINESS_FAIL/RETRYABLE_ERROR/NON_RETRYABLE_ERROR 四态及 {@link MsgTaskContext#isSuccess(Long)}。
 * 策略执行模式走实现类分支，通过 mockStatic(SpringUtil) 提供策略 Bean。
 */
class MsgTaskContextResultTest {

    private static final Long TASK_ID = 9L;
    private static final Long CONFIG_ID = 5L;

    private final MsgTaskService msgTaskService = mock(MsgTaskService.class);
    private final MsgTaskRecipientService msgTaskRecipientService = mock(MsgTaskRecipientService.class);
    private final MsgTemplateService msgTemplateService = mock(MsgTemplateService.class);
    private final InterfaceConfigService interfaceConfigService = mock(InterfaceConfigService.class);
    private final InterfaceStatService interfaceStatService = mock(InterfaceStatService.class);
    private final InterfaceLogService interfaceLogService = mock(InterfaceLogService.class);

    private final MsgTaskContext context = new MsgTaskContext(
            msgTaskService, msgTaskRecipientService, msgTemplateService,
            interfaceConfigService, interfaceStatService, interfaceLogService);

    private final MsgTaskStrategy strategy = mock(MsgTaskStrategy.class);

    @BeforeEach
    void setUp() {
        MsgTask task = mock(MsgTask.class);
        when(task.getId()).thenReturn(TASK_ID);
        when(task.getTemplateId()).thenReturn(CONFIG_ID);
        when(task.getParam()).thenReturn("{}");
        when(msgTaskService.getById(TASK_ID)).thenReturn(task);

        MsgTemplate template = mock(MsgTemplate.class);
        when(template.getInterfaceConfigId()).thenReturn(CONFIG_ID);
        when(template.getKey()).thenReturn("notice");
        when(template.getName()).thenReturn("站内信模板");
        when(msgTemplateService.getById(CONFIG_ID)).thenReturn(template);

        InterfaceConfig config = mock(InterfaceConfig.class);
        when(config.getId()).thenReturn(CONFIG_ID);
        when(config.getName()).thenReturn("站内信接口");
        when(config.getExecMode()).thenReturn(1);
        when(config.getImplClass()).thenReturn("testMsgStrategy");
        when(config.getConfigJson()).thenReturn(List.<InterfaceConfigJsonDto>of());
        when(interfaceConfigService.getById(CONFIG_ID)).thenReturn(config);

        when(msgTaskRecipientService.listByMsgTaskId(TASK_ID)).thenReturn(List.of());

        InterfaceStat stat = new InterfaceStat();
        stat.setId(CONFIG_ID);
        stat.setName("站内信接口");
        when(interfaceStatService.getById(CONFIG_ID)).thenReturn(stat);
    }

    private MsgTaskSendResult execSendWithStrategy() {
        try (MockedStatic<SpringUtil> springUtilMock = Mockito.mockStatic(SpringUtil.class)) {
            springUtilMock.when(() -> SpringUtil.getBean("testMsgStrategy", MsgTaskStrategy.class))
                    .thenReturn(strategy);
            return context.execSend(TASK_ID);
        }
    }

    @Test
    void 策略成功且任务更新为SUCCESS时返回SUCCESS() throws Exception {
        when(strategy.exec(any())).thenReturn(MsgResult.builder().title("t").content("c").build());
        when(strategy.isSuccess(any())).thenReturn(true);

        MsgTaskSendResult result = execSendWithStrategy();

        assertThat(result).isEqualTo(MsgTaskSendResult.SUCCESS);
        ArgumentCaptor<MsgTask> captor = ArgumentCaptor.forClass(MsgTask.class);
        verify(msgTaskService).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(MsgTaskStatusEnum.SUCCESS.getCode());
        verify(interfaceLogService).save(any());
    }

    @Test
    void 策略isSuccess为false时返回BUSINESS_FAIL() throws Exception {
        when(strategy.exec(any())).thenReturn(MsgResult.builder().title("t").content("c").build());
        when(strategy.isSuccess(any())).thenReturn(false);

        MsgTaskSendResult result = execSendWithStrategy();

        assertThat(result).isEqualTo(MsgTaskSendResult.BUSINESS_FAIL);
        ArgumentCaptor<MsgTask> captor = ArgumentCaptor.forClass(MsgTask.class);
        verify(msgTaskService).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(MsgTaskStatusEnum.FAIL.getCode());
        verify(interfaceStatService).incrFailCount(CONFIG_ID);
    }

    @Test
    void 策略抛异常时不向外抛出且返回RETRYABLE_ERROR() throws Exception {
        when(strategy.exec(any())).thenThrow(new RuntimeException("接口超时"));

        MsgTaskSendResult result = execSendWithStrategy();

        // 异常已在事务方法内消化：FAIL 状态与接口日志仍需落库，任务可重试
        assertThat(result).isEqualTo(MsgTaskSendResult.RETRYABLE_ERROR);
        ArgumentCaptor<MsgTask> captor = ArgumentCaptor.forClass(MsgTask.class);
        verify(msgTaskService).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(MsgTaskStatusEnum.FAIL.getCode());
        verify(interfaceLogService).save(any());
        verify(interfaceStatService).incrFailCount(CONFIG_ID);
    }

    @Test
    void try内配置ArgumentException时返回NON_RETRYABLE_ERROR() {
        // 不 stub SpringUtil.getBean，返回 null 触发 try 内 ArgumentAssert.notNull 抛 ArgumentException
        MsgTaskSendResult result;
        try (MockedStatic<SpringUtil> springUtilMock = Mockito.mockStatic(SpringUtil.class)) {
            result = context.execSend(TASK_ID);
        }

        assertThat(result).isEqualTo(MsgTaskSendResult.NON_RETRYABLE_ERROR);
        ArgumentCaptor<MsgTask> captor = ArgumentCaptor.forClass(MsgTask.class);
        verify(msgTaskService).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(MsgTaskStatusEnum.FAIL.getCode());
        verify(interfaceLogService).save(any());
    }

    @Test
    void isSuccess在任务为SUCCESS状态时返回true() {
        MsgTask task = mock(MsgTask.class);
        when(task.getStatus()).thenReturn(MsgTaskStatusEnum.SUCCESS.getCode());
        when(msgTaskService.getById(TASK_ID)).thenReturn(task);

        assertThat(context.isSuccess(TASK_ID)).isTrue();
    }

    @Test
    void isSuccess在任务非SUCCESS状态或不存在时返回false() {
        MsgTask task = mock(MsgTask.class);
        when(task.getStatus()).thenReturn(MsgTaskStatusEnum.FAIL.getCode());
        when(msgTaskService.getById(TASK_ID)).thenReturn(task);

        assertThat(context.isSuccess(TASK_ID)).isFalse();

        when(msgTaskService.getById(TASK_ID)).thenReturn(null);
        assertThat(context.isSuccess(TASK_ID)).isFalse();
        verify(msgTaskService, Mockito.times(2)).getById(TASK_ID);
        verify(interfaceLogService, never()).save(any());
        verify(interfaceStatService, never()).incrSuccessCount(anyLong());
    }
}
