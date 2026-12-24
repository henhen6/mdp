#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"
ENV_EXAMPLE="$SCRIPT_DIR/.env.example"
NAMESRV_CONTAINER="tool_rocketmq_namesrv"
BROKER_CONTAINER="tool_rocketmq_broker"
DASHBOARD_CONTAINER="tool_rocketmq_dashboard"
NETWORK_NAME="lamp_mq_network"
BROKER_TEMPLATE="$SCRIPT_DIR/broker.conf.template"
BROKER_CONF="$SCRIPT_DIR/conf/broker.runtime.conf"
ACL_ENV_FILE="$SCRIPT_DIR/acl.env"
DASHBOARD_DATA_DIR="$SCRIPT_DIR/dashboard-data"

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
        echo "已根据模板创建 $ENV_FILE"
    fi
    chmod 600 "$ENV_FILE"
    if [ ! -f "$ACL_ENV_FILE" ] && [ -f "$SCRIPT_DIR/acl.env.example" ]; then
        cp "$SCRIPT_DIR/acl.env.example" "$ACL_ENV_FILE"
        chmod 600 "$ACL_ENV_FILE"
        echo "已从模板创建 acl.env"
    fi
    # shellcheck disable=SC1090
    source "$ENV_FILE"
    if [ -f "$ACL_ENV_FILE" ]; then
        # shellcheck disable=SC1090
        source "$ACL_ENV_FILE"
    fi
    require_var ROCKETMQ_IMAGE
    require_var ROCKETMQ_DASHBOARD_IMAGE
    require_var ROCKETMQ_ACCESS_KEY
    require_var ROCKETMQ_SECRET_KEY
    STORE_DIR="${ROCKETMQ_STORE_DIR:-$HOME/data/docker-data/rocketmq-data/broker-store}"
    ROCKETMQ_BROKER_IP="${ROCKETMQ_BROKER_IP:-auto}"
    NAMESRV_HEAP="${ROCKETMQ_NAMESRV_HEAP:--Xms256m -Xmx256m -Xmn128m}"
    BROKER_HEAP="${ROCKETMQ_BROKER_HEAP:--Xms512m -Xmx512m -Xmn256m -XX:MaxDirectMemorySize=512m}"
    DASHBOARD_HEAP="${ROCKETMQ_DASHBOARD_HEAP:--Xms128m -Xmx512m}"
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
    remove_container "$DASHBOARD_CONTAINER"
    remove_container "$BROKER_CONTAINER"
    remove_container "$NAMESRV_CONTAINER"
}

check_port() {
    local port="$1"
    if command -v lsof >/dev/null 2>&1 \
        && lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        fail "宿主端口 $port 仍被其他进程占用，请先释放该端口"
    fi
}

detect_broker_ip() {
    if [ -n "$ROCKETMQ_BROKER_IP" ] && [ "$ROCKETMQ_BROKER_IP" != "auto" ]; then
        BROKER_IP="$ROCKETMQ_BROKER_IP"
        return
    fi

    local iface="" ip="" os_name
    os_name="$(uname -s 2>/dev/null || echo unknown)"
    case "$os_name" in
        Darwin)
            iface="$(route get default 2>/dev/null | awk '/interface:/{print $2; exit}')" || true
            if [ -n "$iface" ]; then
                ip="$(ipconfig getifaddr "$iface" 2>/dev/null || true)"
            fi
            if [ -z "$ip" ]; then
                ip="$(ipconfig getifaddr en0 2>/dev/null || true)"
            fi
            ;;
        Linux)
            if command -v ip >/dev/null 2>&1; then
                iface="$(ip route get 1.1.1.1 2>/dev/null \
                    | awk '{for (i=1; i<=NF; i++) if ($i=="dev") {print $(i+1); exit}}')" || true
                if [ -n "$iface" ]; then
                    ip="$(ip -4 addr show dev "$iface" 2>/dev/null \
                        | awk '/inet /{sub(/\/.*/, "", $2); print $2; exit}')" || true
                fi
            fi
            if [ -z "$ip" ] && command -v hostname >/dev/null 2>&1; then
                ip="$(hostname -I 2>/dev/null | awk '{print $1}')" || true
            fi
            ;;
    esac
    [ -n "$ip" ] || fail "无法自动获取宿主机 IP，请在 .env 中设置 ROCKETMQ_BROKER_IP 为局域网 IP（Windows/WSL 环境尤其需要）"
    BROKER_IP="$ip"
}

render_broker_conf() {
    local auth_enabled="$1"
    local template rendered
    [ -f "$BROKER_TEMPLATE" ] || fail "缺少 Broker 配置模板 $BROKER_TEMPLATE"
    mkdir -p "$SCRIPT_DIR/conf" "$STORE_DIR"
    template="$(<"$BROKER_TEMPLATE")"
    rendered="${template//\$\{ROCKETMQ_BROKER_IP\}/$BROKER_IP}"
    rendered="${rendered//\$\{ROCKETMQ_AUTH_ENABLED\}/$auth_enabled}"
    (
        umask 077
        printf '%s\n' "$rendered" > "$BROKER_CONF"
    )
}

users_initialized() {
    [ -f "$STORE_DIR/config/.mdp-auth-initialized" ]
}

create_auth_user() {
    echo "首次启用认证：创建普通认证用户..."
    local output
    if ! output="$(docker exec "$BROKER_CONTAINER" sh mqadmin createUser \
        -b 127.0.0.1:10911 \
        -n rocketmq-namesrv:9876 \
        -u "$ROCKETMQ_ACCESS_KEY" \
        -p "$ROCKETMQ_SECRET_KEY" \
        -t NORMAL 2>&1)"; then
        fail "创建 RocketMQ 认证用户失败，请检查 Broker 日志"
    fi
    if ! grep -qiE 'success|already exist' <<< "$output"; then
        fail "创建 RocketMQ 认证用户未成功，请检查 Broker 日志"
    fi
    mkdir -p "$STORE_DIR/config"
    touch "$STORE_DIR/config/.mdp-auth-initialized"
}

prepare_dashboard_auth() {
    mkdir -p "$DASHBOARD_DATA_DIR"
    if [ ! -f "$DASHBOARD_DATA_DIR/users.properties" ] \
        && [ -f "$DASHBOARD_DATA_DIR/users.properties.example" ]; then
        cp "$DASHBOARD_DATA_DIR/users.properties.example" \
            "$DASHBOARD_DATA_DIR/users.properties"
        chmod 600 "$DASHBOARD_DATA_DIR/users.properties"
    fi
    [ -f "$DASHBOARD_DATA_DIR/users.properties" ] \
        || fail "缺少 Dashboard 用户文件 $DASHBOARD_DATA_DIR/users.properties"
}

prepare_network() {
    docker network inspect "$NETWORK_NAME" >/dev/null 2>&1 \
        || docker network create "$NETWORK_NAME" >/dev/null
}

start_namesrv() {
    docker run -d \
        --name "$NAMESRV_CONTAINER" \
        --hostname "$NAMESRV_CONTAINER" \
        --network "$NETWORK_NAME" \
        --network-alias rocketmq-namesrv \
        --restart=always \
        -p 9876:9876 \
        -e HEAP_OPTS="$NAMESRV_HEAP" \
        -e TZ=Asia/Shanghai \
        "$ROCKETMQ_IMAGE" sh mqnamesrv >/dev/null
}

start_broker() {
    docker run -d \
        --name "$BROKER_CONTAINER" \
        --hostname "$BROKER_CONTAINER" \
        --network "$NETWORK_NAME" \
        --network-alias rocketmq-broker \
        --restart=always \
        -p 10909:10909 \
        -p 10911:10911 \
        -e HEAP_OPTS="$BROKER_HEAP" \
        -e TZ=Asia/Shanghai \
        -v "$STORE_DIR:/home/rocketmq/store" \
        -v "$BROKER_CONF:/tmp/broker.conf:ro" \
        "$ROCKETMQ_IMAGE" sh mqbroker -n rocketmq-namesrv:9876 -c /tmp/broker.conf >/dev/null
}

start_dashboard() {
    docker run -d \
        --name "$DASHBOARD_CONTAINER" \
        --hostname "$DASHBOARD_CONTAINER" \
        --network "$NETWORK_NAME" \
        --restart=always \
        -p 8180:8082 \
        -e NAMESRV_ADDR=rocketmq-namesrv:9876 \
        -e JAVA_OPTS="$DASHBOARD_HEAP -Drocketmq.namesrv.addr=rocketmq-namesrv:9876 -Drocketmq.config.loginRequired=true -Drocketmq.config.accessKey=$ROCKETMQ_ACCESS_KEY -Drocketmq.config.secretKey=$ROCKETMQ_SECRET_KEY" \
        -e TZ=Asia/Shanghai \
        -v "$DASHBOARD_DATA_DIR:/tmp/rocketmq-console/data" \
        "$ROCKETMQ_DASHBOARD_IMAGE" >/dev/null
}

container_running() {
    local name="$1"
    [ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null || echo false)" = "true" ]
}

wait_ready() {
    echo "等待 RocketMQ Broker 启动完成..."
    for _ in $(seq 1 60); do
        if docker logs --tail 200 "$BROKER_CONTAINER" 2>&1 | grep -q 'boot success'; then
            return 0
        fi
        if ! container_running "$NAMESRV_CONTAINER" || ! container_running "$BROKER_CONTAINER"; then
            fail "NameServer 或 Broker 容器已退出，请分别执行 docker logs ${NAMESRV_CONTAINER}、docker logs $BROKER_CONTAINER 查看原因"
        fi
        sleep 2
    done
    fail "Broker 未在预期时间内完成注册，请执行 docker logs $BROKER_CONTAINER 查看原因"
}

main() {
    check_docker
    load_env
    detect_broker_ip
    remove_old_containers
    check_port 9876
    check_port 10909
    check_port 10911
    check_port 8180
    prepare_dashboard_auth
    prepare_network

    local auth_enabled="true"
    if ! users_initialized; then
        auth_enabled="false"
    fi
    render_broker_conf "$auth_enabled"

    start_namesrv
    start_broker
    wait_ready

    if [ "$auth_enabled" = "false" ]; then
        create_auth_user
        remove_container "$BROKER_CONTAINER"
        render_broker_conf "true"
        start_broker
        wait_ready
    fi

    start_dashboard
    echo "RocketMQ 已启动：NameServer localhost:9876，Dashboard http://localhost:8180"
    echo "Broker 注册地址：$BROKER_IP:10911（网络变化后重跑本脚本即可刷新）"
}

main "$@"
