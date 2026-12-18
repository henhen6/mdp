package top.mddata.base.event.core.envelope;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class EventSerializerTest {

    private final EventSerializer serializer = new EventSerializer();

    @Test
    void envelopeShouldRoundTripTimeEnumAndPayload() {
        EventEnvelope envelope = new EventEnvelope(
                "event-1", "workbench.login.recorded", 1, "workbench",
                "1001", Instant.parse("2026-12-13T02:00:00Z"),
                Map.of("trace", "trace-1"),
                serializer.valueToTree(new Payload(Status.SUCCESS)));

        EventEnvelope decoded = serializer.deserialize(serializer.serialize(envelope));
        Payload payload = serializer.convertPayload(decoded, Payload.class);

        assertThat(decoded.eventId()).isEqualTo("event-1");
        assertThat(decoded.occurredAt()).isEqualTo(envelope.occurredAt());
        assertThat(decoded.context()).containsEntry("trace", "trace-1");
        assertThat(payload.status()).isEqualTo(Status.SUCCESS);
    }

    @Test
    void convertPayloadFailureShouldNotLeakPayloadValueOrRetainCause() {
        JsonNode rawPayload = serializer.valueToTree(Map.of("status", "super-secret-token"));
        EventEnvelope envelope = new EventEnvelope(
                "event-2", "workbench.login.recorded", 1, "workbench",
                "1001", Instant.parse("2026-12-13T02:00:00Z"),
                Map.of(), rawPayload);

        EventSerializationException exception = catchThrowableOfType(
                () -> serializer.convertPayload(envelope, Payload.class),
                EventSerializationException.class);

        assertThat(exception.getMessage()).doesNotContain("super-secret-token");
        assertThat(exception.getCause()).isNull();
    }

    @Test
    void deserializeInvalidJsonShouldNotRetainCause() {
        EventSerializationException exception = catchThrowableOfType(
                () -> serializer.deserialize("not-json".getBytes(StandardCharsets.UTF_8)),
                EventSerializationException.class);

        assertThat(exception.getCause()).isNull();
    }

    @Test
    void valueToTreeFailureShouldNotLeakValueOrRetainCause() {
        EventSerializationException exception = catchThrowableOfType(
                () -> serializer.valueToTree(new SelfReference()),
                EventSerializationException.class);

        assertThat(exception.getCause()).isNull();
    }

    record Payload(Status status) {
    }

    enum Status {
        SUCCESS, FAIL
    }

    /** 直接自引用会触发 Jackson 循环引用错误，用于模拟载荷转换失败。 */
    static class SelfReference {
        public SelfReference self = this;
    }
}
