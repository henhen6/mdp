# 统一事件传输机制实施计划

> **面向执行代理：** 必须使用 `superpowers:subagent-driven-development`（推荐）或 `superpowers:executing-plans` 按任务逐项执行。步骤使用 `- [ ]` 复选框跟踪。

**目标：** 让业务模块只依赖统一事件 API，由 Server 启动模块选择 Spring、Kafka、RabbitMQ 或 RocketMQ 实现，并支持跨服务消费、事务后发布、重试和 Redis 防重。

**架构：** `md-event-api` 定义发布与订阅契约；`md-event-core` 负责信封、序列化、事务、上下文和分发；四种运输实现分别适配本地 Spring 与三种 MQ。业务事件载荷留在所属域的 pojo 或核心模块，Server POM 决定运行时实现。

**技术栈：** Java 17、Spring Boot 3.5.16、Spring Framework 6.2.19、Jackson、现有 `CacheOps`、Spring Kafka、Spring AMQP、RocketMQ Client 5.5.1、JUnit 5、Mockito、AssertJ。

## 全局约束

- 禁止任何 `git add`、`git commit`、`git push`；每个任务结束只检查工作区，不执行提交步骤。
- 禁止删除文件和目录；旧事件类与旧 DTO 保留，通过修改实现完成迁移。
- `md-event/pom.xml` 的 `<modules>` 按任务增量维护：每创建一个新模块，才将该模块加入列表；Task 1 只包含 `md-event-api`。
- 不读取 yml 中的中间件地址、账号或密码，不在 Java 代码中硬编码这些配置。
- 所有新增类、方法、字段和测试使用简体中文注释；注释解释业务原因或不明显的设计决策。
- 遵循 TDD：先写失败测试，运行确认失败，再写最小实现，最后运行通过。
- 使用构造器注入；已有手写构造器的类同步修改构造器和测试调用。
- 统一异常信息必须包含 `eventType`、`group`、`eventId` 或缺失依赖等具体上下文，但不得包含 payload、context、Token 或 `tokenInfo`。
- 不修改 `MsgAutoConfiguration` 的容器事件监听，不迁移开放平台三处 `TransactionSynchronization`。
- 不执行真实 Broker 集成验证时，只能声明 mock 与自动配置测试通过，不能声称真实 MQ 收发已验证。
- 代码完成后运行相关模块测试和 `mvn checkstyle:check`；构建命令可按失败信息补充 `-Dcheckstyle.skip=true` 进行编译定位，但最终仍需执行 checkstyle。

---

## 任务 1：建立 Maven 模块与纯 API

**文件：**

- 修改：`mdp-base/pom.xml`，在 `<modules>` 中加入 `md-event`
- 修改：`mdp-base/md-bom/pom.xml`，登记 7 个新模块
- 创建：`mdp-base/md-event/pom.xml`
- 创建：`mdp-base/md-event/md-event-api/pom.xml`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/EventPublisher.java`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/MdpEvent.java`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/MdpEventDefinition.java`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/MdpEventListener.java`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/PublishPhase.java`
- 创建：`mdp-base/md-event/md-event-api/src/main/java/top/mddata/base/event/api/NonRetryableEventException.java`
- 测试：`mdp-base/md-event/md-event-api/src/test/java/top/mddata/base/event/api/EventApiContractTest.java`

**接口：**

- 产出：`EventPublisher.publish(MdpEvent<?>)`、`EventPublisher.publish(MdpEvent<?>, PublishPhase)`
- 产出：`MdpEvent#getPayload()`、`MdpEvent#getAggregateId()`
- 产出：`@MdpEventDefinition(type, version, phase)`
- 产出：`@MdpEventListener(eventType, version, payloadType, group, executor)`

- [ ] **步骤 1：编写 API 契约测试**

```java
package top.mddata.base.event.api;

import org.junit.jupiter.api.Test;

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
```

- [ ] **步骤 2：运行测试并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-api -am test -Dtest=EventApiContractTest
```

预期：编译失败，提示 `md-event` 模块或事件 API 类型不存在。

- [ ] **步骤 3：创建 POM 与 API**

`md-event/pom.xml`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>top.mddata.base</groupId>
        <artifactId>mdp-base</artifactId>
        <version>${revision}</version>
        <relativePath>../pom.xml</relativePath>
    </parent>
    <artifactId>md-event</artifactId>
    <packaging>pom</packaging>
    <name>${project.artifactId}</name>
    <modules>
        <module>md-event-api</module>
    </modules>
</project>
```

`md-event-api/pom.xml` 只声明父模块和测试依赖；父 POM 已提供 JUnit/Mockito 所在的 Spring Boot 测试管理，测试依赖显式加入：

```xml
<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

`PublishPhase`：

```java
package top.mddata.base.event.api;

/**
 * 事件发布与当前事务的关系。
 */
public enum PublishPhase {
    IMMEDIATE,
    AFTER_COMMIT_OR_IMMEDIATE,
    AFTER_COMMIT_REQUIRED
}
```

`MdpEvent`：

```java
package top.mddata.base.event.api;

/**
 * 统一事件契约，payload 只包含可跨进程序列化的数据。
 */
public interface MdpEvent<T> {

    T getPayload();

    /** 聚合标识用于 Kafka 分区等需要按业务键保序的场景。 */
    default String getAggregateId() {
        return null;
    }
}
```

`MdpEventDefinition`：

```java
package top.mddata.base.event.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明事件类型、版本和默认事务阶段。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface MdpEventDefinition {

    String type();

    int version() default 1;

    PublishPhase phase() default PublishPhase.IMMEDIATE;
}
```

`MdpEventListener`：

```java
package top.mddata.base.event.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明消费契约；事务阶段只属于发布端，不能配置在此注解上。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface MdpEventListener {

    String eventType();

    int version() default 1;

    Class<?> payloadType();

    String group();

    /** 仅本地 Spring 运输使用的线程池名称，留空使用默认异步执行器。 */
    String executor() default "";
}
```

`EventPublisher`：

```java
package top.mddata.base.event.api;

/** 业务模块唯一的事件发布入口。 */
public interface EventPublisher {

    void publish(MdpEvent<?> event);

    void publish(MdpEvent<?> event, PublishPhase phaseOverride);
}
```

`NonRetryableEventException`：

```java
package top.mddata.base.event.api;

/** 明确的永久性消费失败，运输层不应再次重试同一消息。 */
public class NonRetryableEventException extends RuntimeException {

    public NonRetryableEventException(String message) {
        super(message);
    }

    public NonRetryableEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

在 `mdp-base/md-bom/pom.xml` 的 `<dependencyManagement><dependencies>` 中为下列 artifact 各加入一项，`groupId` 为 `top.mddata.base`，版本为 `${revision}`：

```text
md-event-api
md-event-core
md-event-spring-impl
md-event-kafka-impl
md-event-rabbit-impl
md-event-rocketmq-impl
md-event-idempotent-redis
```

在 `mdp-base/pom.xml` 的模块列表中加入 `<module>md-event</module>`。

- [ ] **步骤 4：运行测试并确认通过**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-api -am test -Dtest=EventApiContractTest
```

预期：`BUILD SUCCESS`，1 个测试通过。

- [ ] **步骤 5：检查变更但不提交**

运行 `git status --short`，确认只出现任务 1 的 POM 和 API 文件。不得执行 `git add` 或 `git commit`。

---

## 任务 2：实现统一信封与 JSON 序列化

**文件：**

- 创建：`mdp-base/md-event/md-event-core/pom.xml`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventEnvelope.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventSerializationException.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventSerializer.java`
- 测试：`mdp-base/md-event/md-event-core/src/test/java/top/mddata/base/event/core/EventSerializerTest.java`

**接口：**

- 产出：`EventEnvelope` 的 8 个字段：`eventId、eventType、version、source、aggregateId、occurredAt、context、payload`
- 产出：`EventSerializer#serialize(EventEnvelope)`、`#deserialize(byte[])`、`#convertPayload(EventEnvelope, Class<T>)`

- [ ] **步骤 1：编写失败测试**

```java
package top.mddata.base.event.core;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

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

    record Payload(Status status) {
    }

    enum Status {
        SUCCESS, FAIL
    }
}
```

删除测试中未使用的 `JsonNodeFactory` 导入后再运行，避免 checkstyle 报未使用导入。

- [ ] **步骤 2：运行测试并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-core -am test -Dtest=EventSerializerTest
```

预期：编译失败，提示 `EventEnvelope`、`EventSerializer` 不存在。

- [ ] **步骤 3：实现 POM 与序列化器**

`md-event-core/pom.xml` 依赖 `md-event-api`、`md-core`、`spring-boot-autoconfigure`、`jackson-databind`、`jackson-datatype-jsr310` 和 `spring-boot-starter-test`（test）。

`EventEnvelope` 使用 record：

```java
package top.mddata.base.event.core;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Map;

/** 跨进程传输的统一事件信封，payload 不携带 Java 类名。 */
public record EventEnvelope(
        String eventId,
        String eventType,
        int version,
        String source,
        String aggregateId,
        Instant occurredAt,
        Map<String, String> context,
        JsonNode payload) {
}
```

`EventSerializationException` 继承 `RuntimeException`，构造器接收明确的 `eventId/eventType` 与异常原因。

`EventSerializer` 的关键实现：

```java
private final ObjectMapper objectMapper = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

public JsonNode valueToTree(Object payload) {
    return objectMapper.valueToTree(payload);
}

public byte[] serialize(EventEnvelope envelope) {
    try {
        return objectMapper.writeValueAsBytes(envelope);
    } catch (JsonProcessingException e) {
        throw new EventSerializationException(
                "事件序列化失败，eventId=" + envelope.eventId()
                        + "，eventType=" + envelope.eventType(), e);
    }
}

public EventEnvelope deserialize(byte[] body) {
    try {
        return objectMapper.readValue(body, EventEnvelope.class);
    } catch (IOException e) {
        throw new EventSerializationException("事件信封反序列化失败", e);
    }
}

public <T> T convertPayload(EventEnvelope envelope, Class<T> payloadType) {
    try {
        return objectMapper.treeToValue(envelope.payload(), payloadType);
    } catch (JsonProcessingException e) {
        throw new EventSerializationException(
                "事件载荷反序列化失败，eventId=" + envelope.eventId()
                        + "，eventType=" + envelope.eventType()
                        + "，payloadType=" + payloadType.getName(), e);
    }
}
```

- [ ] **步骤 4：运行测试并确认通过**

运行同一测试命令，预期 `BUILD SUCCESS`。

---

## 任务 3：实现配置模型和订阅注册表

**文件：**

- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventProperties.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventSubscription.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventSubscriptionRegistry.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventSubscriptionRegistrar.java`
- 测试：`mdp-base/md-event/md-event-core/src/test/java/top/mddata/base/event/core/EventSubscriptionRegistryTest.java`

**接口：**

- 产出：`EventProperties#getTransport()`、`#getIdempotency()`、`#consumer(String)`
- 产出：`EventSubscription` 包含 `eventType、version、payloadType、group、executor、bean、method`
- 产出：`EventSubscriptionRegistry#all()`、`#find(eventType, version)`

- [ ] **步骤 1：编写订阅冲突测试**

```java
@Test
void sameGroupCannotSubscribeDifferentEventTypes() {
    EventSubscription first = subscription("group-a", "event.one", 1);
    EventSubscription second = subscription("group-a", "event.two", 1);
    EventSubscriptionRegistry registry = new EventSubscriptionRegistry();
    registry.register(first);

    assertThatThrownBy(() -> registry.register(second))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("group-a")
            .hasMessageContaining("event.one")
            .hasMessageContaining("event.two");
}
```

辅助方法创建一个携带 `Object bean` 和真实测试方法的 `EventSubscription`。测试方法签名为 `void handle(String payload)`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-core -am test -Dtest=EventSubscriptionRegistryTest
```

预期：编译失败，订阅类型不存在。

- [ ] **步骤 3：实现配置和扫描**

`EventProperties` 使用 `@ConfigurationProperties(prefix = "mdp.event")`：

```java
private String transport;
private final Idempotency idempotency = new Idempotency();
private final ConsumerGroups consumer = new ConsumerGroups();

public Consumer consumer(String group) {
    Consumer configured = consumer.getGroups().get(group);
    return configured == null ? new Consumer() : configured;
}
```

`ConsumerGroups` 内部使用 `Map<String, Consumer> groups`，确保配置路径为 `mdp.event.consumer.groups.<group>`。

`Idempotency` 默认 `enabled=true`、`processingTtl=Duration.ofMinutes(5)`、`successTtl=Duration.ofDays(7)`。

`Consumer` 默认 `enabled=true`、`maxAttempts=3`、`initialBackoff=Duration.ofSeconds(1)`、`multiplier=2.0`、`maxBackoff=Duration.ofSeconds(30)`、`concurrency=1`、`deadLetter=true`。

`EventSubscription` 使用 record，并在构造时校验 `eventType/group/payloadType/method` 非空。

`EventSubscriptionRegistry` 使用 `CopyOnWriteArrayList`。注册时若发现相同 `group` 已绑定不同 `eventType/version`，抛出包含上述具体值的异常；相同 `group + eventType + version` 重复注册也直接报错，避免一个队列被两个方法静默瓜分。

`EventSubscriptionRegistrar` 实现 `BeanPostProcessor`：

1. 通过 `ClassUtils.getUserClass(bean)` 获取用户类；
2. 使用 `ReflectionUtils.doWithMethods` 查找 `@MdpEventListener`；
3. 校验方法只有一个参数且参数可赋给 `payloadType`；
4. 将 `method` 设为可访问并注册 `EventSubscription`；
5. 对 AOP 代理保留原始 bean 作为调用目标。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期测试通过。

---

## 任务 4：实现运输选择与事务后发布

**文件：**

- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventTransport.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/SelectedEventTransport.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventTransportSelector.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventPublisherImpl.java`
- 测试：`mdp-base/md-event/md-event-core/src/test/java/top/mddata/base/event/core/EventPublisherImplTest.java`
- 测试：`mdp-base/md-event/md-event-core/src/test/java/top/mddata/base/event/core/EventTransportSelectorTest.java`

**接口：**

- 产出：`EventTransport#type()`、`#remote()`、`#send(EventEnvelope)`、`#start(EventSubscription, EventHandler)`
- 产出：`EventPublisherImpl` 实现 `EventPublisher`
- 产出：`EventTransportSelector#select(List<EventTransport>, String)`

- [ ] **步骤 1：编写事务提交与回滚测试**

```java
@Test
void afterCommitRequiredShouldSendOnlyAfterCommit() {
    RecordingTransport transport = new RecordingTransport("spring", false);
    EventPublisherImpl publisher = publisher(transport);
    ExampleEvent event = new ExampleEvent("payload");

    TransactionSynchronizationManager.setActualTransactionActive(true);
    TransactionSynchronizationManager.initSynchronization();
    try {
        publisher.publish(event);
        assertThat(transport.envelopes).isEmpty();

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        assertThat(transport.envelopes).hasSize(1);
    } finally {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }
}

@Test
void afterCommitRequiredWithoutTransactionMustFailFast() {
    EventPublisherImpl publisher = publisher(new RecordingTransport("spring", false));

    assertThatThrownBy(() -> publisher.publish(new ExampleEvent("payload")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AFTER_COMMIT_REQUIRED")
            .hasMessageContaining("example.changed");
}
```

补充回滚测试：发布后执行 `afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK)`，断言没有发送。补充 `IMMEDIATE` 测试：存在事务时也立即发送。

测试清理必须在 `finally` 中调用 `clearSynchronization()`、`setActualTransactionActive(false)`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-core -am test -Dtest=EventPublisherImplTest,EventTransportSelectorTest
```

预期：编译失败，发布实现不存在。

- [ ] **步骤 3：实现运输 SPI 与发布器**

`EventHandler` 定义为：

```java
@FunctionalInterface
public interface EventHandler {
    void handle(EventEnvelope envelope) throws Exception;
}
```

`EventTransport`：

```java
public interface EventTransport {
    String type();
    boolean remote();
    void send(EventEnvelope envelope) throws Exception;
    void start(EventSubscription subscription, EventHandler handler) throws Exception;
    default void stop() {
    }
}
```

`EventTransportSelector` 规则：

- 运输列表为空：抛出 `IllegalStateException("未找到事件运输实现，请在 Server POM 引入 md-event-spring-impl、md-event-kafka-impl、md-event-rabbit-impl 或 md-event-rocketmq-impl")`；
- `transport` 为空且只有一个实现：选择该实现；
- `transport` 为空且有多个实现：异常消息列出全部 type，并提示配置 `mdp.event.transport`；
- 配置非空时按 type 精确匹配，忽略大小写；无匹配时列出已存在实现。

`EventPublisherImpl` 关键逻辑：

```java
MdpEventDefinition definition = event.getClass().getAnnotation(MdpEventDefinition.class);
if (definition == null) {
    throw new IllegalArgumentException("事件缺少 @MdpEventDefinition：" + event.getClass().getName());
}
PublishPhase phase = phaseOverride == null ? definition.phase() : phaseOverride;
EventEnvelope envelope = buildEnvelope(event, definition);

if (phase == PublishPhase.IMMEDIATE) {
    sendSafely(envelope);
    return;
}
boolean txActive = TransactionSynchronizationManager.isActualTransactionActive();
if (!txActive && phase == PublishPhase.AFTER_COMMIT_REQUIRED) {
    throw new IllegalStateException("事件要求事务提交后发布，但当前不存在事务，eventType="
            + definition.type());
}
if (!txActive) {
    sendSafely(envelope);
    return;
}
TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
    @Override
    public void afterCommit() {
        sendSafely(envelope);
    }
});
```

`buildEnvelope` 使用 `UUID.randomUUID().toString().replace("-", "")`、`Instant.now()`、`new HashMap<>(ContextUtil.getLocalMap())` 和 `serializer.valueToTree(event.getPayload())`。`source` 从 `Environment.getProperty("spring.application.name", "unknown")` 获取。

`sendSafely` 对序列化和参数错误不捕获；只捕获运输发送异常，记录：

```java
log.error("事件发送失败，eventId={}，eventType={}，aggregateId={}",
        envelope.eventId(), envelope.eventType(), envelope.aggregateId(), e);
```

不得记录 envelope、context 或 payload。该处理保持现有日志类事件“发送失败不影响业务响应”的行为；消息任务未发出时仍保持等待状态，第一期通过错误日志暴露，不声称具备自动补偿。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期全部通过。

---

## 任务 5：实现上下文恢复、本地重试和远端消费入口

**文件：**

- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventConsumeGuard.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventConsumeOutcome.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventProcessingInProgressException.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventProcessor.java`
- 测试：`mdp-base/md-event/md-event-core/src/test/java/top/mddata/base/event/core/EventProcessorTest.java`

**接口：**

- 产出：`EventProcessor#processLocal(EventEnvelope, EventSubscription)`
- 产出：`EventProcessor#processRemote(EventEnvelope, EventSubscription)`
- 产出：`EventConsumeGuard#acquire(group, eventId)`、`#markSuccess(group, eventId)`、`#release(group, eventId)`

- [ ] **步骤 1：编写上下文与重复消费测试**

```java
@Test
void remoteShouldSkipWhenGuardReportsSuccess() throws Exception {
    EventConsumeGuard guard = mock(EventConsumeGuard.class);
    when(guard.acquire("group-a", "event-1")).thenReturn(EventConsumeOutcome.ALREADY_SUCCESS);
    EventProcessor processor = processor(guard);
    ExampleListener listener = mock(ExampleListener.class);
    EventSubscription subscription = subscription("group-a", listener);
    EventEnvelope envelope = envelope("event-1", "value");

    processor.processRemote(envelope, subscription);

    verify(listener, never()).handle(any());
}
```

另写测试：

- `ACQUIRED` 时调用业务方法并 `markSuccess`；
- 业务方法抛出异常时 `release` 并原样抛出；
- `PROCESSING` 时抛出 `EventProcessingInProgressException`；
- 本地处理完成后 `ContextUtil.getLocalMap()` 为空且 MDC 不含测试 trace；
- `NonRetryableEventException` 不进行第二次本地调用。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-core -am test -Dtest=EventProcessorTest
```

预期：编译失败，处理器与防重接口不存在。

- [ ] **步骤 3：实现处理器**

`EventConsumeOutcome` 包含 `ACQUIRED、ALREADY_SUCCESS、PROCESSING`。

`EventProcessor` 依赖 `EventSerializer`、`EventProperties` 和 `ObjectProvider<EventConsumeGuard>`。远端处理开始时：

```java
EventConsumeGuard guard = guardProvider.getIfAvailable();
if (properties.getIdempotency().isEnabled()) {
    if (guard == null) {
        throw new IllegalStateException("MQ 事件消费已启用幂等，但未引入 md-event-idempotent-redis");
    }
    EventConsumeOutcome outcome = guard.acquire(subscription.group(), envelope.eventId());
    if (outcome == EventConsumeOutcome.ALREADY_SUCCESS) {
        return;
    }
    if (outcome == EventConsumeOutcome.PROCESSING) {
        throw new EventProcessingInProgressException("事件正在其他实例处理，group="
                + subscription.group() + "，eventId=" + envelope.eventId());
    }
}
```

实际调用前后：

```java
restoreContext(envelope.context());
try {
    Object payload = serializer.convertPayload(envelope, subscription.payloadType());
    subscription.method().invoke(subscription.bean(), payload);
    if (guard != null && properties.getIdempotency().isEnabled()) {
        guard.markSuccess(subscription.group(), envelope.eventId());
    }
} catch (InvocationTargetException e) {
    Throwable cause = e.getCause();
    if (guard != null && properties.getIdempotency().isEnabled()) {
        guard.release(subscription.group(), envelope.eventId());
    }
    if (cause instanceof Exception exception) {
        throw exception;
    }
    throw e;
} finally {
    ContextUtil.remove();
    MDC.clear();
}
```

本地 `processLocal` 不使用 Redis 防重，按 `properties.consumer(group)` 的 `maxAttempts`、`initialBackoff`、`multiplier` 循环调用同一业务方法。遇到 `NonRetryableEventException` 或达到最大次数后记录不含 payload 的 error 日志并结束；每次重试前按退避时间休眠，线程被中断时恢复中断标记并停止。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期全部通过。

---

## 任务 6：实现 Spring 本地运输与核心自动配置

**文件：**

- 创建：`mdp-base/md-event/md-event-spring-impl/pom.xml`
- 创建：`mdp-base/md-event/md-event-spring-impl/src/main/java/top/mddata/base/event/spring/SpringEventTransport.java`
- 创建：`mdp-base/md-event/md-event-spring-impl/src/main/java/top/mddata/base/event/spring/LocalEvent.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/java/top/mddata/base/event/core/EventCoreAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-core/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 创建：`mdp-base/md-event/md-event-spring-impl/src/main/java/top/mddata/base/event/spring/SpringEventAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-spring-impl/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 测试：`mdp-base/md-event/md-event-spring-impl/src/test/java/top/mddata/base/event/spring/SpringEventTransportTest.java`

**接口：**

- 产出：`SpringEventTransport`，`type()="spring"`、`remote()=false`
- 产出：核心 Bean：`SelectedEventTransport`、`EventPublisher`、`EventProcessor`、`EventSubscriptionRegistrar`

- [ ] **步骤 1：编写本地异步分发测试**

```java
@Test
void localEventShouldOnlyInvokeMatchingSubscription() throws Exception {
    ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    ConfigurableListableBeanFactory beanFactory = mock(ConfigurableListableBeanFactory.class);
    Executor executor = Runnable::run;
    when(beanFactory.getBean("mdAsync", Executor.class)).thenReturn(executor);

    SpringEventTransport transport = new SpringEventTransport(publisher, beanFactory);
    EventSubscription subscription = subscription("group-a", "example.changed", "");
    AtomicInteger calls = new AtomicInteger();
    transport.start(subscription, envelope -> calls.incrementAndGet());

    transport.onLocal(new LocalEvent(envelope("example.changed")));

    assertThat(calls).hasValue(1);
    verify(publisher, never()).publishEvent(any());
}
```

另写 `send` 测试，验证它调用 `applicationEventPublisher.publishEvent(new LocalEvent(envelope))`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-spring-impl -am test -Dtest=SpringEventTransportTest
```

预期：编译失败，本地运输不存在。

- [ ] **步骤 3：实现本地运输与自动配置**

`LocalEvent` 是包含 `EventEnvelope` 的普通 record，不继承 `ApplicationEvent`。

`SpringEventTransport` 使用 `ApplicationEventPublisher` 发布 `LocalEvent`，并用 `@EventListener` 接收：

```java
@EventListener(LocalEvent.class)
public void onLocal(LocalEvent event) {
    subscriptions.stream()
            .filter(item -> item.subscription().eventType().equals(event.envelope().eventType()))
            .filter(item -> item.subscription().version() == event.envelope().version())
            .forEach(item -> resolveExecutor(item.subscription()).execute(
                    () -> item.handler().handle(event.envelope())));
}
```

`resolveExecutor`：

- `executor` 非空时通过 `beanFactory.getBean(name, Executor.class)` 获取；
- 为空时优先寻找名为 `getAsyncExecutor` 的 `Executor`，不存在时寻找 `mdAsync`；
- 仍不存在则使用 `Runnable::run`，但不静默声称异步：自动配置测试应验证默认 `md-boot` 存在时使用项目线程池。

`start` 只保存订阅与处理器，不创建 MQ 客户端。`stop` 清空订阅。

`EventCoreAutoConfiguration` 使用：

```java
@AutoConfiguration
@EnableConfigurationProperties(EventProperties.class)
public class EventCoreAutoConfiguration {
    // @Bean SelectedEventTransport、EventPublisher、EventSerializer、
    // EventProcessor、EventSubscriptionRegistrar
}
```

`EventSubscriptionRegistrar` 同时实现 `SmartInitializingSingleton`，在所有单例初始化完成后遍历订阅：

- `properties.consumer(group).enabled=false` 时跳过；
- 否则调用 `selected.transport().start(subscription,
        envelope -> processor.processRemote(envelope, subscription))`；
- Spring 运输的 handler 调用 `processLocal`，因此 `SpringEventTransport.start` 收到的 lambda 应为 `processLocal`，可通过 `transport.remote()` 在 registrar 中选择。

核心自动配置还需在 `SelectedEventTransport.remote() && idempotency.enabled` 时检查 `EventConsumeGuard` 是否存在，缺失则抛出包含 Server POM 名称的异常。

两个 `AutoConfiguration.imports` 文件各写对应自动配置类的全限定名。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期通过。再运行核心全部测试：

```bash
mvn -pl mdp-base/md-event/md-event-core,mdp-base/md-event/md-event-spring-impl -am test
```

预期：`BUILD SUCCESS`。

---

## 任务 7：实现 Redis 消费防重

**文件：**

- 创建：`mdp-base/md-event/md-event-idempotent-redis/pom.xml`
- 创建：`mdp-base/md-event/md-event-idempotent-redis/src/main/java/top/mddata/base/event/redis/RedisEventConsumeGuard.java`
- 创建：`mdp-base/md-event/md-event-idempotent-redis/src/main/java/top/mddata/base/event/redis/RedisEventIdempotentAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-idempotent-redis/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 测试：`mdp-base/md-event/md-event-idempotent-redis/src/test/java/top/mddata/base/event/redis/RedisEventConsumeGuardTest.java`

**接口：**

- 消费：任务 5 的 `EventConsumeGuard`、`EventProperties`
- 产出：`RedisEventConsumeGuard`

- [ ] **步骤 1：编写 Redis 状态测试**

```java
@Test
void existingSuccessMarkerShouldReturnAlreadySuccess() {
    CacheOps cacheOps = mock(CacheOps.class);
    when(cacheOps.exists(any(CacheKey.class))).thenReturn(true);
    RedisEventConsumeGuard guard = new RedisEventConsumeGuard(cacheOps, properties());

    EventConsumeOutcome outcome = guard.acquire("group-a", "event-1");

    assertThat(outcome).isEqualTo(EventConsumeOutcome.ALREADY_SUCCESS);
    verify(cacheOps, never()).setIfAbsent(any(CacheKey.class), any());
}
```

另写：

- `exists=false`、`setIfAbsent=true` 返回 `ACQUIRED`，并捕获 processing key，断言 TTL 为 5 分钟；
- `setIfAbsent=false` 返回 `PROCESSING`；
- `markSuccess` 写入 7 天 success key 并删除 processing key；
- `release` 只删除 processing key；
- `cacheOps.exists` 抛异常时异常向上传播，不得转换成 `ACQUIRED`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-idempotent-redis -am test -Dtest=RedisEventConsumeGuardTest
```

预期：编译失败，Redis 防重类不存在。

- [ ] **步骤 3：实现**

Key 前缀严格使用：

```text
mdp:event:consume:processing:{group}:{eventId}
mdp:event:consume:success:{group}:{eventId}
```

构造 `CacheKey` 时传入对应 TTL：

```java
new CacheKey("mdp:event:consume:processing:" + group + ":" + eventId,
        properties.getIdempotency().getProcessingTtl());
```

`markSuccess` 先 `cacheOps.set(successKey, "1")`，再 `cacheOps.del(processingKey)`；`release` 只删除 processing key。所有 Redis 异常记录 group/eventId 后继续抛出，不允许降级为直接消费。

自动配置在存在 `CacheOps` 且 `mdp.event.idempotency.enabled=true` 时注册 Bean。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期全部通过。

## 任务 8：迁移消息发送并增加任务级防重

**文件：**

- 修改：`mdp-apps/md-console/console-service/pom.xml`，增加 `md-event-api`
- 创建：`mdp-apps/md-console/console-pojo/src/main/java/top/mddata/console/dto/message/MsgSendEventPayload.java`
- 创建：`mdp-apps/md-console/console-pojo/src/main/java/top/mddata/console/event/ConsoleEventTypes.java`
- 修改：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/event/MsgSendEvent.java`
- 修改：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/event/listener/MsgSendListener.java`
- 修改：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/impl/MsgTaskServiceImpl.java`
- 修改：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/strategy/MsgTaskContext.java`
- 创建：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/strategy/MsgTaskSendResult.java`
- 创建：`mdp-apps/md-console/console-service/src/main/java/top/mddata/console/service/message/strategy/MsgTaskSendGuard.java`
- 修改：`mdp-apps/md-server/worker-server/src/main/java/top/mddata/worker/processors/MsgTaskSendProcessor.java`
- 修改：`mdp-apps/md-console/console-service/src/test/java/top/mddata/console/service/message/impl/MsgTaskServiceImplTest.java`
- 创建：`mdp-apps/md-console/console-service/src/test/java/top/mddata/console/service/message/strategy/MsgTaskSendGuardTest.java`
- 创建：`mdp-apps/md-console/console-service/src/test/java/top/mddata/console/service/message/strategy/MsgTaskContextResultTest.java`

**接口：**

- 产出：`ConsoleEventTypes.MSG_SEND_REQUESTED = "console.msg-send.requested"`
- 产出：`MsgSendEventPayload#getMsgTaskId()`、`#setMsgTaskId(Long)`
- 产出：`MsgTaskContext#execSend(Long)` 返回 `MsgTaskSendResult`
- 产出：`MsgTaskContext#isSuccess(Long)`
- 产出：`MsgTaskSendGuard#tryAcquire(Long)`、`#release(Long)`

- [ ] **步骤 1：先写消息结果与守卫测试**

`MsgTaskSendGuardTest` 使用 `CacheOps` mock：

```java
@Test
void acquireUsesSameKeyAndOneHourTtl() {
    CacheOps cacheOps = mock(CacheOps.class);
    when(cacheOps.setIfAbsent(any(CacheKey.class), eq("1"))).thenReturn(true);
    MsgTaskSendGuard guard = new MsgTaskSendGuard(cacheOps);

    assertThat(guard.tryAcquire(99L)).isTrue();

    ArgumentCaptor<CacheKey> captor = ArgumentCaptor.forClass(CacheKey.class);
    verify(cacheOps).setIfAbsent(captor.capture(), eq("1"));
    assertThat(captor.getValue().getKey()).isEqualTo("mdp:msg:send:grab:99");
    assertThat(captor.getValue().getExpire()).isEqualTo(Duration.ofHours(1));
}
```

`MsgTaskContextResultTest` 至少覆盖：

- 策略执行成功并更新 `SUCCESS` 时返回 `SUCCESS`；
- `MsgTaskStrategy#isSuccess` 返回 false 时返回 `BUSINESS_FAIL`；
- 策略抛出异常、任务更新为 `FAIL` 且接口日志保存后返回 `RETRYABLE_ERROR`，测试不期待异常从事务方法抛出；
- `isSuccess` 在任务状态为 `SUCCESS` 时返回 true，其他状态返回 false。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-apps/md-console/console-service -am test \
  -Dtest=MsgTaskSendGuardTest,MsgTaskContextResultTest
```

预期：编译失败，结果枚举和守卫不存在。

- [ ] **步骤 3：实现共享载荷与事件**

`MsgSendEventPayload` 使用：

```java
@Data
@Accessors(chain = true)
public class MsgSendEventPayload implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    private Long msgTaskId;
}
```

`ConsoleEventTypes` 只包含 `String` 常量，不引入 MQ 或 Spring 依赖。

`MsgSendEvent` 改为：

```java
@MdpEventDefinition(
        type = ConsoleEventTypes.MSG_SEND_REQUESTED,
        version = 1,
        phase = PublishPhase.AFTER_COMMIT_REQUIRED)
public class MsgSendEvent implements MdpEvent<MsgSendEventPayload> {

    private final MsgSendEventPayload payload;

    public MsgSendEvent(MsgSendEventPayload payload) {
        this.payload = payload;
    }

    @Override
    public MsgSendEventPayload getPayload() {
        return payload;
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(payload.getMsgTaskId());
    }

    public MsgSendEventPayload getSource() {
        return payload;
    }
}
```

旧 `MsgSendEventDto.java` 保留，不删除，也不再作为发布载荷。

- [ ] **步骤 4：替换两个发布点**

在 `MsgTaskServiceImpl` 的 `EventPublisher` 字段上使用 `private final`，由现有 Lombok 构造器注入。`publish` 和 `sendByTemplateKey` 两处统一改为：

```java
MsgSendEventPayload payload = new MsgSendEventPayload().setMsgTaskId(entity.getId());
eventPublisher.publish(new MsgSendEvent(payload));
```

删除这两处对旧 DTO 的 `copy()` 调用；上下文由事件核心统一捕获。`MsgTaskServiceImplTest` 的手工构造器末尾增加 `Mockito.mock(EventPublisher.class)`。

- [ ] **步骤 5：实现发送结果和守卫**

`MsgTaskSendResult` 定义三个枚举值：`SUCCESS、BUSINESS_FAIL、RETRYABLE_ERROR`。

`MsgTaskContext#isSuccess`：

```java
public boolean isSuccess(Long msgTaskId) {
    MsgTask task = msgTaskService.getById(msgTaskId);
    return task != null && MsgTaskStatusEnum.SUCCESS.getCode().equals(task.getStatus());
}
```

`execSend` 保留 `@Transactional(rollbackFor = Exception.class)` 和原有状态更新，仅调整返回：

```java
if (success) {
    // 原有 SUCCESS、统计和任务更新逻辑保持不变
    return MsgTaskSendResult.SUCCESS;
}
// 原有 FAIL、统计和任务更新逻辑保持不变
return MsgTaskSendResult.BUSINESS_FAIL;
```

catch 块保留原有错误日志、FAIL 状态、接口日志和统计更新，最后返回 `RETRYABLE_ERROR`。finally 中原有接口日志保存不变。不要在 catch 中重新抛出异常。

`MsgTaskSendGuard` 复用现有 Key：

```java
private static final String GRAB_KEY_PREFIX = "mdp:msg:send:grab:";
private static final Duration GRAB_TTL = Duration.ofHours(1);

public boolean tryAcquire(Long msgTaskId) {
    return Boolean.TRUE.equals(cacheOps.setIfAbsent(
            new CacheKey(GRAB_KEY_PREFIX + msgTaskId, GRAB_TTL), "1"));
}

public void release(Long msgTaskId) {
    cacheOps.del(GRAB_KEY_PREFIX + msgTaskId);
}
```

- [ ] **步骤 6：重写监听器并调整 worker**

`MsgSendListener` 去掉 `@Async`、`@TransactionalEventListener`，注入 `MsgTaskSendGuard`：

```java
@MdpEventListener(
        eventType = ConsoleEventTypes.MSG_SEND_REQUESTED,
        version = 1,
        payloadType = MsgSendEventPayload.class,
        group = "console.msg-send")
public void handleMsgSend(MsgSendEventPayload payload) {
    Long msgTaskId = payload.getMsgTaskId();
    if (msgTaskContext.isSuccess(msgTaskId)) {
        return;
    }
    if (!msgTaskSendGuard.tryAcquire(msgTaskId)) {
        if (msgTaskContext.isSuccess(msgTaskId)) {
            return;
        }
        throw new IllegalStateException("消息任务正在其他实例执行，msgTaskId=" + msgTaskId);
    }

    MsgTaskSendResult result;
    try {
        result = msgTaskContext.execSend(msgTaskId);
    } catch (RuntimeException e) {
        msgTaskSendGuard.release(msgTaskId);
        throw e;
    }
    if (result == MsgTaskSendResult.RETRYABLE_ERROR) {
        msgTaskSendGuard.release(msgTaskId);
        throw new IllegalStateException("消息发送存在可重试异常，msgTaskId=" + msgTaskId);
    }
}
```

`BUSINESS_FAIL` 与 `SUCCESS` 均保留占位至 1 小时 TTL；成功任务另有持久状态防重。

`MsgTaskSendProcessor` 删除自己的 `GRAB_KEY_PREFIX` 和直接 `CacheOps` 依赖，改为注入 `MsgTaskSendGuard` 与 `MsgTaskContext#isSuccess`：

- 未获得占位且任务已成功：返回 `ProcessResult(true, "消息任务已成功，跳过重复触发")`；
- 未获得占位且任务未成功：保持当前“跳过重复触发”的成功结果，避免改变 PowerJob 对并发重投的处理；
- `execSend` 返回 `RETRYABLE_ERROR`：调用 `guard.release`，返回 `new ProcessResult(false, "消息发送存在可重试异常: " + msgTaskId)`，不抛出异常，确保 FAIL 状态和接口日志提交；
- 其他结果返回原有完成文案；
- 捕获到 `execSend` 抛出的运行时异常时仍释放占位、记录错误并原样抛出。

- [ ] **步骤 7：运行测试**

运行：

```bash
mvn -pl mdp-apps/md-console/console-service,mdp-apps/md-server/worker-server -am test \
  -Dtest=MsgTaskServiceImplTest,MsgTaskSendGuardTest,MsgTaskContextResultTest,MsgTaskSendProcessorTest
```

若 `MsgTaskSendProcessorTest` 尚不存在，则创建它并覆盖“RETRYABLE_ERROR 释放占位且返回失败”和“成功任务跳过”两个行为。预期相关测试全部通过。

---

## 任务 9：迁移登录事件与 18 个发布点

**文件：**

- 修改：`mdp-apps/md-workbench/workbench-service/pom.xml`、`mdp-apps/md-workbench/workbench-web/pom.xml`，增加 `md-event-api`
- 创建：`mdp-apps/md-workbench/workbench-pojo/src/main/java/top/mddata/workbench/event/WorkbenchEventTypes.java`
- 修改：`mdp-apps/md-workbench/workbench-service/src/main/java/top/mddata/workbench/event/LoginEvent.java`
- 修改：`mdp-apps/md-workbench/workbench-service/src/main/java/top/mddata/workbench/event/listener/LoginListener.java`
- 修改以下 9 个发布类：
  - `workbench-service/.../handler/impl/CaptchaLoginStrategyImpl.java`
  - `workbench-service/.../handler/impl/EmailLoginStrategyImpl.java`
  - `workbench-service/.../handler/impl/PhoneLoginStrategyImpl.java`
  - `workbench-service/.../handler/impl/UsernameLoginStrategyImpl.java`
  - `workbench-service/.../service/auth/impl/AuthServiceImpl.java`
  - `workbench-service/.../service/fingerprint/impl/FingerprintServiceImpl.java`
  - `workbench-web/.../oauth2/controller/OAuth2ServerController.java`
  - `workbench-web/.../sso/controller/SsoClientController.java`
  - `workbench-web/.../sso/controller/SsoServerController.java`
- 修改测试：
  - `workbench-service/src/test/java/top/mddata/workbench/handler/impl/UsernameLoginStrategyImplTest.java`
  - `workbench-service/src/test/java/top/mddata/workbench/service/auth/impl/AuthServiceImplLoginTest.java`
  - `workbench-service/src/test/java/top/mddata/workbench/service/auth/impl/AuthServiceImplTwoFactorTest.java`
  - `workbench-service/src/test/java/top/mddata/workbench/service/auth/impl/AuthServiceImplFindOrgTest.java`
  - `workbench-service/src/test/java/top/mddata/workbench/service/auth/impl/AuthServiceImplForgetPasswordTest.java`
  - `workbench-service/src/test/java/top/mddata/workbench/service/fingerprint/impl/FingerprintServiceImplTest.java`

**接口：**

- 产出：`WorkbenchEventTypes.LOGIN_RECORDED = "workbench.login.recorded"`
- 消费：`EventPublisher`
- 保持：`LoginListener#saveSysLog(LoginLogDto)` 的业务逻辑不变

- [ ] **步骤 1：先调整登录事件与监听器测试**

创建或修改 `LoginListenerTest`，直接调用 `saveSysLog(LoginLogDto)`：

- 成功登录时验证重置密码错误次数并保存登录日志；
- 密码错误时验证累加错误次数；
- 用户不存在时仍保存日志；
- 方法上存在 `@MdpEventListener`，`group="workbench.login-log"`，`version=1`，`payloadType=LoginLogDto.class`，且不存在 `@Async`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-apps/md-workbench/workbench-service -am test -Dtest=LoginListenerTest
```

预期：新测试因注解不存在或方法签名不匹配而失败。

- [ ] **步骤 3：修改事件和监听器**

`LoginEvent` 改为 `implements MdpEvent<LoginLogDto>`，增加：

```java
@MdpEventDefinition(type = WorkbenchEventTypes.LOGIN_RECORDED, version = 1)
```

默认 phase 不写，使用 `IMMEDIATE`。保留原构造器和 `getSource()`，新增 `getPayload()` 返回同一 DTO。

`LoginListener#saveSysLog` 改为接收 `LoginLogDto`，添加：

```java
@MdpEventListener(
        eventType = WorkbenchEventTypes.LOGIN_RECORDED,
        version = 1,
        payloadType = LoginLogDto.class,
        group = "workbench.login-log")
```

删除方法上的 `@Async`、`@EventListener` 和 `LoginLogDto` 强制转换。`resolveUser`、密码错误次数和 `loginLogService.save` 逻辑不动。

- [ ] **步骤 4：逐个修改发布类的注入与调用**

统一替换：

```java
SpringUtil.publishEvent(new LoginEvent(dto));
```

为：

```java
eventPublisher.publish(new LoginEvent(dto));
```

`failDto` 等其他变量名按原表达式保留，不改变事件构造参数。

依赖注入按各类现状处理：

| 类 | 修改方式 |
|---|---|
| `UsernameLoginStrategyImpl` | 增加 `private final EventPublisher eventPublisher`，由 `@RequiredArgsConstructor` 注入 |
| `CaptchaLoginStrategyImpl` | 字段改为 final；手写构造器增加 `EventPublisher` 参数；`super(...)` 增加该参数；赋值 |
| `EmailLoginStrategyImpl` | 手写构造器增加最后一个 `EventPublisher` 参数；调用 `super(systemProperties, ssoUserService, configFacade, eventPublisher)`；给本类 final 字段赋值 |
| `PhoneLoginStrategyImpl` | 手写构造器增加最后一个 `EventPublisher` 参数；调用 `super(systemProperties, ssoUserService, configFacade, eventPublisher)`；给本类 final 字段赋值 |
| `AuthServiceImpl` | 增加 final 字段，由 Lombok 注入 |
| `FingerprintServiceImpl` | 手写构造器增加参数并赋值，不改 mapper/cacheOps 的既有注释和行为 |
| `OAuth2ServerController` | 增加 final 字段，由 `@AllArgsConstructor` 注入 |
| `SsoClientController` | 增加 final 字段，由 `@RequiredArgsConstructor` 注入 |
| `SsoServerController` | 增加 final 字段，由 `@AllArgsConstructor` 注入 |

删除不再使用的 `cn.hutool.extra.spring.SpringUtil` 导入，但不得删除仍被该类其他逻辑使用的导入。

- [ ] **步骤 5：更新测试**

将静态 `springMock.verify(() -> SpringUtil.publishEvent(...))` 改为验证注入的 `EventPublisher`：

```java
verify(eventPublisher).publish(eventCaptor.capture());
```

双因子测试中的 `never()` 同样改为验证 `eventPublisher` 从未发布。手工构造器新增 `mock(EventPublisher.class)`；使用 `@InjectMocks` 的测试只需声明 `@Mock EventPublisher eventPublisher`。不要删除原有事件数量和事件载荷断言。

- [ ] **步骤 6：运行登录模块测试**

运行：

```bash
mvn -pl mdp-apps/md-workbench/workbench-service,mdp-apps/md-workbench/workbench-web -am test \
  -Dtest=LoginListenerTest,UsernameLoginStrategyImplTest,AuthServiceImplLoginTest,AuthServiceImplTwoFactorTest
```

预期：全部通过，且主代码中不再存在 `SpringUtil.publishEvent(new LoginEvent(...))`。

---

## 任务 10：迁移操作日志事件

**文件：**

- 修改：`mdp-base/md-log-starter/pom.xml`，增加 `md-event-api`
- 创建：`mdp-base/md-core/src/main/java/top/mddata/base/constant/BaseEventTypes.java`
- 修改：`mdp-base/md-log-starter/src/main/java/top/mddata/base/log/event/SysLogEvent.java`
- 修改：`mdp-base/md-log-starter/src/main/java/top/mddata/base/log/event/SysLogListener.java`
- 修改：`mdp-base/md-log-starter/src/main/java/top/mddata/base/log/aspect/SysLogAspect.java`
- 修改：`mdp-base/md-log-starter/src/main/java/top/mddata/base/log/LogAutoConfiguration.java`
- 修改：各 Server 的 `WebLogConfiguration` 仅在构造器或导入受影响时调整，不改变 DB/LOGGER 条件
- 测试：`mdp-base/md-log-starter/src/test/java/top/mddata/base/log/event/SysLogListenerTest.java`

**接口：**

- 产出：`BaseEventTypes.SYS_LOG_RECORDED = "base.sys-log.recorded"`
- 保持：`SysLogListener(Consumer<OptLogDTO>)` 构造器不变

- [ ] **步骤 1：编写监听器测试**

测试调用 `saveSysLog(optLogDTO)` 后验证 consumer 收到同一对象，并通过反射确认注解属性：

```java
MdpEventListener annotation = SysLogListener.class
        .getMethod("saveSysLog", OptLogDTO.class)
        .getAnnotation(MdpEventListener.class);

assertThat(annotation.group()).isEqualTo("base.sys-request-log");
assertThat(annotation.payloadType()).isEqualTo(OptLogDTO.class);
assertThat(annotation.version()).isEqualTo(1);
```

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-log-starter -am test -Dtest=SysLogListenerTest
```

预期：旧方法参数为 `SysLogEvent`，测试编译失败。

- [ ] **步骤 3：迁移事件、切面和监听器**

`SysLogEvent` 增加 `@MdpEventDefinition`，实现 `MdpEvent<OptLogDTO>`，保留 `getSource()`。

`SysLogAspect` 构造器改为：

```java
public SysLogAspect(OptLogProperties properties, EventPublisher eventPublisher) {
    this.properties = properties;
    this.eventPublisher = eventPublisher;
}
```

`publishEvent(OptLogDTO)` 中保留完成时间、耗时计算和 `THREAD_LOCAL.remove()`，仅将静态发布改为：

```java
eventPublisher.publish(new SysLogEvent(sysLog));
```

`LogAutoConfiguration#sysLogAspect` 增加 `EventPublisher eventPublisher` 参数并传入构造器。

`SysLogListener#saveSysLog` 改为直接接收 `OptLogDTO`，添加：

```java
@MdpEventListener(
        eventType = BaseEventTypes.SYS_LOG_RECORDED,
        version = 1,
        payloadType = OptLogDTO.class,
        group = "base.sys-request-log")
```

删除 `@Async`、`@EventListener`、`@Order` 以及 `ContextUtil`/`MDC` 的重复恢复代码；核心分发器已统一恢复完整上下文。保留 `LogSuppressUtil.suppress()` 和 finally 中的 `release()`，保留 `consumer.accept(sysLog)`。

- [ ] **步骤 4：运行测试**

运行：

```bash
mvn -pl mdp-base/md-log-starter -am test -Dtest=SysLogListenerTest
```

预期：通过。再执行 `mvn -pl mdp-base/md-log-starter -am test`，确认切面和自动配置测试无回归。

---

## 任务 11：迁移网关调用日志事件

**文件：**

- 修改：`mdp-apps/md-gateway/sop-gateway-server/pom.xml`，增加 `md-event-api`
- 创建：`mdp-apps/md-open/open-pojo/src/main/java/top/mddata/open/event/OpenEventTypes.java`
- 修改：`mdp-apps/md-gateway/sop-gateway-server/src/main/java/top/mddata/gateway/sop/event/CallLogEvent.java`
- 修改：`mdp-apps/md-gateway/sop-gateway-server/src/main/java/top/mddata/gateway/sop/event/CallLogListener.java`
- 修改：`mdp-apps/md-gateway/sop-gateway-server/src/main/java/top/mddata/gateway/sop/service/impl/RouteServiceImpl.java`
- 创建：`mdp-apps/md-gateway/sop-gateway-server/src/test/java/top/mddata/gateway/sop/event/CallLogListenerTest.java`

**接口：**

- 产出：`OpenEventTypes.API_CALL_LOG_RECORDED = "open.api-call-log.recorded"`
- 保持：`apiCallLogExecutor` 线程池名称不变

- [ ] **步骤 1：编写失败传播测试**

```java
@Test
void insertFailureShouldPropagateToEventDispatcher() {
    ApiCallLogMapper mapper = mock(ApiCallLogMapper.class);
    when(mapper.insert(any(ApiCallLog.class)))
            .thenThrow(new RuntimeException("数据库不可用"));
    CallLogListener listener = new CallLogListener(mapper);

    assertThatThrownBy(() -> listener.saveApiCallLog(new ApiCallLog()))
            .isInstanceOf(RuntimeException.class)
            .hasMessageContaining("数据库不可用");
}
```

同时反射验证 `executor="apiCallLogExecutor"`、`group="open.api-call-log"`。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-apps/md-gateway/sop-gateway-server -am test -Dtest=CallLogListenerTest
```

预期：旧实现吞掉异常，断言失败。

- [ ] **步骤 3：修改事件和监听**

`CallLogEvent` 增加 `@MdpEventDefinition` 并实现 `MdpEvent<ApiCallLog>`，保留 `getSource()`。

`CallLogListener` 改为：

```java
@MdpEventListener(
        eventType = OpenEventTypes.API_CALL_LOG_RECORDED,
        version = 1,
        payloadType = ApiCallLog.class,
        group = "open.api-call-log",
        executor = "apiCallLogExecutor")
public void saveApiCallLog(ApiCallLog source) {
    apiCallLogMapper.insert(source);
}
```

删除方法内部的 try-catch，让统一分发器记录失败并执行本地重试。类上不再需要 `@Slf4j`。

`RouteServiceImpl` 已有 `@Resource` 字段注入风格，增加：

```java
@Resource
private EventPublisher eventPublisher;
```

将 finally 中的 `SpringUtil.publishEvent` 替换为 `eventPublisher.publish`，保留原有 try-catch 和“发布失败不影响响应”的注释。

- [ ] **步骤 4：运行测试**

运行同一测试命令，预期通过。

## 任务 12：实现 Kafka 运输

**文件：**

- 创建：`mdp-base/md-event/md-event-kafka-impl/pom.xml`
- 创建：`mdp-base/md-event/md-event-kafka-impl/src/main/java/top/mddata/base/event/kafka/KafkaEventProperties.java`
- 创建：`mdp-base/md-event/md-event-kafka-impl/src/main/java/top/mddata/base/event/kafka/KafkaEventTransport.java`
- 创建：`mdp-base/md-event/md-event-kafka-impl/src/main/java/top/mddata/base/event/kafka/KafkaEventAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-kafka-impl/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 测试：`mdp-base/md-event/md-event-kafka-impl/src/test/java/top/mddata/base/event/kafka/KafkaEventTransportTest.java`

**接口：**

- 消费：`EventTransport`、`EventSerializer`、`EventProperties`、`EventSubscription`
- 产出：`type()="kafka"`、`remote()=true`
- 配置：`mdp.event.kafka.topic`，默认 `mdp-events`；`mdp.event.kafka.send-timeout`，默认 `10s`
- 复用：Spring Boot 现有 `spring.kafka.*` 配置，不新增地址或密码配置

- [ ] **步骤 1：编写发送测试**

```java
@Test
void sendShouldUseAggregateIdAsKeyAndKeepEventHeadersInBody() throws Exception {
    KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
    when(template.send(anyString(), any(), anyString()))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    KafkaEventTransport transport = new KafkaEventTransport(
            template, mock(KafkaProperties.class), new EventSerializer(),
            new EventProperties(), properties());

    transport.send(envelope("event-1", "console.msg-send.requested", "99"));

    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(template).send(eq("mdp-events"), eq("99"), body.capture());
    EventEnvelope decoded = new EventSerializer()
            .deserialize(body.getValue().getBytes(StandardCharsets.UTF_8));
    assertThat(decoded.eventId()).isEqualTo("event-1");
}
```

另写 `type/remote` 测试和非匹配 `eventType` 消息过滤测试。

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-kafka-impl -am test -Dtest=KafkaEventTransportTest
```

预期：模块或 Kafka 运输类不存在。

- [ ] **步骤 3：实现发送与消费容器**

POM 依赖 `md-event-core` 和 `org.springframework.kafka:spring-kafka`，测试使用 `spring-boot-starter-test`。

`KafkaEventProperties` 使用 `@ConfigurationProperties(prefix = "mdp.event.kafka")`。

`send`：

```java
String body = new String(serializer.serialize(envelope), StandardCharsets.UTF_8);
kafkaTemplate.send(properties.getTopic(), envelope.aggregateId(), body)
        .get(kafkaProperties.getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
```

这里的 `kafkaProperties` 是本任务新增的 `KafkaEventProperties`，不是 Spring Boot 的 `KafkaProperties`；构造器同时保留 Spring Boot `KafkaProperties` 用于消费者配置。实现时将两个参数分别命名为 `eventKafkaProperties` 与 `springKafkaProperties`，避免类型混淆。

`start`：

1. 调用 `springKafkaProperties.buildConsumerProperties()`；
2. 强制设置 `ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG` 和 `VALUE_DESERIALIZER_CLASS_CONFIG` 为 `StringDeserializer`；
3. 创建 `DefaultKafkaConsumerFactory<String, String>`；
4. 使用 `ContainerProperties(eventKafkaProperties.getTopic())`，设置 `groupId=subscription.group()`、`AckMode.RECORD`；
5. `ConcurrentMessageListenerContainer` 的并发度取 `eventProperties.consumer(group).getConcurrency()`；
6. 使用 `DefaultErrorHandler`、`FixedBackOff` 和 `DeadLetterPublishingRecoverer` 配置重试与 `.DLT`；
7. 监听器将 record value 反序列化为 `EventEnvelope`，只处理与当前订阅 `eventType/version` 完全一致的消息，其余消息直接返回并提交位点；
8. 调用 `container.start()` 并保存到 `stop()` 可关闭的列表。

同一 `group` 只能绑定一个 `eventType/version` 已由核心注册表保证，因此共享 Topic 中其他事件被过滤不会造成同组其他监听器漏消费。

自动配置在 classpath 存在 `KafkaTemplate` 时注册 `KafkaEventTransport`，不检查 `mdp.event.transport`，确保“只引入一个实现时自动选择”。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期通过。真实 Kafka 重投和 DLT 不在本步骤声称已验证。

---

## 任务 13：实现 RabbitMQ 运输

**文件：**

- 创建：`mdp-base/md-event/md-event-rabbit-impl/pom.xml`
- 创建：`mdp-base/md-event/md-event-rabbit-impl/src/main/java/top/mddata/base/event/rabbit/RabbitEventProperties.java`
- 创建：`mdp-base/md-event/md-event-rabbit-impl/src/main/java/top/mddata/base/event/rabbit/RabbitEventTransport.java`
- 创建：`mdp-base/md-event/md-event-rabbit-impl/src/main/java/top/mddata/base/event/rabbit/RabbitEventAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-rabbit-impl/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 测试：`mdp-base/md-event/md-event-rabbit-impl/src/test/java/top/mddata/base/event/rabbit/RabbitEventTransportTest.java`

**接口：**

- 产出：`type()="rabbit"`、`remote()=true`
- 配置：`mdp.event.rabbit.exchange=mdp.events`、`mdp.event.rabbit.dead-letter-exchange=mdp.events.dlx`
- 复用：Spring Boot 现有 `spring.rabbitmq.*` 配置

- [ ] **步骤 1：编写发送与资源命名测试**

```java
@Test
void sendShouldRouteByOriginalEventType() {
    RabbitTemplate template = mock(RabbitTemplate.class);
    RabbitEventTransport transport = transport(template, mock(ConnectionFactory.class));

    transport.send(envelope("event-1", "console.msg-send.requested", "99"));

    verify(template).convertAndSend(
            eq("mdp.events"), eq("console.msg-send.requested"), anyString());
}

@Test
void queueNameShouldBeStableForConsumerGroup() {
    assertThat(RabbitEventTransport.queueName("console.msg-send"))
            .isEqualTo("mdp.event.queue.console.msg-send");
    assertThat(RabbitEventTransport.deadLetterQueueName("console.msg-send"))
            .isEqualTo("mdp.event.queue.console.msg-send.dlq");
}
```

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-rabbit-impl -am test -Dtest=RabbitEventTransportTest
```

预期：模块或 Rabbit 运输类不存在。

- [ ] **步骤 3：实现**

POM 依赖 `md-event-core`、`spring-boot-starter-amqp` 和测试依赖。

`send` 将序列化后的 envelope 转为 UTF-8 字符串，调用：

```java
rabbitTemplate.convertAndSend(properties.getExchange(), envelope.eventType(), body);
```

`start` 为每个订阅声明：

- 主 Topic Exchange：`mdp.events`；
- 主队列：`mdp.event.queue.{group}`；
- 主队列绑定 routing key：`eventType`；
- 死信 Exchange：`mdp.events.dlx`；
- 死信队列：主队列名 + `.dlq`；
- 主队列参数：`x-dead-letter-exchange`、`x-dead-letter-routing-key=主队列名`；
- 死信队列以主队列名作为 routing key 绑定到死信 Exchange。

使用 `RabbitAdmin` 声明上述资源。`SimpleMessageListenerContainer` 设置：

```java
container.setConnectionFactory(connectionFactory);
container.setQueueNames(queueName(subscription.group()));
container.setConcurrentConsumers(consumer.getConcurrency());
container.setDefaultRequeueRejected(false);
container.setMessageListener((Message message) -> {
    EventEnvelope envelope = serializer.deserialize(message.getBody());
    if (matches(subscription, envelope)) {
        handler.handle(envelope);
    }
});
```

重试 Advice 使用 `RetryInterceptorBuilder.stateless()`：

- `maxAttempts(consumer.getMaxAttempts())`；
- `backOffOptions(initialBackoff.toMillis(), multiplier, maxBackoff.toMillis())`；
- `recoverer(new RejectAndDontRequeueRecoverer())`；
- 重试耗尽后拒绝且不重新入队，由 Broker 根据队列参数进入死信队列。

在 `EventProperties.Consumer` 中补充 `maxBackoff`，默认 `30s`，并确保任务 3 的配置测试覆盖该默认值。

`stop` 停止并清空容器。自动配置在 classpath 存在 `RabbitTemplate` 时注册。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期通过。真实 Rabbit 重试和死信交换需在 Broker 环境验证。

---

## 任务 14：实现 RocketMQ 运输

**文件：**

- 修改：`mdp-parent/pom.xml`，增加 `<rocketmq-client.version>5.5.1</rocketmq-client.version>`
- 创建：`mdp-base/md-event/md-event-rocketmq-impl/pom.xml`
- 创建：`mdp-base/md-event/md-event-rocketmq-impl/src/main/java/top/mddata/base/event/rocketmq/RocketmqEventProperties.java`
- 创建：`mdp-base/md-event/md-event-rocketmq-impl/src/main/java/top/mddata/base/event/rocketmq/RocketmqEventTransport.java`
- 创建：`mdp-base/md-event/md-event-rocketmq-impl/src/main/java/top/mddata/base/event/rocketmq/RocketmqEventAutoConfiguration.java`
- 创建：`mdp-base/md-event/md-event-rocketmq-impl/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 测试：`mdp-base/md-event/md-event-rocketmq-impl/src/test/java/top/mddata/base/event/rocketmq/RocketmqEventTransportTest.java`

**接口：**

- 产出：`type()="rocketmq"`、`remote()=true`
- 配置：`mdp.event.rocketmq.name-server`（无默认值）、`topic=mdp-events`、`producer-group=mdp-event-producer`、`send-timeout=10s`
- 复用：不引入 `rocketmq-spring-boot-starter`，避免其 Spring 版本与当前 Boot 3.5 体系发生传递依赖冲突

- [ ] **步骤 1：编写消息构造测试**

```java
@Test
void messageShouldContainNormalizedTagAndAggregateKey() {
    RocketmqEventTransport transport = transport(new EventProperties(), properties());
    EventEnvelope envelope = envelope("event-1", "console.msg-send.requested", "99");

    Message message = transport.toMessage(envelope);

    assertThat(message.getTopic()).isEqualTo("mdp-events");
    assertThat(message.getTags()).isEqualTo("console_msg_send_requested");
    assertThat(message.getKeys()).isEqualTo("99");
    assertThat(new String(message.getBody(), StandardCharsets.UTF_8)).contains("event-1");
}

@Test
void blankNameServerShouldFailWithConfigurationHint() {
    RocketmqEventProperties properties = properties();
    properties.setNameServer(" ");

    assertThatThrownBy(() -> transport(new EventProperties(), properties).checkNameServer())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("mdp.event.rocketmq.name-server");
}
```

- [ ] **步骤 2：运行并确认失败**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-rocketmq-impl -am test -Dtest=RocketmqEventTransportTest
```

预期：模块或 RocketMQ 运输类不存在。

- [ ] **步骤 3：实现生产者与消费者**

POM 使用：

```xml
<dependency>
    <groupId>org.apache.rocketmq</groupId>
    <artifactId>rocketmq-client</artifactId>
    <version>${rocketmq-client.version}</version>
</dependency>
```

`RocketmqEventTransport` 在首次发送时懒创建并启动 `DefaultMQProducer`，构造函数不连接 NameServer。`send` 调用：

```java
SendResult result = producer.send(toMessage(envelope), sendTimeout.toMillis());
if (result.getSendStatus() != SendStatus.SEND_OK) {
    throw new IllegalStateException("RocketMQ 事件发送状态异常，eventId="
            + envelope.eventId() + "，status=" + result.getSendStatus());
}
```

`toMessage` 使用：

```java
new Message(properties.getTopic(), tag(envelope.eventType()),
        envelope.aggregateId(), serializer.serialize(envelope));
```

`tag` 将非字母、数字、下划线和连字符统一替换为 `_`，订阅和发送使用同一方法。

`start` 创建 `DefaultMQPushConsumer(subscription.group())`：

- 设置 `nameServer`；
- `subscribe(topic, tag(eventType))`；
- 并发线程数取 `consumer.getConcurrency()`；
- `maxReconsumeTimes=Math.max(0, consumer.getMaxAttempts() - 1)`；
- 注册 `MessageListenerConcurrently`；
- 反序列化后匹配 eventType/version，成功返回 `CONSUME_SUCCESS`，异常记录 eventId/group 后返回 `RECONSUME_LATER`；
- 启动 consumer 并保存，`stop` 调用 `shutdown()`。

RocketMQ 达到最大重投次数后进入原生死信队列。具体重投次数和死信 Topic 以测试环境 Broker 版本为准，需要人工验证。

自动配置在 classpath 存在 `DefaultMQProducer` 时注册 Bean。

- [ ] **步骤 4：运行测试并确认通过**

运行同一命令，预期通过。执行 `mvn -pl mdp-base/md-event/md-event-rocketmq-impl -am dependency:tree`，确认没有引入 Spring Boot 2.x 或旧 `spring-data-redis` 传递依赖；若出现，立即排除并记录原因。

---

## 任务 15：Server 装配、全量回归与验收

**文件：**

- 修改以下 8 个 Server POM，默认加入 `md-event-spring-impl`：
  - `mdp-apps/md-server/boot-server/pom.xml`
  - `mdp-apps/md-server/worker-server/pom.xml`
  - `mdp-apps/md-console/console-server/pom.xml`
  - `mdp-apps/md-workbench/workbench-server/pom.xml`
  - `mdp-apps/md-open/open-server/pom.xml`
  - `mdp-apps/md-api/api-server/pom.xml`
  - `mdp-apps/md-gateway/sop-gateway-server/pom.xml`
  - `mdp-apps/md-gateway/inner-gateway-server/pom.xml`
- 修改：`docs/superpowers/specs/2026-12-13-event-transport-design.md`，仅在实施发现实际行为偏差时补充“实施差异”，不得删除已确认的安全边界
- 测试：各 Server 的 `src/test` 中现有启动与契约测试

**接口：**

- 产出：每个 Server 在单机模式下都有且仅有一个默认事件运输实现
- 保持：`md-all-boot`、`md-all-cloud` 不传递任何具体事件实现

- [ ] **步骤 1：给每个 Server 增加默认实现**

在 8 个 POM 的 `<dependencies>` 中加入：

```xml
<dependency>
    <groupId>top.mddata.base</groupId>
    <artifactId>md-event-spring-impl</artifactId>
</dependency>
```

某个 Server 如果经启动扫描确认没有任何事件发布或监听，仍可保留该实现，因为它可能通过 `md-log-starter` 发布操作日志；不得为了减少依赖而在未验证时移除。

切换 MQ 时，在同一 Server 中用 `md-event-kafka-impl`、`md-event-rabbit-impl` 或 `md-event-rocketmq-impl` 替换 `md-event-spring-impl`，并增加：

```xml
<dependency>
    <groupId>top.mddata.base</groupId>
    <artifactId>md-event-idempotent-redis</artifactId>
</dependency>
```

本期不把三种 MQ 实现同时加入所有 Server。

- [ ] **步骤 2：执行事件模块全部测试**

运行：

```bash
mvn -pl mdp-base/md-event/md-event-api,mdp-base/md-event/md-event-core,\
mdp-base/md-event/md-event-spring-impl,mdp-base/md-event/md-event-idempotent-redis,\
mdp-base/md-event/md-event-kafka-impl,mdp-base/md-event/md-event-rabbit-impl,\
mdp-base/md-event/md-event-rocketmq-impl -am test
```

预期：全部测试通过。若 `-Dtest` 之前限制过测试类，本步骤不得继续沿用该参数。

- [ ] **步骤 3：执行业务模块回归**

运行：

```bash
mvn -pl mdp-apps/md-console/console-service,mdp-apps/md-workbench/workbench-service,\
mdp-apps/md-workbench/workbench-web,mdp-apps/md-gateway/sop-gateway-server,\
mdp-apps/md-server/worker-server,mdp-base/md-log-starter -am test
```

预期：相关模块 `BUILD SUCCESS`。若现有测试依赖真实数据库、Redis 或外部环境而失败，必须记录具体失败类和原因，不得把环境失败描述为代码通过。

- [ ] **步骤 4：执行静态检查与残留检索**

运行：

```bash
mvn checkstyle:check
```

预期：`BUILD SUCCESS`。若全仓 checkstyle 因既有问题失败，运行变更模块的 checkstyle，并区分新增违规与历史违规。

执行：

```bash
git grep -n 'SpringUtil.publishEvent' -- '*.java' || true
git grep -n '@TransactionalEventListener' -- '*.java' || true
git grep -n '@EventListener' -- '*.java' || true
```

预期：

- 业务主代码不再出现 `SpringUtil.publishEvent`；
- `@TransactionalEventListener` 不再出现；
- 仅剩 `MsgAutoConfiguration` 对 `ContextRefreshedEvent` 的 `@EventListener`，以及 Spring 运输内部的 `LocalEvent` 监听方法。

再执行：

```bash
git status --short
rtk proxy git diff --name-only
```

逐项核对变更文件，确认没有 yml 中间件凭证变更、没有删除旧事件类、没有执行 Git 提交。

- [ ] **步骤 5：真实环境验收清单**

在具备对应中间件的测试环境逐项验证，不使用生产凭证，不把连接信息写入文档：

1. Spring：启动 `boot-server`，执行登录、发送站内信、触发操作日志和网关调用日志，确认原有业务行为正常。
2. 事务：构造消息任务保存后回滚，确认没有发送；正常提交后确认只发送一次。
3. Kafka：先启动消费者，再切换生产者；验证同组多实例竞争、不同组各收到一份、重试进入 DLT。
4. RabbitMQ：验证队列和 binding 自动声明、同组竞争、重试耗尽后进入死信队列。
5. RocketMQ：验证 Tag 过滤、消费组竞争、失败重投和达到上限后的死信行为；核对客户端与 Broker 版本兼容性。
6. Redis：重复投递同一 `eventId + group` 不重复执行业务；模拟处理异常后允许重试；模拟 PROCESSING 租约过期后可重新消费。
7. 消息防重：同时触发即时事件和 PowerJob，验证同一个 `msgTaskId` 不会并发调用外部渠道；模拟渠道异常后任务 FAIL 状态和接口日志仍已提交，并可重试。
8. 安全：检查应用日志不含完整事件 payload、context、Token 或 `tokenInfo`；确认 Broker 已启用访问控制和传输加密。

每项记录服务版本、中间件版本、验证结果和失败原因。未执行的项目明确标记“未验证”，不得视为通过。

---

## 规格覆盖对照

| 设计要求 | 对应任务 |
|---|---|
| 单一 `md-event-api`，业务模块最小依赖 | 1、8、9、10、11 |
| Server 选择实现 POM，`md-all` 不传递实现 | 1、15 |
| 统一信封、版本和禁止类名反序列化 | 2、3 |
| 三种发布阶段及无事务 fail fast | 4 |
| 完整上下文恢复与清理 | 5、10 |
| 本地异步、重试与统一失败日志 | 5、6 |
| Redis PROCESSING/SUCCESS 防重窗口 | 7 |
| 消息结果、事务提交和任务级防重 | 8 |
| 四类业务事件与 22 个发布点迁移 | 8、9、10、11 |
| Kafka 实现、消费组、重试和 DLT | 12 |
| RabbitMQ 实现、重试和死信 | 13 |
| RocketMQ 实现、重投和死信 | 14 |
| Server 默认装配和回归 | 15 |
| 不迁移容器事件与开放平台事务回调 | 全局约束、15 |
| 敏感载荷原样传输但禁止打印 | 全局约束、4、15 |

## 计划自检结论

- 已覆盖设计文档中的模块、API、事务、上下文、重试、幂等、消息防重、三种 MQ、上线与测试要求。
- 类型名称统一为 `MdpEventDefinition`、`MdpEventListener`、`EventPublisher`、`EventTransport`、`EventConsumeGuard`、`MsgTaskSendResult`。
- 计划中的所有 Git 步骤均替换为工作区检查，符合禁止提交和推送的项目规则。
- 真实 Broker 行为单独列为环境验收，不以 mock 测试替代。

