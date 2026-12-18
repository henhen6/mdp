package top.mddata.gateway.sop.event;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import top.mddata.base.event.api.MdpEventListener;
import top.mddata.base.util.ContextUtil;
import top.mddata.open.entity.admin.ApiCallLog;
import top.mddata.open.event.OpenEventTypes;
import top.mddata.open.mapper.admin.ApiCallLogMapper;

/**
 * 调用日志事件监听：经统一事件运输异步落库，
 * 失败不再就地吞掉，异常向上抛给统一分发器记录并执行本地重试。
 *
 * @author henhen
 * @since 2026/1/12 23:29
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CallLogListener {
    private final ApiCallLogMapper apiCallLogMapper;

    /**
     * 调用日志落库
     *
     * @param source 调用日志载荷
     */
    @MdpEventListener(
            eventType = OpenEventTypes.API_CALL_LOG_RECORDED,
            version = 1,
            payloadType = ApiCallLog.class,
            group = "open.api-call-log",
            executor = "apiCallLogExecutor")
    public void saveApiCallLog(ApiCallLog source) {
        String publishThread = MDC.get("publishThread");
        String currentThread = Thread.currentThread().getName();
        log.info("[事件消费] eventId={}，callLogId={}，currentThread={}，publishThread={}，"
                        + "sameThread={}，traceId={}，userId={}，contextKeys={}",
                MDC.get("eventId"), source.getId(), currentThread, publishThread,
                currentThread.equals(publishThread), MDC.get("trace"), ContextUtil.getUserId(),
                ContextUtil.getLocalMap().keySet());
        apiCallLogMapper.insert(source);
    }
}
