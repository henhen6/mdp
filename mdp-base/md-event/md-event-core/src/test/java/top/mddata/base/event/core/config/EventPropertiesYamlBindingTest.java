package top.mddata.base.event.core.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 application.yml 形态下 mdp.event.consumer.groups.&lt;group&gt; 的绑定。
 *
 * <p>既定消费组名都含点号（如 console.msg-send），YAML 中必须给 key 加方括号：
 * {@code "[console.msg-send]": }；裸写 {@code console.msg-send: } 扁平化后与嵌套
 * 属性无法区分，绑定不到 Map，本类用测试固化该限制。</p>
 */
class EventPropertiesYamlBindingTest {

    @Test
    void bracketKeyShouldBindDottedGroupName() throws Exception {
        String yaml = """
                mdp:
                  event:
                    transport: rabbit
                    consumer:
                      groups:
                        "[console.msg-send]":
                          enabled: false
                          max-attempts: 5
                          max-backoff: 1m
                          concurrency: 4
                """;
        EventProperties properties = bindYaml(yaml);

        EventProperties.Consumer configured = properties.consumer("console.msg-send");
        assertThat(properties.getTransport()).isEqualTo("rabbit");
        assertThat(configured.isEnabled()).isFalse();
        assertThat(configured.getMaxAttempts()).isEqualTo(5);
        assertThat(configured.getMaxBackoff()).isEqualTo(Duration.ofMinutes(1));
        assertThat(configured.getConcurrency()).isEqualTo(4);
        // 未覆盖参数与未配置消费组保持默认值
        assertThat(configured.getInitialBackoff()).isEqualTo(Duration.ofSeconds(1));
        assertThat(configured.getMultiplier()).isEqualTo(2.0);
        assertThat(configured.isDeadLetter()).isTrue();
        assertThat(properties.consumer("other-group").isEnabled()).isTrue();
        assertThat(properties.consumer("other-group").getMaxAttempts()).isEqualTo(3);
    }

    @Test
    void plainNestedKeyShouldBindSimpleName() throws Exception {
        String yaml = """
                mdp:
                  event:
                    consumer:
                      groups:
                        demo-group:
                          enabled: false
                          max-attempts: 8
                """;
        EventProperties properties = bindYaml(yaml);

        assertThat(properties.getConsumer().getGroups()).containsOnlyKeys("demo-group");
        assertThat(properties.consumer("demo-group").isEnabled()).isFalse();
        assertThat(properties.consumer("demo-group").getMaxAttempts()).isEqualTo(8);
    }

    @Test
    void plainDottedKeyShouldNotBindDottedGroupName() throws Exception {
        // 不带方括号的点号 key 扁平化后无法与嵌套属性区分，固化该限制以防配置静默失效。
        String yaml = """
                mdp:
                  event:
                    consumer:
                      groups:
                        console.msg-send:
                          enabled: false
                          max-attempts: 5
                """;
        EventProperties properties = bindYaml(yaml);

        assertThat(properties.getConsumer().getGroups())
                .doesNotContainKey("console.msg-send");
        assertThat(properties.consumer("console.msg-send").isEnabled()).isTrue();
        assertThat(properties.consumer("console.msg-send").getMaxAttempts()).isEqualTo(3);
    }

    private EventProperties bindYaml(String yaml) throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(
                "event-props",
                new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)));
        return new Binder(ConfigurationPropertySources.from(sources.get(0)))
                .bindOrCreate("mdp.event", EventProperties.class);
    }
}
