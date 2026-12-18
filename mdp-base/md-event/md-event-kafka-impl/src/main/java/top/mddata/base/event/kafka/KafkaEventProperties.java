package top.mddata.base.event.kafka;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * mdp.event.kafka 配置：统一事件 Topic 与同步发送等待时长。
 *
 * <p>Broker 地址、凭证等连接参数不在此声明，全部复用 Spring Boot 的
 * {@code spring.kafka.*} 配置，避免出现两套数据源与硬编码地址。</p>
 */
@Data
@ConfigurationProperties(prefix = "mdp.event.kafka")
public class KafkaEventProperties {

    /** 所有事件信封统一投递的 Topic，消费端按 eventType/version 自行过滤。 */
    private String topic = "mdp-events";

    /** 发送后同步等待 Broker 应答的最长时间，超时后按发送失败处理。 */
    private Duration sendTimeout = Duration.ofSeconds(10);
}
