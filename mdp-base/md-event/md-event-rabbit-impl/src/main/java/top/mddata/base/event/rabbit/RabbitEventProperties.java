package top.mddata.base.event.rabbit;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * mdp.event.rabbit 配置：统一事件交换器与死信交换器名称。
 *
 * <p>Broker 地址、端口、账号、vhost 等连接参数不在此声明，全部复用 Spring Boot 的
 * {@code spring.rabbitmq.*} 配置，由 RabbitAutoConfiguration 构建连接工厂，
 * 避免出现两套数据源与硬编码地址/凭证。</p>
 *
 * <p>队列命名固定为 {@code mdp.event.queue.{group}}，死信队列固定追加 {@code .dlq}，
 * 不提供配置项：命名规则属于运输实现的契约，放开只会增加跨环境排障成本。</p>
 */
@Data
@ConfigurationProperties(prefix = "mdp.event.rabbit")
public class RabbitEventProperties {

    /** 所有事件信封统一投递的 Topic 交换器，binding routing key 取 eventType。 */
    private String exchange = "mdp.events";

    /** 死信交换器：主队列消息重试耗尽被拒绝后，按队列名 routing key 路由到对应 DLQ。 */
    private String deadLetterExchange = "mdp.events.dlx";
}
