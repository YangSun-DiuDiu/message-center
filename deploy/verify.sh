#!/usr/bin/env bash
# =====================================================================
#  企业消息中心 — 安装后连通性验证
#
#  与 preflight.sh 的区别：
#    preflight.sh  在安装前跑，检查"能不能装"，只用系统信息与只读探测
#    verify.sh     在安装后跑，检查"装完是否真能用"，全部用应用自己的凭据
#                  真实连接数据库/Redis/HTTP，任何一项失败都代表服务不可用
#
#  为什么必须用应用凭据而不是 root：
#    应用起不来最常见的原因不是代码错，而是"账号权限少了一条"。用 root 验证
#    一路绿灯，服务却报 Access denied / command denied。所以这里刻意用
#    MC_DB_USER 连接，并主动做一次 UPDATE 与一次"应当被拒绝"的 UPDATE。
#
#  用法：
#    sudo ./verify.sh                    # 全部检查
#    sudo ./verify.sh --skip-login       # 无管理员口令时跳过登录验证
#    sudo ./verify.sh --e2e              # 额外打一条真实（或 mock）消息并跟踪到终态
#    sudo ./verify.sh --base-url http://127.0.0.1:8080
# =====================================================================
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# 复用 preflight.sh 的输出与汇总，保证两份报告的格式一致
# shellcheck source=preflight.sh
. "${SCRIPT_DIR}/preflight.sh"

ENV_FILE="${MC_ENV_FILE:-/etc/message-center/message-center.env}"
# 端口不写死：同机常有多套 Java 服务占用 8080/8081
_ENV_PORT=$(sed -n 's/^MC_SERVER_PORT=//p' "$ENV_FILE" 2>/dev/null | tail -1)
BASE_URL="http://127.0.0.1:${MC_SERVER_PORT:-${_ENV_PORT:-8080}}"
SKIP_LOGIN=0
RUN_E2E=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --env-file)    ENV_FILE="${2:-}"; shift ;;
        --base-url)    BASE_URL="${2:-}"; shift ;;
        --skip-login)  SKIP_LOGIN=1 ;;
        --e2e)         RUN_E2E=1 ;;
        -h|--help)     sed -n '2,25p' "$0"; exit 0 ;;
        *) echo "未知参数：$1" >&2; exit 2 ;;
    esac
    shift
done

# ---------------------------------------------------------------------
# 读取运行配置
# ---------------------------------------------------------------------
load_env() {
    if [[ ! -f "$ENV_FILE" ]]; then
        pf_fail "环境变量文件" "不存在：$ENV_FILE" \
            "首次部署请先执行 ./install.sh 生成，或指向正确路径：--env-file <路径>"
        return 1
    fi
    # env 文件是 KEY=VALUE 纯赋值，可用于 source
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE"
    set +a
    pf_ok "环境变量文件" "$ENV_FILE"
    return 0
}

# ---------------------------------------------------------------------
# A. 进程与 HTTP
# ---------------------------------------------------------------------
check_service() {
    # 注意：不能写成 `systemctl list-unit-files | grep -q ...`。
    # 脚本开了 pipefail，grep -q 命中后会立即关闭管道，systemctl 收到 SIGPIPE
    # 以 141 退出，整个管道被判为失败——于是「明明装了单元」被误报成「未安装」。
    local units=""
    if command -v systemctl >/dev/null 2>&1; then
        units=$(systemctl list-unit-files 2>/dev/null) || units=""
    fi
    if [[ "$units" == *"message-center.service"* ]]; then
        local state
        state=$(systemctl is-active message-center 2>/dev/null)
        if [[ "$state" == "active" ]]; then
            pf_ok "systemd 服务" "active（开机自启：$(systemctl is-enabled message-center 2>/dev/null)）"
        else
            pf_fail "systemd 服务" "状态 $state" \
                "systemctl status message-center --no-pager -l && journalctl -u message-center -n 100 --no-pager"
        fi
    else
        pf_skip "systemd 服务" "未安装 message-center 单元（可能是手工 java -jar 启动）"
    fi

    local health code
    health=$(curl -fsS --max-time 5 "${BASE_URL}/actuator/health" 2>/dev/null)
    code=$?
    if (( code == 0 )) && [[ "$health" == *'"status":"UP"'* ]]; then
        pf_ok "健康检查" "${BASE_URL}/actuator/health → UP"
    elif (( code == 0 )); then
        pf_fail "健康检查" "可达但状态非 UP：${health:0:120}" \
            "curl -s ${BASE_URL}/actuator/health；DOWN 通常是数据库或 Redis 不可用，见 journalctl"
    else
        pf_fail "健康检查" "不可达 ${BASE_URL}/actuator/health" \
            "journalctl -u message-center -n 200 --no-pager  # 常见原因：MC_MASTER_KEY 缺失、数据库口令错、端口被占"
        return
    fi

    # 端口归属：确认监听的确是本应用而不是别的进程
    if command -v ss >/dev/null 2>&1; then
        local port="${BASE_URL##*:}"
        local holder
        holder=$(ss -lntp 2>/dev/null | awk -v p=":$port" '$4 ~ p"$" {print $6; exit}')
        if [[ -n "$holder" ]]; then
            pf_ok "监听端口" "$port → $holder"
        else
            pf_warn "监听端口" "ss 未看到 $port 的监听（可能是容器网络或 ss 权限不足）"
        fi
    else
        pf_skip "监听端口" "无 ss 命令" "apt-get install -y iproute2"
    fi
}

# ---------------------------------------------------------------------
# B. 时钟一致性（整个平台最隐蔽的故障源）
# ---------------------------------------------------------------------
check_clock() {
    local db_now os_now diff
    os_now=$(date '+%Y-%m-%d %H:%M:%S')
    db_now=$(app_db "SELECT DATE_FORMAT(NOW(3),'%Y-%m-%d %H:%i:%s')")
    if [[ -z "$db_now" ]]; then
        pf_skip "数据库时钟" "无法执行查询（权限或连接问题，见下一组检查）"
    else
        diff=$(( $(date -d "$db_now" +%s) - $(date -d "$os_now" +%s) ))
        if (( diff > -60 && diff < 60 )); then
            pf_ok "数据库时钟" "与应用主机偏差 ${diff}s"
        else
            pf_fail "数据库时钟" "与应用主机偏差 ${diff}s" \
                "retry_at 由 JVM 的 LocalDateTime.now() 写入，却由 SQL 的 NOW(3) 比较。偏差 8 小时会让重试永不触发或瞬间烧完 3 次直接进死信。修复：系统 timedatectl set-timezone Asia/Shanghai，MySQL my.cnf 加 default-time-zone='+08:00' 后重启双方"
        fi
    fi

    if command -v redis-cli >/dev/null 2>&1; then
        local rtime r_diff
        rtime=$(redis_cmd TIME 2>/dev/null | head -1)
        if [[ -n "$rtime" ]]; then
            r_diff=$(( rtime - $(date +%s) ))
            if (( r_diff > -60 && r_diff < 60 )); then
                pf_ok "Redis 时钟" "与主机偏差 ${r_diff}s"
            else
                pf_warn "Redis 时钟" "与主机偏差 ${r_diff}s（影响 token 缓存与限流窗口的边界，不影响重试）"
            fi
        fi
    fi
}

# ---------------------------------------------------------------------
# 数据库访问封装（应用凭据）
# ---------------------------------------------------------------------
app_db() {
    MYSQL_PWD="${MC_DB_PASSWORD:-}" mysql --connect-timeout=5 --default-character-set=utf8mb4 \
        -h"${MC_DB_HOST:-127.0.0.1}" -P"${MC_DB_PORT:-3306}" -u"${MC_DB_USER:-mc_app}" \
        -N -B "${MC_DB_NAME:-message_center}" -e "$1" 2>/dev/null
}

# 期望失败的命令：返回 0 表示"确实被拒绝"
app_db_expect_denied() {
    local out
    out=$(MYSQL_PWD="${MC_DB_PASSWORD:-}" mysql --connect-timeout=5 \
        -h"${MC_DB_HOST:-127.0.0.1}" -P"${MC_DB_PORT:-3306}" -u"${MC_DB_USER:-mc_app}" \
        "${MC_DB_NAME:-message_center}" -e "$1" 2>&1)
    [[ "$out" == *"denied"* ]]
}

redis_cmd() {
    local -a a=(-h "${MC_REDIS_HOST:-127.0.0.1}" -p "${MC_REDIS_PORT:-6379}" --no-auth-warning)
    [[ -n "${MC_REDIS_PASSWORD:-}" ]] && a+=(-a "$MC_REDIS_PASSWORD")
    a+=(-n "${MC_REDIS_DB:-0}")
    redis-cli "${a[@]}" "$@" 2>/dev/null
}

# ---------------------------------------------------------------------
# C. 数据库结构与权限
# ---------------------------------------------------------------------
check_database() {
    local probe
    probe=$(app_db "SELECT 1")
    if [[ "$probe" != "1" ]]; then
        pf_fail "应用账号连接" "${MC_DB_USER:-mc_app}@${MC_DB_HOST:-127.0.0.1} 连接失败" \
            "核对 MC_DB_USER/MC_DB_PASSWORD 与 GRANT 里的账号是否一致；改口令需 ALTER USER ... IDENTIFIED BY（CREATE USER IF NOT EXISTS 不会更新已有账号的口令）"
        return
    fi
    pf_ok "应用账号连接" "${MC_DB_USER}@${MC_DB_HOST}:${MC_DB_PORT}/${MC_DB_NAME}"

    # 表齐全性：逐张列出来，缺哪张直接说
    local expected=(t_app t_scene t_app_scene t_template t_template_history t_channel_instance
                    t_scene_channel t_blacklist t_rate_limit_rule t_message t_message_attempt
                    t_callback_task t_message_op_log t_audit_log t_sys_config t_admin_user)
    local missing=() t
    for t in "${expected[@]}"; do
        [[ "$(app_db "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='${MC_DB_NAME}' AND table_name='$t'")" == "1" ]] || missing+=("$t")
    done
    if (( ${#missing[@]} == 0 )); then
        pf_ok "数据表齐全" "16/16"
    else
        pf_fail "数据表齐全" "缺 ${#missing[@]} 张：${missing[*]}" \
            "mysql -u<root> -p ${MC_DB_NAME} < /opt/message-center/db/schema.sql"
    fi

    # 生成列：单场景单主渠道的数据库级约束
    local gen
    gen=$(app_db "SELECT COUNT(*) FROM information_schema.columns
                   WHERE table_schema='${MC_DB_NAME}' AND table_name='t_scene_channel'
                     AND column_name='primary_flag' AND extra LIKE '%GENERATED%'")
    if [[ "$gen" == "1" ]]; then
        pf_ok "生成列" "t_scene_channel.primary_flag（STORED）存在"
    else
        pf_fail "生成列" "t_scene_channel.primary_flag 缺失或非生成列" \
            "该列与唯一索引 uk_scene_primary 共同保证「单场景单主渠道」，缺失后可能出现一个场景挂两个主渠道（重复发送）。请确认 MySQL ≥ 8.0.13 后重建表"
    fi

    # 关键唯一索引：去重与单主渠道的最后一道防线
    local idx miss_idx=()
    for idx in "t_app.uk_app_key" "t_message.uk_dedup" "t_message_attempt.uk_message_attempt" \
               "t_scene_channel.uk_scene_primary" "t_sys_config.uk_config_key"; do
        t="${idx%%.*}"; local iname="${idx##*.}"
        [[ "$(app_db "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics
                       WHERE table_schema='${MC_DB_NAME}' AND table_name='$t' AND index_name='$iname'")" == "1" ]] \
            || miss_idx+=("$idx")
    done
    if (( ${#miss_idx[@]} == 0 )); then
        pf_ok "唯一索引" "5 个关键索引齐全（去重 / 单主渠道 / 配置唯一）"
    else
        pf_fail "唯一索引" "缺：${miss_idx[*]}" \
            "唯一索引是去重与单主渠道约束的最终保障，缺任何一个都会在并发下产生重复发送。请重新执行 schema.sql（CREATE TABLE IF NOT EXISTS 不会补索引，需手工 ALTER TABLE 或重建）"
    fi

    # 字符集：非 utf8mb4 会在 emoji / 生僻字上截断或报错
    local bad_cs
    bad_cs=$(app_db "SELECT COUNT(*) FROM information_schema.tables
                      WHERE table_schema='${MC_DB_NAME}' AND table_name REGEXP '^t_'
                        AND table_collation NOT LIKE 'utf8mb4%'")
    if [[ "$bad_cs" == "0" ]]; then
        pf_ok "字符集" "全部 utf8mb4"
    else
        pf_warn "字符集" "${bad_cs} 张表非 utf8mb4，含 emoji 的变量会插入失败" \
            "ALTER TABLE <表名> CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci"
    fi

    # 权限正向：必须能改发送状态
    if [[ "$(app_db "UPDATE t_message SET status=status WHERE 1=0" && echo ok)" == "ok" ]]; then
        pf_ok "权限·写业务表" "可 UPDATE t_message"
    else
        pf_fail "权限·写业务表" "无法 UPDATE t_message" \
            "init-db.sql 的表级授权没执行（可能在建表前跑过一次就再没跑）。重跑：mysql -u<root> -p < /opt/message-center/deploy/init-db.sql"
    fi

    # 权限反向：审计表必须改不动
    if app_db_expect_denied "UPDATE t_audit_log SET action='x' WHERE 1=0"; then
        pf_ok "权限·审计表" "UPDATE t_audit_log 被拒绝（符合最小权限）"
    else
        pf_warn "权限·审计表" "应用账号能改 t_audit_log，审计痕迹可被抹除" \
            "按 init-db.sql 的表级白名单重新授权：不授予 t_audit_log 的 UPDATE/DELETE"
    fi
}

# ---------------------------------------------------------------------
# D. Redis
# ---------------------------------------------------------------------
check_redis() {
    if ! command -v redis-cli >/dev/null 2>&1; then
        pf_skip "Redis" "未安装 redis-cli" "apt-get install -y redis-tools"
        return
    fi
    if [[ "$(redis_cmd PING)" != "PONG" ]]; then
        pf_fail "Redis 连接" "$(redis_cmd PING 2>&1 | head -1)" \
            "核对 MC_REDIS_PASSWORD 与 requirepass；连接失败会导致去重与限流失效、审核缓存不可用"
        return
    fi
    pf_ok "Redis 连接" "${MC_REDIS_HOST}:${MC_REDIS_PORT} db=${MC_REDIS_DB:-0}"

    local policy
    policy=$(redis_cmd CONFIG GET maxmemory-policy 2>/dev/null | tail -1)
    if [[ "$policy" == allkeys-* ]]; then
        pf_fail "淘汰策略" "$policy" \
            "去重键 mc:dedup:* 被驱逐后会重复发送同一业务事件，限流计数被驱逐会让限流失效。改为 volatile-lru：redis-cli CONFIG SET maxmemory-policy volatile-lru，并写进 redis.conf"
    elif [[ -z "$policy" ]]; then
        pf_skip "淘汰策略" "CONFIG GET 被禁用（rename-command 或 ACL 限制）"
    else
        pf_ok "淘汰策略" "$policy"
    fi
}

# ---------------------------------------------------------------------
# E. 应用自身状态
# ---------------------------------------------------------------------
check_application() {
    # Prometheus 指标：证明 Micrometer 已装配、调度器在跑
    local metrics
    metrics=$(curl -fsS --max-time 5 "${BASE_URL}/actuator/prometheus" 2>/dev/null)
    if [[ -z "$metrics" ]]; then
        pf_warn "监控指标" "/actuator/prometheus 不可达（prod 默认暴露 health,prometheus，可能被网关拦截）" \
            "确认 management.endpoints.web.exposure.include 含 prometheus；Prometheus 抓不到指标就不会有任何告警"
    else
        local need=("mc_scheduler_last_run_seconds" "mc_dispatch_queue_size" "mc_dispatch_worker_active")
        local m miss=()
        for m in "${need[@]}"; do
            [[ "$metrics" == *"$m"* ]] || miss+=("$m")
        done
        if (( ${#miss[@]} == 0 )); then
            pf_ok "监控指标" "调度器/队列/工作线程 3 个核心 Gauge 均存在"
        else
            pf_warn "监控指标" "缺：${miss[*]}（已启动但还没有消息流入时计数器为空属正常，Gauge 不该缺）"
        fi
    fi

    # 生产安全开关：全局 MOCK 与 mock 接入方
    local mock_cfg mock_apps
    mock_cfg=$(app_db "SELECT config_value FROM t_sys_config WHERE config_key='mock.global.enabled'")
    mock_apps=$(app_db "SELECT COUNT(*) FROM t_app WHERE mock_enabled=1 AND deleted=0" 2>/dev/null)
    [[ -z "$mock_apps" ]] && mock_apps=$(app_db "SELECT COUNT(*) FROM t_app WHERE mock_enabled=1" 2>/dev/null)
    if [[ "$mock_cfg" == "false" || "$mock_cfg" == "0" ]]; then
        pf_ok "全局 MOCK 开关" "已关闭"
    else
        pf_warn "全局 MOCK 开关" "当前为 ${mock_cfg}——生产环境开启后所有消息都不会真实下发" \
            "管理端 PATCH /admin/v1/sys-config/mock.global.enabled 关闭（需二次确认）；确认前先看 t_message.mock=1 的量"
    fi
    if [[ "${mock_apps:-0}" == "0" ]]; then
        pf_ok "接入方 MOCK" "无 mock 接入方"
    else
        pf_warn "接入方 MOCK" "${mock_apps} 个接入方的 mockEnabled=1，其消息只落库不真发" \
            "管理端 /admin/v1/apps 逐个关闭；联调完成后务必清理"
    fi

    if [[ "${MC_CALLBACK_ALLOW_PRIVATE_IP:-false}" == "true" ]]; then
        pf_warn "SSRF 防护" "callbackAllowPrivateIp=true，回调可打内网地址" \
            "生产必须为 false（dev profile 仅为本地联调放开）"
    else
        pf_ok "SSRF 防护" "回调私有网段已拦截"
    fi

    # 登录：顺带验证 JWT 密钥可用、管理员账号存在
    if (( SKIP_LOGIN )); then
        pf_skip "管理端登录" "--skip-login 已指定"
    elif [[ -z "${MC_ADMIN_PASSWORD:-}" ]]; then
        pf_skip "管理端登录" "env 文件未提供 MC_ADMIN_PASSWORD（首启后改密即会如此）"
    else
        local resp
        resp=$(curl -fsS --max-time 5 -X POST "${BASE_URL}/admin/v1/auth/login" \
                -H 'Content-Type: application/json' \
                -d "{\"username\":\"admin\",\"password\":\"${MC_ADMIN_PASSWORD}\"}" 2>/dev/null)
        if [[ "$resp" == *'"token"'* ]]; then
            pf_ok "管理端登录" "admin 登录成功"
        else
            pf_warn "管理端登录" "失败（若已按规范改过密码，属预期）" \
                "curl -s -X POST ${BASE_URL}/admin/v1/auth/login -H 'Content-Type: application/json' -d '{\"username\":\"admin\",\"password\":\"<实际口令>\"}'"
        fi
    fi

    # 日志
    local logf="${MC_LOG_PATH:-/var/log/message-center}/message-center.log"
    if [[ -f "$logf" ]]; then
        local errs
        errs=$(grep -c ' ERROR ' "$logf" 2>/dev/null || echo 0)
        pf_ok "应用日志" "$logf（累计 ERROR ${errs} 行）"
    else
        pf_skip "应用日志" "未找到 $logf（可能日志只走 journal）"
    fi
}

# ---------------------------------------------------------------------
# F. 端到端（可选）
# ---------------------------------------------------------------------
check_e2e() {
    if (( ! RUN_E2E )); then
        pf_skip "端到端发送" "未指定 --e2e（需要 appKey/appSecret，用 scripts/channel_drill.py 单独跑）"
        return
    fi
    local drill="${SCRIPT_DIR}/../scripts/channel_drill.py"
    if [[ ! -f "$drill" ]]; then
        pf_skip "端到端发送" "未找到 $drill"
        return
    fi
    if ! command -v python3 >/dev/null 2>&1; then
        pf_skip "端到端发送" "未安装 python3" "apt-get install -y python3"
        return
    fi
    if [[ -z "${DRILL_APP_KEY:-}" || -z "${DRILL_APP_SECRET:-}" || -z "${DRILL_SCENE:-}" ]]; then
        pf_skip "端到端发送" "需要环境变量 DRILL_APP_KEY / DRILL_APP_SECRET / DRILL_SCENE"
        return
    fi
    local out
    if out=$(python3 "$drill" --base-url "$BASE_URL" --app-key "$DRILL_APP_KEY" \
                 --app-secret "$DRILL_APP_SECRET" --scene "$DRILL_SCENE" \
                 --receiver "${DRILL_RECEIVER:-13800001234}" --watch --timeout 30 2>&1); then
        pf_ok "端到端发送" "消息已到终态（详见 channel_drill 输出）"
    else
        pf_fail "端到端发送" "未通过" "重跑并看明细：python3 $drill --app-key ... --watch"
        echo "$out" | tail -15
    fi
}

# ---------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------
pf_reset
echo
echo "=============================================================="
echo " 安装后连通性验证"
echo " 主机：$(hostname)   目标：${BASE_URL}"
echo "=============================================================="

pf_section "运行配置"
if load_env; then
    pf_section "进程与 HTTP"
    check_service
    pf_section "时钟一致性"
    check_clock
    pf_section "数据库"
    check_database
    pf_section "Redis"
    check_redis
    pf_section "应用状态"
    check_application
    pf_section "端到端（可选）"
    check_e2e
fi

if pf_summary "安装后验证"; then
    echo " 结论：全部通过，服务可用。"
    exit 0
fi
echo " 结论：存在阻断项，服务大概率不可用，请按上面提示修复后重跑。" >&2
exit 1
