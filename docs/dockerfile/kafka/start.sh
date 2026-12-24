#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"
ENV_EXAMPLE="$SCRIPT_DIR/.env.example"
CONTAINER_NAME="tool_kafka"
UI_CONTAINER_NAME="tool_kafka_ui"
KAFKA_HOSTNAME="lamp_kafka"
NETWORK_NAME="lamp_mq_network"
JAAS_TEMPLATE="$SCRIPT_DIR/broker_jaas.conf.template"
JAAS_FILE="$SCRIPT_DIR/conf/broker_jaas.conf"
CLIENT_PROPERTIES="$SCRIPT_DIR/conf/client.properties"

fail() {
    echo "错误：$*" >&2
    exit 1
}

require_var() {
    local name="$1"
    [ -n "${!name:-}" ] || fail "请在 $ENV_FILE 中设置 $name"
}

load_env() {
    if [ ! -f "$ENV_FILE" ]; then
        [ -f "$ENV_EXAMPLE" ] || fail "缺少环境变量模板 $ENV_EXAMPLE"
        cp "$ENV_EXAMPLE" "$ENV_FILE"
        chmod 600 "$ENV_FILE"
        echo "已从模板创建 ${ENV_FILE}，使用本地开发默认配置"
    fi
    chmod 600 "$ENV_FILE"
    # shellcheck disable=SC1090
    source "$ENV_FILE"
    if [ -f "$SCRIPT_DIR/acl.env" ]; then
        # shellcheck disable=SC1090
        source "$SCRIPT_DIR/acl.env"
    fi
    require_var KAFKA_IMAGE
    require_var KAFKA_USERNAME
    require_var KAFKA_PASSWORD
    require_var KAFKA_CLUSTER_ID
    DATA_DIR="${KAFKA_DATA_DIR:-$HOME/data/docker-data/kafka-data}"
    KAFKA_HEAP_OPTS="${KAFKA_HEAP_OPTS:--Xms512m -Xmx512m}"
    KAFKA_UI_IMAGE="${KAFKA_UI_IMAGE:-kafbat/kafka-ui:v1.5.1}"

    if [[ ! "$KAFKA_USERNAME" =~ ^[A-Za-z0-9_.-]+$ ]]; then
        fail "KAFKA_USERNAME 只能包含字母、数字、下划线、点和横线"
    fi
}

check_docker() {
    docker info >/dev/null 2>&1 \
        || fail "Docker 未启动或当前用户无权访问，请先启动 Docker Desktop"
}

remove_container() {
    local name="$1"
    if docker ps -a --format '{{.Names}}' | grep -Fxq "$name"; then
        echo "停止旧容器 $name ..."
        docker stop --time 30 "$name" >/dev/null
        docker rm "$name" >/dev/null
    fi
}

remove_old_containers() {
    remove_container "$CONTAINER_NAME"
    remove_container "$UI_CONTAINER_NAME"
}

check_port() {
    local port="$1"
    if command -v lsof >/dev/null 2>&1 \
        && lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        fail "宿主端口 $port 仍被其他进程占用，请先释放该端口"
    fi
}

escape_jaas() {
    local value="$1"
    value="${value//\\/\\\\}"
    value="${value//\"/\\\"}"
    printf '%s' "$value"
}

render_config() {
    local template rendered user password
    [ -f "$JAAS_TEMPLATE" ] || fail "缺少 JAAS 模板 $JAAS_TEMPLATE"
    mkdir -p "$SCRIPT_DIR/conf"

    user="$(escape_jaas "$KAFKA_USERNAME")"
    password="$(escape_jaas "$KAFKA_PASSWORD")"
    template="$(<"$JAAS_TEMPLATE")"
    rendered="${template//\$\{KAFKA_USERNAME\}/$user}"
    rendered="${rendered//\$\{KAFKA_PASSWORD\}/$password}"

    (
        umask 077
        printf '%s\n' "$rendered" > "$JAAS_FILE"
        printf 'security.protocol=SASL_PLAINTEXT\nsasl.mechanism=PLAIN\n' > "$CLIENT_PROPERTIES"
    )
    chmod 600 "$JAAS_FILE" "$CLIENT_PROPERTIES"
}

prepare() {
    mkdir -p "$DATA_DIR"
    docker network inspect "$NETWORK_NAME" >/dev/null 2>&1 \
        || docker network create "$NETWORK_NAME" >/dev/null
}

start_container() {
    docker run -d \
        --name "$CONTAINER_NAME" \
        --hostname "$KAFKA_HOSTNAME" \
        --network "$NETWORK_NAME" \
        --network-alias "$KAFKA_HOSTNAME" \
        --restart=always \
        -p 9092:9092 \
        -e KAFKA_NODE_ID=1 \
        -e KAFKA_PROCESS_ROLES=broker,controller \
        -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP='CONTROLLER:PLAINTEXT,SASL_PLAINTEXT:SASL_PLAINTEXT,SASL_PLAINTEXT_HOST:SASL_PLAINTEXT' \
        -e KAFKA_LISTENERS='CONTROLLER://:29093,SASL_PLAINTEXT://:19092,SASL_PLAINTEXT_HOST://:9092' \
        -e KAFKA_ADVERTISED_LISTENERS="SASL_PLAINTEXT://$KAFKA_HOSTNAME:19092,SASL_PLAINTEXT_HOST://localhost:9092" \
        -e KAFKA_CONTROLLER_QUORUM_VOTERS="1@$KAFKA_HOSTNAME:29093" \
        -e KAFKA_INTER_BROKER_LISTENER_NAME=SASL_PLAINTEXT \
        -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
        -e KAFKA_SASL_ENABLED_MECHANISMS=PLAIN \
        -e KAFKA_SASL_MECHANISM_INTER_BROKER_PROTOCOL=PLAIN \
        -e KAFKA_OPTS="-Djava.security.auth.login.config=/etc/kafka/secrets/broker_jaas.conf" \
        -e KAFKA_AUTO_CREATE_TOPICS_ENABLE=true \
        -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
        -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 \
        -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 \
        -e KAFKA_SHARE_COORDINATOR_STATE_TOPIC_REPLICATION_FACTOR=1 \
        -e KAFKA_SHARE_COORDINATOR_STATE_TOPIC_MIN_ISR=1 \
        -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 \
        -e KAFKA_LOG_DIRS=/var/lib/kafka/data \
        -e KAFKA_HEAP_OPTS="$KAFKA_HEAP_OPTS" \
        -e CLUSTER_ID="$KAFKA_CLUSTER_ID" \
        -e TZ=Asia/Shanghai \
        -v "$DATA_DIR:/var/lib/kafka/data" \
        -v "$SCRIPT_DIR/conf:/etc/kafka/secrets:ro" \
        "$KAFKA_IMAGE" >/dev/null
}

container_running() {
    [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER_NAME" 2>/dev/null || echo false)" = "true" ]
}

wait_ready() {
    echo "等待 Kafka 完成 KRaft 初始化并通过 SASL 认证..."
    for _ in $(seq 1 60); do
        if docker exec "$CONTAINER_NAME" /opt/kafka/bin/kafka-topics.sh \
            --bootstrap-server localhost:9092 \
            --command-config /etc/kafka/secrets/client.properties \
            --list >/dev/null 2>&1; then
            return 0
        fi
        if ! container_running; then
            fail "Kafka 容器已退出，请执行 docker logs $CONTAINER_NAME 查看原因"
        fi
        sleep 2
    done
    fail "Kafka 在 120 秒内未就绪，请执行 docker logs $CONTAINER_NAME 查看原因"
}

start_ui() {
    local jaas_config="org.apache.kafka.common.security.plain.PlainLoginModule required username=\"$KAFKA_USERNAME\" password=\"$KAFKA_PASSWORD\";"
    docker run -d \
        --name "$UI_CONTAINER_NAME" \
        --hostname "$UI_CONTAINER_NAME" \
        --network "$NETWORK_NAME" \
        --restart=always \
        -p 8181:8080 \
        -e KAFKA_CLUSTERS_0_NAME=local \
        -e KAFKA_CLUSTERS_0_BOOTSTRAPSERVERS="$KAFKA_HOSTNAME:19092" \
        -e KAFKA_CLUSTERS_0_PROPERTIES_SECURITY_PROTOCOL=SASL_PLAINTEXT \
        -e KAFKA_CLUSTERS_0_PROPERTIES_SASL_MECHANISM=PLAIN \
        -e KAFKA_CLUSTERS_0_PROPERTIES_SASL_JAAS_CONFIG="$jaas_config" \
        -e TZ=Asia/Shanghai \
        "$KAFKA_UI_IMAGE" >/dev/null
}

wait_ui_ready() {
    echo "等待 Kafka UI 就绪..."
    for _ in $(seq 1 45); do
        local code
        code="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 3 \
            http://localhost:8181/ 2>/dev/null || true)"
        case "$code" in
            200|302) return 0 ;;
        esac
        if ! container_running "$UI_CONTAINER_NAME"; then
            fail "Kafka UI 容器已退出，请执行 docker logs $UI_CONTAINER_NAME 查看原因"
        fi
        sleep 2
    done
    fail "Kafka UI 未在预期时间内就绪，请执行 docker logs $UI_CONTAINER_NAME 查看原因"
}

main() {
    check_docker
    load_env
    render_config
    remove_old_containers
    check_port 9092
    check_port 8181
    prepare
    start_container
    wait_ready
    start_ui
    wait_ui_ready
    echo "Kafka 已启动：localhost:9092，协议 SASL_PLAINTEXT，机制 PLAIN"
    echo "Kafka UI 已启动：http://localhost:8181"
}

main "$@"
