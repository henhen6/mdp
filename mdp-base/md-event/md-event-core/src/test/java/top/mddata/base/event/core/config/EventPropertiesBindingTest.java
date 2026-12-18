package top.mddata.base.event.core.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 properties 键值形态（application.properties、命令行 -D 参数）下
 * mdp.event.consumer.groups.&lt;group&gt; 的绑定。
 *
 * <p>消费组名 {@code console.msg-send} 含点号，必须用方括号界定 Map key：
 * {@code mdp.event.consumer.groups[console.msg-send].enabled=false}；
 * 裸点分写法会被当成嵌套属性，绑定不到 Map，本类用测试固化该限制。
 * YAML 形态见 {@link EventPropertiesYamlBindingTest}。</p>
 */
class EventPropertiesBindingTest {

    @Test
    void bracketNotationShouldBindDottedGroupName() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "mdp.event.consumer.groups[console.msg-send].enabled", "false",
                "mdp.event.consumer.groups[console.msg-send].max-attempts", "6",
                "mdp.event.consumer.groups[console.msg-send].max-backoff", "PT2M",
                "mdp.event.transport", "rabbit"));

        EventProperties properties = new Binder(source)
                .bindOrCreate("mdp.event", EventProperties.class);

        EventProperties.Consumer configured = properties.consumer("console.msg-send");
        assertThat(properties.getTransport()).isEqualTo("rabbit");
        assertThat(configured.isEnabled()).isFalse();
        assertThat(configured.getMaxAttempts()).isEqualTo(6);
        assertThat(configured.getMaxBackoff()).isEqualTo(Duration.ofMinutes(2));
        // 未覆盖参数保持默认
        assertThat(configured.getConcurrency()).isEqualTo(1);
        assertThat(configured.isDeadLetter()).isTrue();
        assertThat(properties.getConsumer().getGroups()).containsOnlyKeys("console.msg-send");
        // 未配置的消费组回退默认值
        assertThat(properties.consumer("other-group").isEnabled()).isTrue();
    }

    @Test
    void plainDottedNotationShouldNotBindDottedGroupName() {
        // 裸点分会被解析为嵌套属性，组名被截断为 console 且 Consumer 无 msg-send 属性，
        // 配置静默不生效；固化 Spring Boot 该限制以防误用。
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "mdp.event.consumer.groups.console.msg-send.enabled", "false",
                "mdp.event.consumer.groups.console.msg-send.max-attempts", "6"));

        EventProperties properties = new Binder(source)
                .bindOrCreate("mdp.event", EventProperties.class);

        assertThat(properties.getConsumer().getGroups()).doesNotContainKey("console.msg-send");
        assertThat(properties.consumer("console.msg-send").isEnabled()).isTrue();
        assertThat(properties.consumer("console.msg-send").getMaxAttempts()).isEqualTo(3);
    }
}
