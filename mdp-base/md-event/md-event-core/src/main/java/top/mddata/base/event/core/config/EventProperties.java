package top.mddata.base.event.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * mdp.event 配置：运输方式、消费防重窗口和各消费组的消费参数。
 *
 * <p>消费组配置路径为 {@code mdp.event.consumer.groups.<group>.*}；
 * 未显式配置的消费组返回 {@link Consumer} 默认值，使运输实现无需判空。</p>
 */
@Data
@ConfigurationProperties(prefix = "mdp.event")
public class EventProperties {

    /** 运输实现标识：spring、kafka、rabbit、rocketmq；留空且仅一个实现时自动选择。 */
    private String transport;

    /** 消费幂等窗口配置，默认启用。 */
    private final Idempotency idempotency = new Idempotency();

    /** 按消费组定制的消费参数容器，绑定 mdp.event.consumer.groups。 */
    private final ConsumerGroups consumer = new ConsumerGroups();

    /**
     * 获取指定消费组的消费参数。
     *
     * @param group 消费组名称
     * @return 显式配置则返回配置项，否则返回一份默认参数
     */
    public Consumer consumer(String group) {
        Consumer configured = consumer.getGroups().get(group);
        return configured == null ? new Consumer() : configured;
    }

    /** consumer 节点，承载按消费组区分的参数表。 */
    @Data
    public static class ConsumerGroups {

        /** 按消费组定制参数，key 为消费组名称；配置路径 mdp.event.consumer.groups.&lt;group&gt;。 */
        private final Map<String, Consumer> groups = new HashMap<>();
    }

    /** Redis 消费防重窗口配置。 */
    @Data
    public static class Idempotency {

        /** 是否启用消费防重；MQ 运输启用但缺少 Redis 实现时必须在启动阶段失败。 */
        private boolean enabled = true;

        /** PROCESSING 占位租约，必须大于该消费组的最长执行时间。 */
        private Duration processingTtl = Duration.ofMinutes(5);

        /** SUCCESS 标记保留时长，过期后不再保证永久幂等。 */
        private Duration successTtl = Duration.ofDays(7);
    }

    /** 单个消费组的消费参数，由各运输适配器映射为 Broker 原生重试配置。 */
    @Data
    public static class Consumer {

        /** 是否启用该消费组的本地订阅，可按组关闭。 */
        private boolean enabled = true;

        /** 最大消费尝试次数，包含首次执行。 */
        private int maxAttempts = 3;

        /** 首次重试前的退避时间。 */
        private Duration initialBackoff = Duration.ofSeconds(1);

        /** 退避时间倍数。 */
        private double multiplier = 2.0;

        /** 退避时间上限，RabbitMQ 等带最大退避参数的运输使用。 */
        private Duration maxBackoff = Duration.ofSeconds(30);

        /** 消费并发度，映射为各运输的消费者数量。 */
        private int concurrency = 1;

        /** 重试耗尽后是否进入死信处理。 */
        private boolean deadLetter = true;
    }
}
