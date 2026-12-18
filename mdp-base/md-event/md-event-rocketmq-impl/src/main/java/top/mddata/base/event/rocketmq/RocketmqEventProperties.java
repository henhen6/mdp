package top.mddata.base.event.rocketmq;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * mdp.event.rocketmq 配置：NameServer 地址、统一事件 Topic 与生产者参数。
 *
 * <p>name-server 只从 {@code mdp.event.rocketmq.name-server} 获取且无默认值：
 * 缺失时运输在建立任何客户端连接前 fail fast，禁止在代码中硬编码 NameServer
 * 地址或凭证；Broker 的 AK/SK 如环境要求，也应通过环境变量/配置中心注入后
 * 在运输实现内传递，本类不提供明文凭证字段。</p>
 */
@Data
@ConfigurationProperties(prefix = "mdp.event.rocketmq")
public class RocketmqEventProperties {

    /** NameServer 地址，唯一连接配置来源，无默认值，缺失时启动/发送前 fail fast。 */
    private String nameServer;

    /** 所有事件信封统一投递的 Topic，消费端按 eventType/version 自行过滤。 */
    private String topic = "mdp-events";

    /** 共享生产者组名称。 */
    private String producerGroup = "mdp-event-producer";

    /** 发送后同步等待 Broker 应答的最长时间，超时后按发送失败处理。 */
    private Duration sendTimeout = Duration.ofSeconds(10);
}
