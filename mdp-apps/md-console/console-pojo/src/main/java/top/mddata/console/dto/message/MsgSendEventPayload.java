package top.mddata.console.dto.message;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 消息发送事件载荷：只携带消息任务ID，消费端按任务ID自行加载数据，
 * 保证载荷可跨进程序列化（与旧 MsgSendEventDto 解耦）。
 *
 * @author henhen
 * @since 2026/12/15
 */
@Data
@Accessors(chain = true)
public class MsgSendEventPayload implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long msgTaskId;
}
