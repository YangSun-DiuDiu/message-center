#!/usr/bin/env bash
# =====================================================================
#  企业消息中心 — 部署前置条件自检
#
#  为什么需要这个脚本：
#    平台有若干"缺一项就装到一半失败、或者装成功但运行期行为错误"的强前置条件。
#    最典型的是时区：t_message.retry_at 由 JVM 用 LocalDateTime.now() 写入，
#    而补偿扫描器用 SQL 的 NOW(3) 与之比较。两者时区不一致时，重试要么永不触发，
#    要么一写入就立即触发（等于把 3 次重试瞬间烧完直接进死信）。
#    这类问题在 MOCK 验收里完全看不出来，只能在部署时卡住。
#
#  用法：
#    sudo ./preflight.sh                 # 全部检查，有 FAIL 则退出码 1
#    sudo ./preflight.sh --no-strict     # 有 FAIL 也只告警，不中止
#    sudo ./preflight.sh --skip-env      # 跳过 env 文件凭据检查（安装过程中用）
#    sudo ./preflight.sh --db-user mc_app --db-password 'xxx'
#    . ./preflight.sh && preflight_run   # 被 install.sh 复用
#
#  设计约束：
#    - 只读。不建库、不建表、不改任何配置。唯一的临时对象是一个
#      TEMPORARY TABLE（会话结束自动消失），且仅在目标库已存在时才尝试。
#    - 缺少 mysql / redis-cli 客户端时降级为 SKIP 并给出安装命令，而不是 FAIL。
# =====================================================================

# ---------------------------------------------------------------------
# 输出与记账
# ---------------------------------------------------------------------
PF_FAILED=()
PF_WARNED=()
PF_SKIPPED=0
PF_TOTAL=0
PF_SKIP_ENV=${PF_SKIP_ENV:-0}

# 不用 %-Ns 对齐：printf 按字节计算宽度，中文会被撑歪（"内存" 6 字节 4 列）。
# 标签在前、冒号分隔，任何 locale 下都不会错位。
_pf_say() { printf '  %b[%-4s]\033[0m %s：%s\n' "$1" "$2" "$3" "$4"; }

pf_ok()   { PF_TOTAL=$((PF_TOTAL+1)); _pf_say '\033[32m' 'OK'   "$1" "$2"; }
pf_skip() { PF_TOTAL=$((PF_TOTAL+1)); PF_SKIPPED=$((PF_SKIPPED+1)); _pf_say '\033[90m' 'SKIP' "$1" "$2"; }
pf_warn() { PF_TOTAL=$((PF_TOTAL+1)); _pf_say '\033[33m' 'WARN' "$1" "$2"; PF_WARNED+=("$1|$2|${3:-}"); }
pf_fail() { PF_TOTAL=$((PF_TOTAL+1)); _pf_say '\033[31m' 'FAIL' "$1" "$2"; PF_FAILED+=("$1|$2|${3:-}"); }

# 修复建议：看起来像可执行命令的用 $ 前缀，纯说明的用 →，避免把提示当命令复制
_pf_fix_line() {
    local text="$1"
    [[ -z "$text" ]] && return 0
    if [[ "$text" =~ ^(apt-get|systemctl|timedatectl|mysql|redis-cli|openssl|vi|chown|chmod|ss|sed|systemd|journalctl|mvn|java)[[:space:]] ]]; then
        printf '     \033[90m$ %s\033[0m\n' "$text"
    else
        printf '     \033[90m→ %s\033[0m\n' "$text"
    fi
}

pf_section() { echo; printf '\033[1m── %s\033[0m\n' "$1"; }

pf_have() { command -v "$1" >/dev/null 2>&1; }

# 版本比较：pf_ver_ge 8.0.35 8.0.13 → true
# 用 sort -V 而不是拆字段比大小，避免 8.0.9 vs 8.0.13 这类字符串陷阱
pf_ver_ge() {
    local actual="${1#v}" required="${2#v}"
    [[ -z "$actual" ]] && return 1
    [[ "$(printf '%s\n%s\n' "$required" "$actual" | sort -V | head -1)" == "$required" ]]
}

# 从 /etc/os-release 取字段，避免 source 污染当前 shell
pf_os_field() { sed -n "s/^$1=//p" /etc/os-release 2>/dev/null | tr -d '"' | head -1; }

# ---------------------------------------------------------------------
# 1. 操作系统
# ---------------------------------------------------------------------
pf_check_os() {
    local id ver name
    id=$(pf_os_field ID)
    ver=$(pf_os_field VERSION_ID)
    name=$(pf_os_field PRETTY_NAME)
    if [[ "$id" == "ubuntu" ]]; then
        if pf_ver_ge "$ver" "22.04"; then
            pf_ok "操作系统" "$name"
        else
            pf_fail "操作系统" "Ubuntu $ver 低于 22.04" \
                "自带源里的 openjdk-17 与 mysql-server 版本不足；请升级到 22.04/24.04，或手工装 JDK17 + MySQL 8.0.13+ 后加 --skip-jre"
        fi
    elif [[ "$id" == "debian" ]]; then
        pf_warn "操作系统" "$name（脚本按 Ubuntu 22.04 验证；Debian 需自行确认 mysql-server ≥ 8.0.13）"
    else
        pf_warn "操作系统" "${name:-未知发行版}（非 Ubuntu，systemd/apt 相关步骤需人工核对）"
    fi
}

# ---------------------------------------------------------------------
# 2. Java 运行时
# ---------------------------------------------------------------------
pf_check_java() {
    if ! pf_have java; then
        pf_fail "Java 运行时" "未安装 java" \
            "apt-get install -y openjdk-17-jre-headless"
        return
    fi
    local raw major
    # 1.8.0_392 / 11.0.21 / 17.0.10 / 21 都要能解析
    raw=$(java -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')
    if [[ "$raw" == 1.* ]]; then
        major=$(echo "$raw" | cut -d. -f2)
    else
        major=$(echo "$raw" | cut -d. -f1)
    fi
    major=${major//[^0-9]/}
    if [[ -n "$major" ]] && (( major >= 17 )); then
        pf_ok "Java 运行时" "版本 $raw（major $major）"
    else
        pf_fail "Java 运行时" "版本 $raw 的 major 为 ${major:-未知}，需要 17+" \
            "apt-get install -y openjdk-17-jre-headless && update-alternatives --set java /usr/lib/jvm/java-17-openjdk-amd64/bin/java"
    fi
}

# ---------------------------------------------------------------------
# 3. 系统时区（与数据库、JVM 必须一致）
# ---------------------------------------------------------------------
pf_check_timezone() {
    local tz
    tz=$(timedatectl show -p Timezone --value 2>/dev/null || cat /etc/timezone 2>/dev/null)
    if [[ "$tz" == "Asia/Shanghai" ]]; then
        pf_ok "系统时区" "Asia/Shanghai"
    else
        pf_fail "系统时区" "当前为 ${tz:-未知}，应为 Asia/Shanghai" \
            "timedatectl set-timezone Asia/Shanghai && systemctl restart message-center"
    fi

    # 时钟同步：签名时间戳容差 300s，且 retry_at 依赖绝对时间
    local synced ntp
    synced=$(timedatectl show -p NTPSynchronized --value 2>/dev/null)
    ntp=$(timedatectl show -p NTP --value 2>/dev/null)
    if [[ "$synced" == "yes" ]]; then
        pf_ok "时钟同步" "已同步（NTP=$ntp）"
    elif [[ -z "$synced" ]]; then
        pf_skip "时钟同步" "timedatectl 不可用，请手工确认 chrony/ntp 已运行"
    else
        pf_warn "时钟同步" "未同步，签名请求可能被判 401003（时间戳超窗）" \
            "timedatectl set-ntp true && systemctl restart systemd-timesyncd"
    fi
}

# ---------------------------------------------------------------------
# 4. 内存与磁盘
# ---------------------------------------------------------------------
pf_check_resources() {
    local mem_mb
    mem_mb=$(awk '/MemTotal/ {printf "%d", $2/1024}' /proc/meminfo 2>/dev/null)
    if [[ -z "$mem_mb" ]]; then
        pf_skip "内存" "无法读取 /proc/meminfo"
    elif (( mem_mb >= 3800 )); then
        pf_ok "内存" "${mem_mb} MB（满足 -Xms2g/-Xmx2g）"
    elif (( mem_mb >= 1800 )); then
        pf_warn "内存" "${mem_mb} MB 偏紧（默认堆 2g），建议下调 JAVA_OPTS 的 -Xms/-Xmx" \
            "vi /etc/systemd/system/message-center.service  # 调整 JAVA_OPTS 后 systemctl daemon-reload"
    else
        pf_fail "内存" "${mem_mb} MB 不足以支撑默认 2g 堆" \
            "要么扩容到 4G+，要么把 JAVA_OPTS 改成 -Xms512m -Xmx512m（仅测试环境可接受）"
    fi

    # 日志按 200MB×30 滚动，total-size-cap 10GB；留 5GB 是底线
    local avail
    for d in /opt /var/log /var/lib/mysql; do
        [[ -d "$d" ]] || continue
        avail=$(df -Pm "$d" 2>/dev/null | awk 'NR==2 {print $4}')
        [[ -z "$avail" ]] && continue
        if (( avail >= 5120 )); then
            pf_ok "磁盘 $d" "可用 ${avail} MB"
        else
            pf_warn "磁盘 $d" "可用仅 ${avail} MB，日志滚动上限 10GB" \
                "清理 $d 或扩容；也可在 application-prod.yml 下调 logging.logback.rollingpolicy.total-size-cap"
        fi
    done
}

# ---------------------------------------------------------------------
# 5. 端口占用
# ---------------------------------------------------------------------
pf_check_port() {
    local port="${PF_HTTP_PORT:-8080}"
    if ! pf_have ss; then
        pf_skip "端口 $port" "无 ss 命令（apt-get install -y iproute2 后可精确检测）"
        return
    fi
    local holder
    holder=$(ss -lntp 2>/dev/null | awk -v p=":$port" '$4 ~ p"$" {print $6; exit}')
    if [[ -z "$holder" ]]; then
        pf_ok "端口 $port" "空闲"
    elif [[ "$holder" == *message-center* || "$holder" == *java* ]]; then
        pf_warn "端口 $port" "已被占用：$holder（重装/升级时属正常）"
    else
        pf_fail "端口 $port" "被其他进程占用：$holder" \
            "ss -lntp | grep :$port   # 确认后改 MC_SERVER_PORT 或停掉占用进程"
    fi
}

# ---------------------------------------------------------------------
# 6. 文件句柄上限
# ---------------------------------------------------------------------
pf_check_nofile() {
    local hard soft
    soft=$(ulimit -Sn 2>/dev/null)
    hard=$(ulimit -Hn 2>/dev/null)
    # Hikari 30 + Lettuce + Tomcat 200 线程 + 日志，2 万是安全线
    if [[ "$hard" == "unlimited" ]] || { [[ -n "$hard" ]] && (( hard >= 20000 )); }; then
        pf_ok "文件句柄" "hard=${hard} soft=${soft}（unit 内 LimitNOFILE=65535）"
    else
        pf_warn "文件句柄" "hard=${hard}，低于 20000" \
            "unit 文件已写 LimitNOFILE=65535，systemd 启动时不受本 shell 限制影响；若仍不足，再查 /etc/systemd/system.conf 的 DefaultLimitNOFILE"
    fi
}

# ---------------------------------------------------------------------
# 7. MySQL（版本 / 时区一致性 / sql_mode）
# ---------------------------------------------------------------------
# 连接顺序：PF_DB_* 显式参数 > env 文件 > root 本地 socket（Ubuntu 默认 auth_socket）
_pf_mysql_connectable() {
    if [[ -n "${PF_DB_USER:-}" ]]; then
        MYSQL_PWD="${PF_DB_PASSWORD:-}" mysql --connect-timeout=5 \
            -h"${PF_DB_HOST:-127.0.0.1}" -P"${PF_DB_PORT:-3306}" -u"$PF_DB_USER" \
            -N -B -e 'SELECT 1' >/dev/null 2>&1
    else
        mysql --connect-timeout=5 -N -B -e 'SELECT 1' >/dev/null 2>&1
    fi
}

_pf_mysql_q() {
    if [[ -n "${PF_DB_USER:-}" ]]; then
        MYSQL_PWD="${PF_DB_PASSWORD:-}" mysql --connect-timeout=5 \
            -h"${PF_DB_HOST:-127.0.0.1}" -P"${PF_DB_PORT:-3306}" -u"$PF_DB_USER" \
            -N -B -e "$1" 2>/dev/null
    else
        mysql --connect-timeout=5 -N -B -e "$1" 2>/dev/null
    fi
}

pf_check_mysql() {
    if ! pf_have mysql; then
        pf_skip "MySQL" "未安装 mysql 客户端，跳过数据库检查" \
            "apt-get install -y mysql-client  # 装好后重跑本脚本"
        return
    fi
    if ! _pf_mysql_connectable; then
        pf_skip "MySQL 连接" "无法连接（无凭据或服务未启动），跳过版本与时区检查" \
            "本步会在 verify.sh 中用应用凭据复查；若 mysql-server 还没装：apt-get install -y mysql-server"
        return
    fi

    local ver
    ver=$(_pf_mysql_q 'SELECT VERSION()')
    ver=${ver%%-*}
    # 8.0.13 是 STORED 生成列支持的分界（t_scene_channel.primary_flag 依赖它）
    if pf_ver_ge "$ver" "8.0.13"; then
        pf_ok "MySQL 版本" "$ver（≥ 8.0.13，支持 STORED 生成列）"
    elif pf_ver_ge "$ver" "8.0"; then
        pf_fail "MySQL 版本" "$ver 不支持 STORED 生成列" \
            "t_scene_channel.primary_flag 依赖 STORED 生成列（用于强制单场景单主渠道）。请升级到 8.0.13+：apt-get install -y mysql-server-8.0 或官方 APT 源"
    else
        pf_fail "MySQL 版本" "$ver 过低" \
            "需要 MySQL 8.0.13+（官方 APT 源：https://dev.mysql.com/downloads/repo/apt/）"
    fi

    # 时区一致性：整个平台最隐蔽的部署陷阱
    local db_now os_now diff
    db_now=$(_pf_mysql_q "SELECT DATE_FORMAT(NOW(),'%Y-%m-%d %H:%i:%s')")
    os_now=$(date '+%Y-%m-%d %H:%i:%s')
    if [[ -n "$db_now" ]]; then
        diff=$(( $(date -d "$db_now" +%s) - $(date -d "$os_now" +%s) ))
        if (( diff > -60 && diff < 60 )); then
            pf_ok "MySQL 时钟" "与系统时钟偏差 ${diff}s"
        else
            pf_fail "MySQL 时钟" "与系统时钟偏差 ${diff}s（DB=$(_pf_mysql_q 'SELECT @@session.time_zone')）" \
                "retry_at 由 JVM 写入、由 SQL 的 NOW(3) 比较，时区不一致会导致重试永不触发或瞬间烧完。修复：确认 my.cnf 的 default-time-zone=Asia/Shanghai 且系统时区为 Asia/Shanghai 后重启 mysql"
        fi
    fi

    local sql_mode
    sql_mode=$(_pf_mysql_q 'SELECT @@sql_mode')
    if [[ "$sql_mode" == *STRICT_TRANS_TABLES* || "$sql_mode" == *STRICT_ALL_TABLES* ]]; then
        pf_ok "sql_mode" "已含严格模式（超长内容会报错而非静默截断）"
    else
        pf_warn "sql_mode" "非严格模式，超长正文可能被静默截断" \
            "my.cnf 的 [mysqld] 下设 sql_mode=STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION 后重启 mysql"
    fi

    local lctn
    lctn=$(_pf_mysql_q 'SELECT @@lower_case_table_names')
    # 表名全小写，0/1 都能用；2 会把未知大小写映射成存储名，易出怪异问题
    if [[ "$lctn" == "0" || "$lctn" == "1" ]]; then
        pf_ok "表名大小写" "lower_case_table_names=$lctn"
    else
        pf_warn "表名大小写" "lower_case_table_names=$lctn" \
            "建议在初始化前设为 0 或 1（该参数初始化后不可改，只能重建实例）"
    fi
}

# ---------------------------------------------------------------------
# 8. Redis（策略 / 内存 / 版本）
# ---------------------------------------------------------------------
_pf_redis() {
    local -a a=(-h "${PF_REDIS_HOST:-127.0.0.1}" -p "${PF_REDIS_PORT:-6379}" --no-auth-warning)
    [[ -n "${PF_REDIS_PASSWORD:-}" ]] && a+=(-a "$PF_REDIS_PASSWORD")
    [[ -n "${PF_REDIS_DB:-}" ]] && a+=(-n "$PF_REDIS_DB")
    redis-cli "${a[@]}" "$@" 2>/dev/null
}

pf_check_redis() {
    if ! pf_have redis-cli; then
        pf_skip "Redis" "未安装 redis-cli，跳过" \
            "apt-get install -y redis-tools  # 装好后重跑本脚本"
        return
    fi
    if [[ "$(_pf_redis PING)" != "PONG" ]]; then
        pf_skip "Redis 连接" "无法连接（无凭据或服务未启动），跳过策略检查" \
            "systemctl status redis-server；本步会在 verify.sh 中用应用凭据复查"
        return
    fi

    local ver
    ver=$(_pf_redis INFO server | sed -n 's/^redis_version://p' | tr -d '\r')
    if pf_ver_ge "$ver" "6.0"; then
        pf_ok "Redis 版本" "$ver"
    else
        pf_warn "Redis 版本" "$ver 偏旧（< 6.0），Lua 令牌桶与 Pub/Sub 仍可用但不建议"
    fi

    # 最关键的一项：allkeys-* 会把去重键和限流计数驱逐掉
    local policy maxmem
    policy=$(_pf_redis INFO memory | sed -n 's/^maxmemory_policy://p' | tr -d '\r')
    if [[ "$policy" == allkeys-* ]]; then
        pf_fail "内存淘汰策略" "$policy" \
            "去重键(mc:dedup:*)与被驱逐后会直接重复发送同一业务事件；限流计数被驱逐会让限流失效。必须改为：redis-cli CONFIG SET maxmemory-policy volatile-lru（并写入 redis.conf 持久化）"
    elif [[ -z "$policy" ]]; then
        pf_skip "内存淘汰策略" "读取失败"
    else
        pf_ok "内存淘汰策略" "$policy"
    fi

    maxmem=$(_pf_redis INFO memory | sed -n 's/^maxmemory:\([0-9]*\)/\1/p' | tr -d '\r')
    local used
    used=$(_pf_redis INFO memory | sed -n 's/^used_memory:\([0-9]*\)/\1/p' | tr -d '\r')
    if [[ "$maxmem" == "0" ]]; then
        pf_warn "Redis maxmemory" "未限制（maxmemory=0），当前占用 $(( ${used:-0} / 1024 / 1024 )) MB" \
            "建议设 maxmemory 为物理内存的 50% 并配 volatile-lru，避免 Redis 被 OOM Killer 杀掉后去重窗口失效"
    else
        pf_ok "Redis maxmemory" "上限 $(( maxmem / 1024 / 1024 )) MB，已用 $(( ${used:-0} / 1024 / 1024 )) MB"
    fi

    # 持久化：非必须，但丢掉 nonce 等于放开了 300s 的重放窗口
    local aof
    aof=$(_pf_redis INFO persistence | sed -n 's/^aof_enabled:\([0-9]*\)/\1/p' | tr -d '\r')
    if [[ "$aof" == "1" ]]; then
        pf_ok "Redis 持久化" "AOF 已开启"
    else
        pf_warn "Redis 持久化" "AOF 未开启（重启后 nonce 与限流计数全部丢失）" \
            "redis.conf 设 appendonly yes；仅重启窗口内有重放风险，可接受时忽略本项"
    fi
}

# ---------------------------------------------------------------------
# 9. 环境变量文件（仅当已存在时校验；首次安装时由 install.sh 生成）
# ---------------------------------------------------------------------
pf_check_env_file() {
    local f="${PF_ENV_FILE:-/etc/message-center/message-center.env}"
    if [[ ! -f "$f" ]]; then
        pf_skip "环境变量文件" "尚未生成（首次安装时由 install.sh 创建）"
        return
    fi

    local master
    master=$(sed -n 's/^MC_MASTER_KEY=//p' "$f" | head -1)
    if [[ -z "$master" || "$master" == CHANGE_ME* ]]; then
        pf_fail "主密钥" "MC_MASTER_KEY 仍是占位值" \
            "openssl rand -base64 32 生成后写入 $f 的 MC_MASTER_KEY=（丢失则该密钥加密的渠道凭据全部不可解密，务必离线备份）"
    else
        # base64 编码的 32 字节 = 44 字符（含一个 =），少于 43 说明密钥太短
        if (( ${#master} >= 43 )); then
            pf_ok "主密钥" "长度 ${#master}，已配置"
        else
            pf_fail "主密钥" "长度仅 ${#master}，AES-256 需要 32 字节（base64 后 44 字符）" \
                "openssl rand -base64 32 重新生成；注意已加密入库的渠道凭据需要重新录入"
        fi
    fi

    local dbp
    dbp=$(sed -n 's/^MC_DB_PASSWORD=//p' "$f" | head -1)
    if [[ -z "$dbp" || "$dbp" == CHANGE_ME ]]; then
        pf_fail "数据库口令" "MC_DB_PASSWORD 未填写" \
            "vi $f  # 填写 MC_DB_USER / MC_DB_PASSWORD / MC_REDIS_PASSWORD"
    else
        pf_ok "数据库口令" "已填写"
    fi

    local wid
    wid=$(sed -n 's/^MC_WORKER_ID=//p' "$f" | head -1)
    if [[ -n "$wid" ]] && (( wid >= 0 && wid <= 31 )); then
        pf_ok "workerId" "MC_WORKER_ID=$wid（多实例部署必须互不相同，否则会生成重复 messageId）"
    else
        pf_warn "workerId" "MC_WORKER_ID=${wid:-未设置}，应在 0~31" \
            "vi $f  # 单实例填 1；多实例依次 1/2/3…，绝不可重复"
    fi

    local mode owner
    mode=$(stat -c '%a' "$f" 2>/dev/null)
    owner=$(stat -c '%U:%G' "$f" 2>/dev/null)
    if [[ "$mode" == "640" || "$mode" == "600" ]]; then
        pf_ok "配置文件权限" "$mode $owner"
    else
        pf_warn "配置文件权限" "$mode $owner" \
            "文件内有主密钥与数据库口令：chown root:messagecenter $f && chmod 640 $f"
    fi
}

# ---------------------------------------------------------------------
# 10. 目录与 jar
# ---------------------------------------------------------------------
pf_check_artifact() {
    local jar="${PF_JAR:-/opt/message-center/message-center.jar}"
    if [[ -f "$jar" ]]; then
        pf_ok "应用 jar" "$jar（$(du -h "$jar" | cut -f1)）"
    else
        pf_skip "应用 jar" "未找到 $jar（首次安装时由 install.sh 复制）"
    fi
}

# ---------------------------------------------------------------------
# 入口
# ---------------------------------------------------------------------
# 汇总与退出码判定，install.sh / verify.sh 共用
pf_reset() { PF_FAILED=(); PF_WARNED=(); PF_SKIPPED=0; PF_TOTAL=0; }

pf_summary() {
    local title="${1:-检查结果}"
    echo
    echo "=============================================================="
    printf ' %s：共 %d 项，通过 %d，警告 %d，跳过 %d，失败 %d\n' \
        "$title" "$PF_TOTAL" \
        "$(( PF_TOTAL - ${#PF_FAILED[@]} - ${#PF_WARNED[@]} - PF_SKIPPED ))" \
        "${#PF_WARNED[@]}" "$PF_SKIPPED" "${#PF_FAILED[@]}"

    local item
    if (( ${#PF_FAILED[@]} > 0 )); then
        echo
        echo " 必须修复："
        for item in "${PF_FAILED[@]}"; do
            printf '   \033[31m✗ %s：%s\033[0m\n' "${item%%|*}" "$(echo "$item" | cut -d'|' -f2)"
            _pf_fix_line "$(echo "$item" | cut -d'|' -f3-)"
        done
    fi

    if (( ${#PF_WARNED[@]} > 0 )); then
        echo
        echo " 建议处理（不阻断）："
        for item in "${PF_WARNED[@]}"; do
            printf '   \033[33m! %s：%s\033[0m\n' "${item%%|*}" "$(echo "$item" | cut -d'|' -f2)"
            _pf_fix_line "$(echo "$item" | cut -d'|' -f3-)"
        done
    fi

    echo "=============================================================="
    (( ${#PF_FAILED[@]} == 0 ))
}

preflight_run() {
    pf_reset
    echo
    echo "=============================================================="
    echo " 部署前置条件自检"
    echo " 主机：$(hostname)  内核：$(uname -r)  用户：$(id -un)"
    echo "=============================================================="

    pf_section "主机与运行时"
    pf_check_os
    pf_check_java
    pf_check_timezone
    pf_check_resources
    pf_check_port
    pf_check_nofile

    pf_section "外部依赖"
    pf_check_mysql
    pf_check_redis

    pf_section "应用配置与产物"
    if (( PF_SKIP_ENV )); then
        pf_skip "环境变量文件" "本次以 --skip-env 跳过（安装过程中凭据仍是占位值，属正常）"
    else
        pf_check_env_file
    fi
    pf_check_artifact

    pf_summary "前置条件"
}

# 直接执行时（非 source）解析参数并运行
if [[ "${BASH_SOURCE[0]}" == "${0}" ]]; then
    set -uo pipefail

    STRICT=1
    PF_SKIP_ENV=${PF_SKIP_ENV:-0}
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --no-strict)   STRICT=0 ;;
            --skip-env)    PF_SKIP_ENV=1 ;;
            --db-user)     PF_DB_USER="${2:-}"; shift ;;
            --db-password) PF_DB_PASSWORD="${2:-}"; shift ;;
            --db-host)     PF_DB_HOST="${2:-}"; shift ;;
            --redis-password) PF_REDIS_PASSWORD="${2:-}"; shift ;;
            --env-file)    PF_ENV_FILE="${2:-}"; shift ;;
            -h|--help)     sed -n '2,26p' "$0"; exit 0 ;;
            *) echo "未知参数: $1（--no-strict --skip-env --db-user --db-password --db-host --redis-password --env-file）" >&2; exit 2 ;;
        esac
        shift
    done

    # 未显式传凭据时，尝试从已存在的 env 文件读取，避免重复输入
    if [[ -z "${PF_DB_USER:-}" && -f "${PF_ENV_FILE:-/etc/message-center/message-center.env}" ]]; then
        _ef="${PF_ENV_FILE:-/etc/message-center/message-center.env}"
        PF_DB_HOST="${PF_DB_HOST:-$(sed -n 's/^MC_DB_HOST=//p' "$_ef" | head -1)}"
        PF_DB_PORT="${PF_DB_PORT:-$(sed -n 's/^MC_DB_PORT=//p' "$_ef" | head -1)}"
        PF_DB_USER=$(sed -n 's/^MC_DB_USER=//p' "$_ef" | head -1)
        PF_DB_PASSWORD=$(sed -n 's/^MC_DB_PASSWORD=//p' "$_ef" | head -1)
        PF_REDIS_HOST="${PF_REDIS_HOST:-$(sed -n 's/^MC_REDIS_HOST=//p' "$_ef" | head -1)}"
        PF_REDIS_PORT="${PF_REDIS_PORT:-$(sed -n 's/^MC_REDIS_PORT=//p' "$_ef" | head -1)}"
        PF_REDIS_PASSWORD="${PF_REDIS_PASSWORD:-$(sed -n 's/^MC_REDIS_PASSWORD=//p' "$_ef" | head -1)}"
        PF_REDIS_DB="${PF_REDIS_DB:-$(sed -n 's/^MC_REDIS_DB=//p' "$_ef" | head -1)}"
        # 占位值不能拿去连接，否则会把"口令未填"误报成"连不上"
        [[ "$PF_DB_PASSWORD" == CHANGE_ME* ]] && PF_DB_PASSWORD=""
        [[ "$PF_REDIS_PASSWORD" == CHANGE_ME* ]] && PF_REDIS_PASSWORD=""
    fi

    if preflight_run; then
        echo " 结论：可以继续安装。"
        exit 0
    fi
    if (( STRICT )); then
        echo " 结论：存在阻断项，已中止。修好后重跑，或加 --no-strict 仅告警。" >&2
        exit 1
    fi
    echo " 结论：存在阻断项，但 --no-strict 已指定，继续。"
    exit 0
fi
