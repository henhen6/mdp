# 统一事件传输机制设计

- 日期：2026-12-13
- 状态：已与需求方确认，待书面审阅
- 范围：现有 Spring 业务事件的统一发布、订阅与可切换运输实现

## 1. 背景与调研结论

项目当前有 4 类需要迁移的业务事件，共 22 个主代码发布点：

| 事件 | 主要发布点 | 当前监听方式 | 业务作用 |
|---|---|---|---|
| `LoginEvent` | 登录策略、认证服务、SSO/OAuth2 控制器等 18 处 | `@Async + @EventListener` | 登录日志、密码错误次数处理 |
| `SysLogEvent` | `SysLogAspect.java:301` | `@Async + @EventListener` | 操作日志输出或落库 |
| `CallLogEvent` | `RouteServiceImpl.java:129` | `@Async("apiCallLogExecutor") + @EventListener` | 网关 API 调用日志 |
| `MsgSendEvent` | `MsgTaskServiceImpl.java:203、297` | `@Async + @TransactionalEventListener` | 事务提交后异步发送消息 |

现状存在以下问题：

1. 发布方统一通过 `SpringUtil.publishEvent` 静态调用，业务代码与 Spring 工具类及测试静态 mock 耦合。
2. 事件继承 `ApplicationEvent`，只携带 `source`，缺少事件 ID、版本、来源和统一上下文，不适合直接跨进程传输。
3. 只有 `MsgSendEvent` 明确使用事务提交后监听，其他事件的发布时机依赖各自业务调用位置。
4. 本地事件无法跨服务传播，也不能通过消费组实现集群竞争消费。
5. 当前没有统一的消费重试、防重窗口、失败日志和死信处理。
6. 项目 `pom.xml` 中尚未接入 Kafka、RabbitMQ、RocketMQ 客户端。

以下场景不纳入迁移：

- `MsgAutoConfiguration.java:25-28` 对 `ContextRefreshedEvent` 的监听属于 Spring 容器生命周期初始化，继续保留。
- `NotifyInfoServiceImpl.java:63、93` 和 `EventPushServiceImpl.java:104` 的 `TransactionSynchronization` 用于开放平台外部回调任务，已有数据库任务和重试扫描，继续保留。
- 开放平台 `NotifyAndEventPushFacade` 的第三方事件推送不属于内部事件总线，不在本次范围。

## 2. 目标与非目标

### 2.1 目标

1. 业务发布方和消费方只依赖单一 `md-event-api`，不依赖具体 MQ 客户端。
2. Server 启动模块按部署方式引入 Spring、Kafka、RabbitMQ 或 RocketMQ 运行时实现。
3. 支持通过配置在四种运输方式之间选择；单一实现时自动装配，多实现时显式指定。
4. 支持跨服务订阅：不同消费组各收到一份事件，同一消费组的多个实例竞争消费。
5. 明确发布端事务语义，支持立即发布、事务提交后发布以及强制要求事务。
6. 统一事件信封、事件版本、上下文传播、消费组、重试配置、失败日志和 Redis 防重窗口。
7. 保留现有四类事件的业务处理行为，并补足 MQ 重试所需的消息发送结果语义。

### 2.2 非目标

第一期不实现以下能力：

1. 不引入数据库 Outbox，不保证事务提交后 Broker 不可用时事件绝不丢失。
2. 不引入永久消费记录表，Redis 防重只保证可配置时间窗口内的幂等。
3. 不保证短信、邮件等外部渠道绝对不重复发送。
4. 不实现 Schema Registry、跨服务契约自动兼容检查和事件治理平台。
5. 不保证全局事件顺序或分布式事务，不实现事务消息。
6. 不做双写、无缝回滚和 MQ 历史事件回放。

## 3. 模块与依赖设计

### 3.1 模块结构

在 `mdp-base` 下新增 `md-event` 父模块：

```text
mdp-base/md-event/
├── md-event-api
├── md-event-core
├── md-event-spring-impl
├── md-event-kafka-impl
├── md-event-rabbit-impl
├── md-event-rocketmq-impl
└── md-event-idempotent-redis
```

职责如下：

| 模块 | 职责 |
|---|---|
| `md-event-api` | `EventPublisher`、`MdpEvent`、`@MdpEventDefinition`、`@MdpEventListener`、`PublishPhase` 等纯 API |
| `md-event-core` | 事件定义扫描、类型注册、统一信封、载荷转换、上下文恢复、分发和重试策略 |
| `md-event-spring-impl` | 本地 Spring 事件运输、本地异步执行和有限重试 |
| `md-event-kafka-impl` | Kafka 发送、消费、ACK、重试和 DLT 适配 |
| `md-event-rabbit-impl` | RabbitMQ 交换机、队列、绑定、ACK、重试和死信适配 |
| `md-event-rocketmq-impl` | RocketMQ 发送、消费组、Tag、重试和死信适配 |
| `md-event-idempotent-redis` | 基于现有 `CacheOps` 的消费状态与防重窗口实现 |

`md-event-api` 保持纯 Java，不依赖 Spring、Redis、Kafka、RabbitMQ 或 RocketMQ。`md-event-core` 只由运输实现和防重实现依赖，不出现在业务 Service 的直接 POM 中。

### 3.2 依赖管理

- `md-bom` 统一管理新增模块版本。
- `md-all-boot` 和 `md-all-cloud` 不传递具体事件运行时实现，避免 Server 的选择被聚合依赖覆盖。
- 存在事件发布或监听的业务模块直接声明 `md-event-api`。
- Server 启动模块声明一个或多个事件运行时实现。
- 启用 Redis 消费防重时，由 Server 显式声明 `md-event-idempotent-redis`。
- 单元测试只 mock `EventPublisher` 时不需要实现模块；启动完整 Spring 容器的测试在 test scope 引入 `md-event-spring-impl`。

业务模块依赖示例：

```xml
<dependency>
    <groupId>top.mddata.base</groupId>
    <artifactId>md-event-api</artifactId>
</dependency>
```

Server 依赖示例：

```xml
<dependency>
    <groupId>top.mddata.base</groupId>
    <artifactId>md-event-rabbit-impl</artifactId>
</dependency>
<dependency>
    <groupId>top.mddata.base</groupId>
    <artifactId>md-event-idempotent-redis</artifactId>
</dependency>
```

### 3.3 Server 引入规则

所有包含事件发布或监听的启动模块都必须提供事件运行时，包括但不限于：

- `boot-server`
- `worker-server`
- `console-server`
- `workbench-server`
- `open-server`
- `api-server`
- `sop-gateway-server`

`boot-server` 单机默认引入 `md-event-spring-impl`。微服务 Server 按实际 MQ 选型引入对应实现。其他包含操作日志监听或后续新增事件的 Server 按同一规则处理。

同一事件链路的参与方必须使用相同运输类型。例如 console 使用 RabbitMQ、worker 使用 Kafka 时，两者无法共同消费 `console.msg-send`。

## 4. 编程模型

### 4.1 发布方

发布方只接触 `md-event-api`：

```java
@RequiredArgsConstructor
public class MsgTaskServiceImpl {
    private final EventPublisher eventPublisher;

    public void publishSendEvent(Long msgTaskId) {
        MsgSendEventPayload payload = new MsgSendEventPayload();
        payload.setMsgTaskId(msgTaskId);
        eventPublisher.publish(new MsgSendEvent(payload));
    }
}
```

`EventPublisher` 提供两个发布入口：

```java
void publish(MdpEvent<?> event);

void publish(MdpEvent<?> event, PublishPhase phaseOverride);
```

第一个入口使用事件类上的默认阶段，第二个入口允许特殊调用点显式覆盖。覆盖调用必须在代码评审中说明原因。

### 4.2 事件定义

事件类实现 `MdpEvent<T>`，并通过 `@MdpEventDefinition` 声明类型、版本和默认发布阶段：

```java
@MdpEventDefinition(
    type = ConsoleEventTypes.MSG_SEND_REQUESTED,
    version = 1,
    phase = PublishPhase.AFTER_COMMIT_REQUIRED
)
public class MsgSendEvent implements MdpEvent<MsgSendEventPayload> {
    private final MsgSendEventPayload payload;

    public MsgSendEvent(MsgSendEventPayload payload) {
        this.payload = payload;
    }

    @Override
    public MsgSendEventPayload getPayload() {
        return payload;
    }
}
```

现有 `LoginEvent`、`SysLogEvent`、`CallLogEvent`、`MsgSendEvent` 不再继承 `ApplicationEvent`，但保留 `getSource()` 作为兼容方法，内部返回 payload。旧事件文件不物理删除。

事件类型使用稳定的小写点分编码，例如：

- `workbench.login.recorded`
- `base.sys-log.recorded`
- `open.api-call-log.recorded`
- `console.msg-send.requested`

版本从 `1` 开始。不兼容的载荷变更必须提升版本；消费者通过 `eventType + version` 注册明确的载荷类型。

### 4.3 消费方

```java
@Component
@RequiredArgsConstructor
public class MsgSendListener {

    @MdpEventListener(
        eventType = ConsoleEventTypes.MSG_SEND_REQUESTED,
        version = 1,
        payloadType = MsgSendEventPayload.class,
        group = "console.msg-send"
    )
    public void handleMsgSend(MsgSendEventPayload payload) {
        // 只保留业务处理
    }
}
```

`@MdpEventListener` 只描述消费侧信息，不包含发布事务阶段。其核心属性为：

- `eventType`：订阅的事件编码；
- `version`：订阅的事件版本，第一期四类事件均为 `1`；
- `payloadType`：载荷类型；
- `group`：消费组；
- `executor`：仅本地 Spring 运输使用的线程池名称，默认为现有 `mdAsync` 执行器；网关调用日志指定 `apiCallLogExecutor`。

消费者方法不再使用 `@EventListener`、`@TransactionalEventListener` 或 `@Async`。MQ 消费本身运行在 Broker 客户端线程中，不再叠加 Spring `@Async`。

### 4.4 消费组

现有消费组固定为：

| 事件 | 消费组 | 说明 |
|---|---|---|
| 登录事件 | `workbench.login-log` | workbench 与 boot 实例竞争消费 |
| 操作日志 | `base.sys-request-log-${mdp.log.type:LOGGER}` | LOGGER 与 DB 使用不同消费组，避免混合部署时落库和调试输出互相竞争；同类型实例同组竞争 |
| 网关调用日志 | `open.api-call-log` | sop-gateway 实例竞争消费 |
| 消息发送 | `console.msg-send` | console、worker、boot 同组竞争消费 |

新的跨服务订阅必须使用新的消费组。不同消费组各自收到一份事件，同一消费组内只有一个实例处理某条消息。

Server 可以按消费组关闭本地扫描到的订阅：

```properties
mdp.event.consumer.groups[console.msg-send].enabled=false
```

含点号的消费组名必须使用方括号；YAML 中写为 `"[console.msg-send]": { enabled: false }`。

默认开启。

## 5. 发布事务语义

事务阶段由发布端事件定义决定，不能放在 `@MdpEventListener` 上。MQ 消费端无法获知发布方事务状态，消费侧的 after-commit 配置不能保证原事务提交后才发送消息。

定义三种阶段：

```java
public enum PublishPhase {
    IMMEDIATE,
    AFTER_COMMIT_OR_IMMEDIATE,
    AFTER_COMMIT_REQUIRED
}
```

语义如下：

| 阶段 | 有事务 | 无事务 |
|---|---|---|
| `IMMEDIATE` | 立即发布，后续回滚不撤回事件 | 立即发布 |
| `AFTER_COMMIT_OR_IMMEDIATE` | 提交后发布，回滚不发布 | 立即发布 |
| `AFTER_COMMIT_REQUIRED` | 提交后发布，回滚不发布 | 抛出明确异常，禁止发布 |

现有事件的默认阶段：

| 事件 | 默认阶段 | 原因 |
|---|---|---|
| `MsgSendEvent` | `AFTER_COMMIT_REQUIRED` | 两个现有发布点均有事务，防止未来新增调用点误发 |
| `LoginEvent` | `IMMEDIATE` | 保持当前发布后异步处理的行为 |
| `SysLogEvent` | `IMMEDIATE` | 业务事务回滚或请求异常时仍需保留日志 |
| `CallLogEvent` | `IMMEDIATE` | 网关调用日志独立于业务事务 |

`afterCommit` 只保证发送时机，不保证 Broker 发送成功。嵌套事务中的“提交”指当前事务；内层提交、外层回滚时，已注册的内层 after-commit 发送不会自动撤回。

## 6. 事件信封、序列化与上下文

### 6.1 统一信封

```text
eventId
eventType
version
source
aggregateId
occurredAt
context
payload
```

- `eventId`：发布调用时生成的全局唯一 ID，MQ 重试和死信保留同一个 ID。
- `source`：发布服务名。
- `aggregateId`：业务聚合标识，用于 Kafka 分区键等场景。`MdpEvent` 默认返回 `null`；`MsgSendEvent` 返回 `msgTaskId` 的字符串形式，其余事件第一期可为空。
- `occurredAt`：事件发生时间。
- `context`：现有 `ContextUtil` 线程上下文快照。
- `payload`：事件业务载荷。

第一期不做上下文白名单。为保持现有审计和内部调用行为，发布时复制完整 `ContextUtil.getLocalMap()`，消费时通过 `ContextUtil.setLocalMap` 恢复，并在处理结束后的 `finally` 中调用 `ContextUtil.remove()`，防止线程池复用造成上下文污染。现有 MDC 处理由核心分发器统一恢复和清理；`SysLogListener` 中重复的上下文设置随迁移移除。

### 6.2 序列化规则

- 使用专用 Jackson `ObjectMapper`，注册 Java Time 模块，并保持项目现有枚举序列化行为。
- 信封中的 payload 先以 JSON 树表示，再根据 `eventType + version` 转换为注册的载荷类型。
- 禁止根据消息中的全限定类名启用多态反序列化。
- 所有共享载荷必须可独立序列化，不依赖 HttpServletRequest、ThreadLocal 或 Spring 容器对象。
- `MsgSendEventDto` 当前继承 `BaseEventVO`，其中的 `map` 不再重复进入新事件 payload。在 `console-pojo` 新增只包含 `msgTaskId` 的 `MsgSendEventPayload`，两个发布点直接使用新载荷；旧 `MsgSendEventDto` 文件保留但不再作为 MQ 载荷。
- `LoginLogDto`、`ApiCallLog`、`OptLogDTO` 已位于可共享的 pojo 或核心模块，继续作为对应 payload。

### 6.3 敏感信息口径

需求方已确认第一期保持现有审计字段和上下文恢复行为，不对 Token、`tokenInfo`、请求参数和响应体做脱敏或字段删减。

因此必须遵守：

1. 不在代码注释、异常消息和应用日志中输出事件 payload、完整 context、Token 或 `tokenInfo`。
2. 失败日志只记录 `eventId`、`eventType`、`group`、尝试次数和不含消息内容的异常摘要。
3. MQ 部署环境必须启用访问控制、传输加密和持久化数据保护。
4. 后续如需应用层字段加密或脱敏，应作为独立安全变更设计，不能在本实现中悄悄改变审计内容。

## 7. 路由、重试、失败处理与幂等

### 7.1 运输路由

- RabbitMQ：Topic Exchange 按 `eventType` 绑定，每个 `group` 使用独立队列，同组多实例竞争。
- Kafka：逻辑主题统一承载事件，消息头保存 `eventType`、`version` 和 `eventId`，以 `aggregateId` 作为分区键；消费组对应 `group`。
- RocketMQ：逻辑 Topic + Tag 区分事件类型，每个 `group` 使用独立消费组。

逻辑主题、交换机和队列名称由实现模块统一生成，不允许在业务代码中硬编码中间件地址或资源名称。

### 7.2 重试与死信

每个消费组可配置：

- 最大消费尝试次数；
- 初始退避时间；
- 退避倍数；
- 并发度；
- 是否启用死信处理。

为避免双层重试，本地 Spring 运输由核心执行有限重试；MQ 运输使用各 Broker 或客户端的原生重试能力，不再叠加核心重试循环。统一配置由各适配器映射为原生参数，因此具体次数和退避语义以所选 MQ 为准。

失败处理：

- RabbitMQ：重试耗尽后进入死信交换机和死信队列。
- Kafka：重试耗尽后进入 DLT，并保留原 `eventId`、`eventType`、`version` 和 `group` 头信息。
- RocketMQ：使用原生消费重试，达到上限后进入 RocketMQ 死信队列。
- Spring：异步线程池执行有限重试，最终失败记录 error 日志，没有 Broker 死信。

`md-event-api` 提供 `NonRetryableEventException`，业务方可用它包装明确的永久性失败；运输层识别到该异常后不进行重复尝试。渠道返回明确失败与可重试的技术异常分开处理。

### 7.3 Redis 消费防重

幂等键由以下两部分组成：

```text
eventId + consumerGroup
```

Redis Key 规范：

```text
mdp:event:consume:processing:{group}:{eventId}
mdp:event:consume:success:{group}:{eventId}
```

处理流程：

1. 先检查成功标记；存在时直接确认并跳过。
2. 使用 `SET NX PX` 抢占 `PROCESSING` 标记，默认租约 5 分钟。
3. 抢占失败说明同一事件正在处理或尚未超过租约，不执行业务，并让运输层稍后重新投递，而不是直接 ACK 丢弃。
4. 业务处理成功后写入 `SUCCESS` 标记，默认保留 7 天，再删除 `PROCESSING`。
5. 业务处理失败时删除 `PROCESSING`，允许后续重试。
6. 处理进程崩溃时，`PROCESSING` 随租约过期；租约必须大于该消费组的最长执行时间。
7. Redis 异常时不得绕过防重直接执行业务，应让消费失败并进入重试。

`SUCCESS` 过期后不保证永久幂等。Redis 数据丢失也可能导致重复消费，因此业务侧仍需状态防重。

## 8. 消息发送的专项防重与事务调整

`MsgTaskContext.execSend` 当前捕获所有异常，将任务标记为 `FAIL`、保存接口日志后正常返回；同时该方法有 `@Transactional`。如果直接在 catch 中重新抛出异常，任务状态和接口日志会随事务回滚。

第一期做以下针对性调整：

1. 新增 `MsgTaskSendResult`，包含以下三种结果：
   - `SUCCESS`
   - `BUSINESS_FAIL`
   - `RETRYABLE_ERROR`
2. `execSend` 保持现有状态更新和接口日志保存，返回处理结果，不在事务内直接抛出已捕获的发送异常。
3. `MsgSendListener` 在 `execSend` 事务提交后判断结果：
   - `SUCCESS`：确认消息；
   - `BUSINESS_FAIL`：不自动重试，确认消息并记录业务失败；
   - `RETRYABLE_ERROR`：释放任务级发送占位，然后抛出可重试异常，由 MQ 或本地重试机制处理。
4. 统一即时事件与 PowerJob 的任务级占位 Key：

   ```text
   mdp:msg:send:grab:{msgTaskId}
   ```

   将现有 `MsgTaskSendProcessor` 中的私有前缀提取为 console-service 与 worker 可共用的守卫，避免两个入口使用不同 Key 而并发发送。
5. 已存在 `SUCCESS` 状态的任务直接跳过。未获得任务占位时，事件消费稍后重试，不直接确认丢弃。
6. worker 收到 `RETRYABLE_ERROR` 时释放占位，并以不抛出异常的方式返回失败结果，确保 `FAIL` 状态和接口日志所在事务正常提交。
7. 外部渠道已接受请求但本地在更新状态前崩溃时，仍可能重复发送；这属于第一期已知的至少一次投递风险。

## 9. 配置与自动装配

配置前缀沿用 `Constants.PROJECT_PREFIX = "mdp"`：

```text
mdp.event.transport=spring|kafka|rabbit|rocketmq
```

选择规则：

1. classpath 中只有一个事件实现时自动使用该实现，`mdp.event.transport` 可省略。
2. 存在多个实现时必须配置 `mdp.event.transport`。
3. 配置指定的实现不存在时启动失败，并给出缺失模块的明确提示。
4. 没有任何实现但存在事件发布或监听时启动失败，不静默退回其他实现。
5. MQ 模式启用 Redis 防重但缺少 `CacheOps` 或 Redis 实现时启动失败；运行期 Redis 异常不得跳过防重。
6. 各 MQ 的地址、账号、密码和 Topic 等部署配置继续通过现有环境配置体系注入，不写入 Java 代码。

每个实现通过 Spring Boot `AutoConfiguration.imports` 注册，不依赖业务包扫描。

## 10. 现有代码迁移清单

1. 新增并登记 `md-event` 父模块及 7 个子模块。
2. 调整 `md-bom`，但不在 `md-all-boot`、`md-all-cloud` 中传递具体事件实现。
3. 在以下发布方模块引入 `md-event-api`：
   - `workbench-service`
   - `workbench-web`
   - `console-service`
   - `md-log-starter`
   - `sop-gateway-server`
   - 其他直接调用 `EventPublisher` 的模块
4. 将 22 个主代码发布点由 `SpringUtil.publishEvent` 改为构造函数注入 `EventPublisher`。
5. 将 4 个业务监听器改为 `@MdpEventListener`，移除原事件注解和 `@Async`。
6. 保留旧事件类和 `getSource()` 兼容方法，移除 `ApplicationEvent` 继承。
7. 将现有 mock `SpringUtil.publishEvent` 的测试改为 mock `EventPublisher`，并补充事件行为测试。
8. 在 `console-pojo` 新增消息共享载荷，更新两个消息发布点和监听器。
9. 抽取消息任务发送守卫，统一 console 事件与 worker 的占位 Key。
10. 保持 `MsgAutoConfiguration` 和开放平台事务同步回调不变。

## 11. 测试策略

遵循 TDD，先写行为测试，再实现运输适配。

### 11.1 核心与事务

- 有事务并提交后才发布；
- 事务回滚不发布；
- `AFTER_COMMIT_OR_IMMEDIATE` 在无事务时立即发布；
- `AFTER_COMMIT_REQUIRED` 在无事务时抛出明确异常；
- 默认阶段和发布点覆盖均生效；
- 事件 ID 在重试过程中保持不变；
- `eventType + version` 能正确路由到载荷类型；
- 未知类型、未知版本、缺少 group 和重复订阅定义在启动阶段失败。

### 11.2 自动配置

- 单一实现自动装配；
- 多实现未指定 transport 时失败；
- 指定实现不存在时失败；
- 缺少事件运行时但存在发布或监听时失败；
- 缺少 Redis 防重依赖时按配置明确失败；
- 本地实现不创建任何 MQ 连接。

### 11.3 Redis 防重

- 成功事件重复投递直接跳过；
- 并发抢占只有一个消费者执行；
- 失败后释放 PROCESSING；
- 处理崩溃后租约过期可重新消费；
- SUCCESS 超过保留期后的行为符合配置；
- Redis 异常时不执行业务方法。

### 11.4 消息发送专项

- 重复事件不会重复发送已成功任务；
- 即时事件与 PowerJob 使用同一任务占位；
- `SUCCESS` 任务跳过；
- `BUSINESS_FAIL` 不自动重试；
- `RETRYABLE_ERROR` 释放占位并触发重试；
- 返回发送结果时，任务 FAIL 状态和接口日志正常提交，不因异常回滚；
- 未获得任务占位时稍后重试而不是确认丢弃。

### 11.5 适配器与回归

- Kafka、RabbitMQ、RocketMQ 的发送、消费、ACK、失败和死信映射使用 mock 客户端完成单元测试；
- 覆盖登录日志、操作日志、调用日志和消息发送的现有行为；
- 更新所有静态 `SpringUtil` mock 测试；
- 运行项目现有 checkstyle。

没有真实 Broker 的环境不宣称完成真实收发验证。三种 MQ 的消费组、重投、死信和序列化兼容性必须在对应测试环境分别验证；Redis 租约和消息发送防重也需要通过集成测试或人工故障演练确认。

## 12. 上线与回退

1. 先发布包含 `md-event-api`、事件定义和监听器的业务包，但保持 `spring` 运输，验证本地事件行为。
2. 在所有相关 Server 部署所选 MQ 实现和 Redis 防重模块。
3. 先启动 MQ 消费者，建立 RabbitMQ 队列/绑定、Kafka 消费组或 RocketMQ 订阅关系。
4. 再将生产者配置切换到 MQ，避免 RabbitMQ 等 Broker 在队列尚未建立时丢弃消息。
5. 依次验证登录、操作日志、网关调用日志和消息发送，重点检查重复消费、事务回滚、重试与死信。
6. 回退时将配置切回 `spring`。切换期间已进入 MQ 的消息不会自动转为 Spring 事件，需要先检查消费积压和死信，不能假设两种运输之间可以无损回放。

## 13. 已确认的关键决策

1. 第一期做统一抽象和可切换实现，不引入 Outbox。
2. 支持跨服务订阅，不同消费组广播、同组竞争。
3. Spring、Kafka、RabbitMQ、RocketMQ 四种运输均提供实现。
4. 业务模块使用单一 `md-event-api`，Server 启动模块按需引入实现 POM。
5. 单一实现自动选择，多实现时通过配置选择。
6. 事务阶段由事件定义默认声明，发布调用可以覆盖；消费注解不负责事务阶段。
7. 第一期使用 Redis 防重窗口，不新增消费记录表。
8. console、worker、boot 共同消费 `console.msg-send`，并使用消息任务级占位防重。
9. 敏感载荷和上下文第一期保持原样传输，但禁止将其输出到日志，并由部署环境保障 MQ 安全。

## 14. 实施差异（2026-12-16）

实施过程中经用户确认，与原设计的实际偏差与补充约定如下：

1. **BUSINESS_FAIL / NON_RETRYABLE_ERROR 立即释放占位且不自动重试**：原 11.4 只约定
   `BUSINESS_FAIL` 不自动重试；实施确认业务失败与非可重试异常都在任务提交后立即释放
   任务占位，不再保留 PROCESSING 状态，也不进入任何自动重试路径。
2. **worker 移除冗余 @Transactional**：`MsgTaskSendProcessor` 所在事务边界由调用方与
   事件发布阶段控制，处理器自身的 `@Transactional` 为冗余注解，已移除。
3. **Kafka 死信 Topic 固定为 `mdp-events-dlt`**：重试耗尽或不可恢复的毒消息统一投递到
   `mdp-events-dlt`，不做按 eventType 拆分的多个死信 Topic。
4. **版本不匹配时进入死信**：RabbitMQ 对 eventType/version 不匹配、Kafka 对同 eventType
   但 version 不匹配的消息作为不可重试失败转入死信；Kafka 共享 Topic 中 eventType 不同
   属于正常路由过滤，直接提交位点，避免其他消费组的正常事件误入 DLT。
5. **RocketMQ tag 归一化冲突 fail fast**：不同 eventType 归一化后得到同一 tag 时，
   start 阶段直接失败（`RocketmqEventTransport.checkTagConflict`），禁止互相误投后被
   静默确认进死信。
6. **消费组名含点号的配置必须使用方括号**：`mdp.event.consumer.groups.<group>` 的 Map
   key 在 Spring 绑定中遇到含点号的组名会被截断，此类组名必须写成
   `mdp.event.consumer.groups.[a.b.c]` 方括号形式。
7. **发送/消费异常仅记录元数据与 errorType**：所有运输实现发送、消费、启动失败时，
   日志与异常只携带 eventId/group/errorType 等元数据，不保留原始敏感 cause
   （客户端异常 message 可能携带 payload、token 或地址凭证）。
8. **同步执行时恢复调用线程上下文**：EventProcessor 在进入时保存 ContextUtil 与 MDC
   快照，finally 中恢复原值；只有原本不存在上下文时才 remove/clear，避免
   CallerRunsPolicy 或同步运输误清发布线程的登录与链路上下文。
9. **操作日志按输出类型隔离消费组**：LOGGER 与 DB 监听组分别为
   `base.sys-request-log-LOGGER`、`base.sys-request-log-DB`，支持 `mdp.log.type`
   占位符解析，避免混合部署时两类消费者同组竞争导致入库日志随机变成调试输出。
