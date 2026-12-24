#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"
ENV_EXAMPLE="$SCRIPT_DIR/.env.example"
CONTAINER_NAME="tool_rabbitmq"
RABBITMQ_HOSTNAME="lamp_rabbitmq"
NETWORK_NAME="lamp_mq_network"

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
    require_var RABBITMQ_IMAGE
    require_var RABBITMQ_USERNAME
    require_var RABBITMQ_PASSWORD
    VHOST="${RABBITMQ_VHOST:-/}"
    DATA_DIR="${RABBITMQ_DATA_DIR:-$HOME/data/docker-data/rabbitmq-data}"
}

check_docker() {
    docker info >/dev/null 2>&1 \
        || fail "Docker 未启动或当前用户无权访问，请先启动 Docker Desktop"
}

remove_old_container() {
    if docker ps -a --format '{{.Names}}' | grep -Fxq "$CONTAINER_NAME"; then
        echo "停止旧容器 $CONTAINER_NAME ..."
        docker stop --time 30 "$CONTAINER_NAME" >/dev/null
        docker rm "$CONTAINER_NAME" >/dev/null
    fi
}

check_port() {
    local port="$1"
    if command -v lsof >/dev/null 2>&1 \
        && lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        fail "宿主端口 $port 仍被其他进程占用，请先释放该端口"
    fi
}

prepare() {
    mkdir -p "$DATA_DIR"
    if [ -d "$DATA_DIR/mnesia" ] && [ -n "$(ls -A "$DATA_DIR/mnesia" 2>/dev/null)" ]; then
        echo "提示：检测到已有 RabbitMQ 数据；.env 中的账号和密码不会覆盖已有节点凭据，本脚本不会自动改密。"
    fi
    docker network inspect "$NETWORK_NAME" >/dev/null 2>&1 \
        || docker network create "$NETWORK_NAME" >/dev/null
}

start_container() {
    docker run -d \
        --name "$CONTAINER_NAME" \
        --hostname "$RABBITMQ_HOSTNAME" \
        --network "$NETWORK_NAME" \
        --restart=always \
        -e RABBITMQ_DEFAULT_USER="$RABBITMQ_USERNAME" \
        -e RABBITMQ_DEFAULT_PASS="$RABBITMQ_PASSWORD" \
        -e RABBITMQ_DEFAULT_VHOST="$VHOST" \
        -e TZ=Asia/Shanghai \
        -p 5672:5672 \
        -p 15672:15672 \
        -v "$DATA_DIR:/var/lib/rabbitmq" \
        "$RABBITMQ_IMAGE" >/dev/null
}

wait_ready() {
    echo "等待 RabbitMQ 就绪..."
    for _ in $(seq 1 60); do
        if docker exec "$CONTAINER_NAME" rabbitmq-diagnostics -q ping >/dev/null 2>&1; then
            return 0
        fi
        sleep 2
    done
    fail "RabbitMQ 在 120 秒内未就绪，请执行 docker logs $CONTAINER_NAME 查看原因"
}

ensure_vhost() {
    local vhosts
    vhosts="$(docker exec "$CONTAINER_NAME" rabbitmqctl list_vhosts -q)"
    if ! grep -Fxq "$VHOST" <<< "$vhosts"; then
        docker exec "$CONTAINER_NAME" rabbitmqctl add_vhost "$VHOST"
    fi
    docker exec "$CONTAINER_NAME" rabbitmqctl set_permissions -p "$VHOST" \
        "$RABBITMQ_USERNAME" ".*" ".*" ".*" >/dev/null
}

main() {
    check_docker
    load_env
    remove_old_container
    check_port 5672
    check_port 15672
    prepare
    start_container
    wait_ready
    ensure_vhost
    echo "RabbitMQ 已启动：AMQP localhost:5672，管理台 http://localhost:15672，vhost=$VHOST"
}

main "$@"
