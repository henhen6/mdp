package top.mddata.base.event.core.transport;

import top.mddata.base.event.core.envelope.EventEnvelope;
import top.mddata.base.event.core.subscription.EventSubscription;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventTransportSelectorTest {

    @Test
    void emptyTransportsShouldFailWithModuleHint() {
        assertThatThrownBy(() -> EventTransportSelector.select(Collections.emptyList(), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("未找到事件运输实现，请在 Server POM 引入 md-event-spring-impl、"
                        + "md-event-kafka-impl、md-event-rabbit-impl 或 md-event-rocketmq-impl");
    }

    @Test
    void nullTransportsShouldFailWithSameHint() {
        assertThatThrownBy(() -> EventTransportSelector.select(null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未找到事件运输实现");
    }

    @Test
    void blankConfigWithSingleTransportShouldSelectIt() {
        RecordingTransport spring = new RecordingTransport("spring", false);

        assertThat(EventTransportSelector.select(List.of(spring), " ")).isSameAs(spring);
    }

    @Test
    void blankConfigWithMultipleTransportsShouldListAllTypesAndAskConfig() {
        RecordingTransport kafka = new RecordingTransport("kafka", true);
        RecordingTransport spring = new RecordingTransport("spring", false);

        assertThatThrownBy(() -> EventTransportSelector.select(List.of(kafka, spring), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kafka").hasMessageContaining("spring")
                .hasMessageContaining("mdp.event.transport");
    }

    @Test
    void configuredTypeShouldMatchIgnoringCaseAndBlank() {
        RecordingTransport kafka = new RecordingTransport("kafka", true);
        RecordingTransport spring = new RecordingTransport("spring", false);

        assertThat(EventTransportSelector.select(new ArrayList<>(List.of(kafka, spring)), " KAFKA "))
                .isSameAs(kafka);
    }

    @Test
    void duplicateTypesWithoutConfigShouldFailFast() {
        RecordingTransport first = new RecordingTransport("spring", false);
        RecordingTransport second = new RecordingTransport("spring", false);

        assertThatThrownBy(() -> EventTransportSelector.select(List.of(first, second), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("运输类型重复")
                .hasMessageContaining("type=spring");
    }

    @Test
    void duplicateTypesMatchedByConfigShouldFailFast() {
        RecordingTransport first = new RecordingTransport("spring", false);
        RecordingTransport second = new RecordingTransport("spring", false);

        assertThatThrownBy(() -> EventTransportSelector.select(List.of(first, second), "SPRING"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("运输类型重复")
                .hasMessageContaining("type=spring");
    }

    @Test
    void configuredTypeWithoutMatchShouldListExistingTransports() {
        RecordingTransport spring = new RecordingTransport("spring", false);

        assertThatThrownBy(() -> EventTransportSelector.select(List.of(spring), "rabbit"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mdp.event.transport=rabbit")
                .hasMessageContaining("spring");
    }

    static final class RecordingTransport implements EventTransport {

        private final String type;
        private final boolean remote;

        RecordingTransport(String type, boolean remote) {
            this.type = type;
            this.remote = remote;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public boolean remote() {
            return remote;
        }

        @Override
        public void send(EventEnvelope envelope) {
        }

        @Override
        public void start(EventSubscription subscription, EventHandler handler) {
        }
    }
}
