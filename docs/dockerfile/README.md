# 本地消息中间件 Docker 环境

> ⚠️ **仅限本地开发测试使用。** 测试和生产环境务必修改下文章节列出的账号、密码、AK/SK 等凭证，并同步修改代码中的对应配置。禁止直接使用本目录的默认凭证部署到测试或生产环境。

本目录包含 Kafka、RabbitMQ、RocketMQ 的单机开发环境，适用于 macOS、Linux，以及 Windows 的 WSL2 / Git Bash。

## 前置条件

- 已启动 Docker Desktop 或可用的 Docker Engine。
- 可以执行 Bash 脚本：
  - macOS / Linux：直接使用终端。
  - Windows：使用 WSL2 或 Git Bash，并确保 Docker Desktop 已启用对应环境的集成。
- 端口未被占用：`5672`、`15672`、`9092`、`8181`、`9876`、`10909`、`10911`、`8180`。

## 可修改的配置

修改后通常需要重跑对应目录的 `./start.sh` 重建容器，并重启 BootServer 使代码配置生效。

### 通用配置

| 配置项 | 所在文件 | 说明 |
|---|---|---|
| 镜像名称/版本 | 各组件 `.env` 的 `*_IMAGE` | 可改为私有仓库地址 |
| 数据目录 | `KAFKA_DATA_DIR`、`RABBITMQ_DATA_DIR`、`ROCKETMQ_STORE_DIR` | 默认 `$HOME/data/docker-data/...` |
| JVM 内存 | `KAFKA_HEAP_OPTS`、`ROCKETMQ_*_HEAP` | 本地资源受限时调整 |
| RocketMQ Broker IP | `ROCKETMQ_BROKER_IP` | 局域网/WSL 环境建议显式设置为本机 IP |
| 宿主端口 | 各 `start.sh` 的 `docker run -p` | 修改后需同步修改代码中的连接地址 |

### Kafka

- `kafka/.env`：`KAFKA_USERNAME`、`KAFKA_PASSWORD`、`KAFKA_DATA_DIR`、`KAFKA_IMAGE`。
- `kafka/acl.env`：启动时后加载，会覆盖 `.env` 中的同名变量；修改账号密码时两处必须同步。
- `kafka/conf/broker_jaas.conf` 由 `broker_jaas.conf.template` 渲染，一般不直接修改；如需调整 JAAS 模块，修改模板后重启。
- 代码配置：`application-dev.yml` 中 `spring.kafka.bootstrap-servers`、`spring.kafka.properties.security.protocol`、`sasl.mechanism`、`sasl.jaas.config` 的 `username/password`。

### RabbitMQ

- `rabbitmq/.env`：`RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD`、`RABBITMQ_VHOST`、`RABBITMQ_DATA_DIR`。
- 代码配置：`spring.rabbitmq.host/port/username/password/virtual-host`。
- 已初始化的 RabbitMQ 数据不会因修改 `.env` 自动更新密码；需通过管理台或 `rabbitmqctl change_password` 修改，并同步代码配置。

### RocketMQ

- `rocketmq/.env`：`ROCKETMQ_IMAGE`、`ROCKETMQ_BROKER_IP`、`ROCKETMQ_STORE_DIR`、JVM 参数。
- `rocketmq/acl.env`：`ROCKETMQ_ACCESS_KEY`、`ROCKETMQ_SECRET_KEY`。
- `rocketmq/dashboard-data/users.properties`：Dashboard 登录用户，格式 `用户名=密码,1`，`1` 表示管理员；修改后重启 Dashboard。
- `rocketmq/plain_acl.yml`：旧版 ACL 示例，当前 5.5 新认证框架不读取，仅作参考。
- 代码配置：`mdp.event.rocketmq.name-server`、`access-key`、`secret-key`。
- 已创建的 RocketMQ 用户不会因修改 `acl.env` 自动更新；需使用 `mqadmin updateUser` 更新，并同步代码配置。

### 修改后的生效步骤

1. 同步修改组件配置和 `application-dev.yml`（或对应环境的配置文件）。
2. 重跑对应组件的 `./start.sh`。
3. 重启 BootServer。
4. 如修改了 RabbitMQ 已有用户或 RocketMQ 已存在的 AK/SK，还需按上述说明在 Broker 侧单独更新。

## 启动

按需进入对应目录执行，不要求三个组件同时启动。

```bash
# Kafka + Kafbat UI
cd kafka
./start.sh

# RabbitMQ + 管理台
cd ../rabbitmq
./start.sh

# RocketMQ NameServer + Broker + Dashboard
cd ../rocketmq
./start.sh
```

脚本可在任意当前目录通过绝对路径调用；数据默认保存在：

```text
$HOME/data/docker-data/
```

可通过各目录 `.env` 中的 `*_DATA_DIR` / `ROCKETMQ_STORE_DIR` 修改。

## 访问地址

| 组件 | 地址 | 说明 |
|---|---|---|
| Kafka | `localhost:9092` | `SASL_PLAINTEXT` / `PLAIN` |
| Kafbat UI | <http://localhost:8181> | 查看 Topic、消费者组和消息，默认无登录 |
| RabbitMQ AMQP | `localhost:5672` | 应用连接端口 |
| RabbitMQ 管理台 | <http://localhost:15672> | 账号见 `.env.example`，本地默认 `admin/admin` |
| RocketMQ NameServer | `localhost:9876` | Remoting 客户端 |
| RocketMQ Broker | `localhost:10911` | 同时暴露 `10909` |
| RocketMQ Dashboard | <http://localhost:8180> | 本地默认 `admin/admin` |

RocketMQ 的 AK/SK 配置位于 `rocketmq/.env`（由 `acl.env.example` 初始化），并同步到 `application-dev.yml`。不要在日志、截图或提交中泄露真实凭证。

## 首次初始化

- `.env` 不存在时，脚本会自动从 `.env.example` 复制，使用本地开发默认配置，无需手工填写。
- RocketMQ 首次启动会创建认证用户，并在 Broker 数据目录写入 `.mdp-auth-initialized` 标记。
- Dashboard 用户文件不存在时，会从 `dashboard-data/users.properties.example` 初始化。
- 已创建 RocketMQ 用户后，修改 `acl.env` 中的 AK/SK 不会自动更新已有用户密码；需要通过 `mqadmin updateUser` 修改，并同步应用配置。

## Windows / WSL 注意事项

RocketMQ Broker 需要向客户端公布一个宿主机可达的 IP。脚本会尝试自动探测 macOS/Linux 的默认网卡地址；WSL 或 Git Bash 下如果探测到的是内部虚拟网卡地址，请在 `.env` 中显式设置 Windows 宿主机的局域网 IP：

```bash
ROCKETMQ_BROKER_IP=192.168.x.x
```

也可以临时通过环境变量传入：

```bash
ROCKETMQ_BROKER_IP=192.168.x.x ./start.sh
```

## 停止

仅停止容器，不删除数据：

```bash
docker stop tool_kafka tool_kafka_ui
docker stop tool_rabbitmq
docker stop tool_rocketmq_dashboard tool_rocketmq_broker tool_rocketmq_namesrv
```

## 镜像拉取

如果 Docker Hub 无法访问，请先在 Docker Desktop 中配置可用的镜像加速，或修改各目录 `.env` 中的镜像地址。不要在脚本中固定第三方私有仓库地址。

## 安全说明

本目录中的默认账号、密码和 AK/SK **仅用于本机开发**，禁止用于测试、生产或暴露到公网。

- 按团队约定，`.env`、`acl.env`、`plain_acl.yml` 和 `dashboard-data/users.properties` 等本地开发文件会随仓库提交，方便其他开发者直接启动；这些值仍然只能用于本地开发。
- 测试和生产环境必须更换全部账号、密码、AK/SK，并通过配置中心、环境变量或密钥管理服务注入，同时同步修改代码中对应环境的配置。
- 仅 `conf/broker.runtime.conf` 因包含当前机器 IP 而继续忽略，它由启动脚本自动生成。
- Docker 端口默认绑定所有网卡，局域网内其他机器可能访问这些服务；如需仅限本机，可将端口映射改为 `127.0.0.1:<宿主端口>:<容器端口>`。
