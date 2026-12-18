package top.mddata.base.log.event;


import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import top.mddata.base.constant.BaseEventTypes;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.model.log.OptLogDTO;
import top.mddata.base.util.ContextUtil;
import top.mddata.base.util.LogSuppressUtil;

import java.util.function.Consumer;


/**
 * 监听操作日志事件，线程模型与上下文恢复由统一事件运输的核心分发器接管
 *
 * @author henhen6
 * @date 2019-07-01 15:13
 */
@Slf4j
@AllArgsConstructor
public class SysLogListener {

    private final Consumer<OptLogDTO> consumer;

    @MdpEventListener(
            eventType = BaseEventTypes.SYS_LOG_RECORDED,
            version = 1,
            payloadType = OptLogDTO.class,
            group = "base.sys-request-log-${mdp.log.type:LOGGER}")
    public void saveSysLog(OptLogDTO sysLog) {
        String publishThread = MDC.get("publishThread");
        String currentThread = Thread.currentThread().getName();
        log.info("[事件消费] eventId={}，logType={}，currentThread={}，publishThread={}，"
                        + "sameThread={}，traceId={}，userId={}，contextKeys={}",
                MDC.get("eventId"), sysLog.getLogType(), currentThread, publishThread,
                currentThread.equals(publishThread), MDC.get("trace"), ContextUtil.getUserId(),
                ContextUtil.getLocalMap().keySet());
        // 日志落库链路本体会被方法切面/SQL审计再次拦截输出，整段抑制其日志（仅过滤输出，入库不受影响）
        LogSuppressUtil.suppress();
        try {
            consumer.accept(sysLog);
        } finally {
            LogSuppressUtil.release();
        }
    }

}
