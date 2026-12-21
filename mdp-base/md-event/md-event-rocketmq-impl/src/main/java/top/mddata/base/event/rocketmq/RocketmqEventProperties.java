package top.mddata.base.event.rocketmq;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * mdp.event.rocketmq 配置：NameServer 地址、统一事件 Topic 与生产者参数。
 *
 * <p>name-server 只从 {@code mdp.event.rocketmq.name-server} 获取且无默认值：
 * 缺失时运输在建立任何客户端连接前 fail fast，禁止在代码中硬编码 NameServer
 * 地址。Broker AK/SK 通过 {@code access-key}/{@code secret-key} 注入，
 * 运输实现据此创建 ACL 签名钩子；secretKey 不参与 toString，避免误打印。</p>
 */
@Data
@ConfigurationProperties(prefix = "mdp.event.rocketmq")
public class RocketmqEventProperties {

    /** NameServer 地址，唯一连接配置来源，无默认值，缺失时启动/发送前 fail fast。 */
    private String nameServer;

    /** ACL AccessKey，与 secretKey 必须同时配置或同时留空。 */
    private String accessKey;

    /** ACL SecretKey，与 accessKey 必须同时配置或同时留空；禁止输出到日志。 */
    @ToString.Exclude
    private String secretKey;

    /** 所有事件信封统一投递的 Topic，消费端按 eventType/version 自行过滤。 */
    private String topic = "mdp-events";

    /** 共享生产者组名称。 */
    private String producerGroup = "mdp-event-producer";

    /** 发送后同步等待 Broker 应答的最长时间，超时后按发送失败处理。 */
    private Duration sendTimeout = Duration.ofSeconds(10);
}
