package top.mddata.base.event.api;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class EventApiContractTest {

    @Test
    void eventAnnotationsShouldExposeStableContract() throws Exception {
        Method listener = ExampleListener.class.getMethod("handle", String.class);

        MdpEventDefinition event = ExampleEvent.class.getAnnotation(MdpEventDefinition.class);
        MdpEventListener subscription = listener.getAnnotation(MdpEventListener.class);

        assertThat(event.type()).isEqualTo("example.changed");
        assertThat(event.version()).isEqualTo(1);
        assertThat(event.phase()).isEqualTo(PublishPhase.AFTER_COMMIT_REQUIRED);
        assertThat(subscription.group()).isEqualTo("example-group");
        assertThat(subscription.payloadType()).isEqualTo(String.class);
        assertThat(PublishPhase.values()).hasSize(3);
    }

    @Test
    void eventPublisherShouldExposeTwoPublishOverloads() throws Exception {
        Method single = EventPublisher.class.getMethod("publish", MdpEvent.class);
        Method withPhase = EventPublisher.class.getMethod(
                "publish", MdpEvent.class, PublishPhase.class);

        assertThat(single.getReturnType()).isEqualTo(void.class);
        assertThat(withPhase.getReturnType()).isEqualTo(void.class);
    }

    @Test
    void nonRetryableExceptionShouldExposePublicConstructors() throws Exception {
        Constructor<NonRetryableEventException> messageCtor =
                NonRetryableEventException.class.getConstructor(String.class);
        Constructor<NonRetryableEventException> causeCtor =
                NonRetryableEventException.class.getConstructor(String.class, Throwable.class);

        assertThat(messageCtor.newInstance("failed").getMessage()).isEqualTo("failed");
        Throwable cause = new IllegalStateException("root");
        NonRetryableEventException exception = causeCtor.newInstance("failed", cause);
        assertThat(exception.getMessage()).isEqualTo("failed");
        assertThat(exception.getCause()).isSameAs(cause);
    }

    @Test
    void eventDefaultsShouldMatchStableContract() throws Exception {
        assertThat(new ExampleEvent().getAggregateId()).isNull();
        assertThat(MdpEventDefinition.class.getMethod("version").getDefaultValue()).isEqualTo(1);
        assertThat(MdpEventDefinition.class.getMethod("phase").getDefaultValue())
                .isEqualTo(PublishPhase.IMMEDIATE);
        assertThat(MdpEventListener.class.getMethod("version").getDefaultValue()).isEqualTo(1);
        assertThat(MdpEventListener.class.getMethod("executor").getDefaultValue()).isEqualTo("");
    }

    @MdpEventDefinition(type = "example.changed", version = 1,
            phase = PublishPhase.AFTER_COMMIT_REQUIRED)
    static class ExampleEvent implements MdpEvent<String> {
        @Override
        public String getPayload() {
            return "value";
        }
    }

    static class ExampleListener {
        @MdpEventListener(eventType = "example.changed", version = 1,
                payloadType = String.class, group = "example-group")
        public void handle(String payload) {
        }
    }
}
