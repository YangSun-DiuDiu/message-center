#!/usr/bin/env bash
# =====================================================================
#  数据库初始化（按固定顺序把四步串起来，避免执行顺序错导致的半残状态）
#
#  顺序之所以不能反：
#    1) init-db.sql 第一次  → 建库、建账号、授库级 SELECT/INSERT
#    2) schema.sql          → 建 16 张表（需要 root：应用账号无 DDL 权限）
#    3) data.sql            → sys_config 与示例场景（INSERT IGNORE，可重复）
#    4) init-db.sql 第二次  → 补齐表级 UPDATE/DELETE 白名单
#    表级 GRANT 要求表已存在，所以第 4 步必须排在第 2 步之后。
#
#  用法：
#    sudo ./db-init.sh -u root -p 'root口令'
#    sudo ./db-init.sh -u root -p 'root口令' --db message_center --app-user mc_app
#    sudo ./db-init.sh -u root            # 无口令时走 socket/auth_socket 认证
#
#  可重复执行：建库建表建配置全部幂等，权限重复授予无副作用。
# =====================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
SQL_DIR="${PROJECT_ROOT}/mc-bootstrap/src/main/resources/db"
# 部署机上只有 jar 时，SQL 会被 install.sh 拷到 /opt/message-center/db
[[ -d "$SQL_DIR" ]] || SQL_DIR="/opt/message-center/db"

DB_NAME="message_center"
DB_HOST="127.0.0.1"
DB_PORT="3306"
ROOT_USER="root"
ROOT_PASS=""

log()  { printf '\033[32m[%s]\033[0m %s\n' "$(date +%H:%M:%S)" "$*"; }
warn() { printf '\033[33m[WARN]\033[0m %s\n' "$*"; }
die()  { printf '\033[31m[FAIL]\033[0m %s\n' "$*" >&2; exit 1; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        -u|--user)     ROOT_USER="${2:-}"; shift ;;
        -p|--password) ROOT_PASS="${2:-}"; shift ;;
        -h|--host)     DB_HOST="${2:-}"; shift ;;
        -P|--port)     DB_PORT="${2:-}"; shift ;;
        --db)          DB_NAME="${2:-}"; shift ;;
        --help)
            sed -n '2,24p' "$0"; exit 0 ;;
        *) die "未知参数：$1" ;;
    esac
    shift
done

command -v mysql >/dev/null 2>&1 || die "未找到 mysql 客户端：apt-get install -y mysql-client"
[[ -f "${SCRIPT_DIR}/init-db.sql" ]] || die "未找到 ${SCRIPT_DIR}/init-db.sql"
[[ -f "${SQL_DIR}/schema.sql" ]]      || die "未找到 ${SQL_DIR}/schema.sql"
[[ -f "${SQL_DIR}/data.sql" ]]        || die "未找到 ${SQL_DIR}/data.sql"

# 口令通过 MYSQL_PWD 传递，避免出现在 ps 输出里
export MYSQL_PWD="$ROOT_PASS"
MYSQL_BASE=(mysql --default-character-set=utf8mb4 --connect-timeout=10 -h"$DB_HOST" -P"$DB_PORT" -u"$ROOT_USER")

log "校验 root 连接（${ROOT_USER}@${DB_HOST}:${DB_PORT}）"
"${MYSQL_BASE[@]}" -N -B -e 'SELECT 1' >/dev/null 2>&1 \
    || die "无法连接 MySQL。请确认服务已启动、账号口令正确：systemctl status mysql"

# 记录初始状态，便于事后对比
BEFORE_TABLES=$("${MYSQL_BASE[@]}" -N -B -e \
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='${DB_NAME}' AND table_name REGEXP '^t_'" 2>/dev/null || echo 0)
log "库里现有业务表：${BEFORE_TABLES} 张"

# ---------------------------------------------------------------------
# 1) 建库 + 账号 + 库级权限
# ---------------------------------------------------------------------
log "步骤 1/4：建库、建账号、授库级 SELECT/INSERT"
# init-db.sql 里库名是硬编码的 message_center；改用 --db 时做一次替换
if [[ "$DB_NAME" == "message_center" ]]; then
    "${MYSQL_BASE[@]}" < "${SCRIPT_DIR}/init-db.sql" >/tmp/db-init-1.log 2>&1 \
        || { cat /tmp/db-init-1.log >&2; die "步骤 1 失败"; }
else
    warn "库名改为 ${DB_NAME}，init-db.sql 中的库名会一并替换"
    sed "s/message_center/${DB_NAME}/g" "${SCRIPT_DIR}/init-db.sql" > /tmp/init-db.$$.sql
    "${MYSQL_BASE[@]}" < /tmp/init-db.$$.sql >/tmp/db-init-1.log 2>&1 \
        || { cat /tmp/db-init-1.log >&2; rm -f /tmp/init-db.$$.sql; die "步骤 1 失败"; }
    rm -f /tmp/init-db.$$.sql
fi

# ---------------------------------------------------------------------
# 2) schema.sql
# ---------------------------------------------------------------------
log "步骤 2/4：建表（schema.sql）"
"${MYSQL_BASE[@]}" "$DB_NAME" < "${SQL_DIR}/schema.sql" >/tmp/db-init-2.log 2>&1 \
    || { cat /tmp/db-init-2.log >&2; die "步骤 2 失败：检查 MySQL 版本是否 ≥ 8.0.13（t_scene 依赖 STORED 生成列）"; }

# ---------------------------------------------------------------------
# 3) data.sql
# ---------------------------------------------------------------------
log "步骤 3/4：初始配置与示例场景（data.sql，INSERT IGNORE 可重复）"
"${MYSQL_BASE[@]}" "$DB_NAME" < "${SQL_DIR}/data.sql" >/tmp/db-init-3.log 2>&1 \
    || { cat /tmp/db-init-3.log >&2; die "步骤 3 失败"; }

# ---------------------------------------------------------------------
# 4) 表级权限
# ---------------------------------------------------------------------
log "步骤 4/4：施加表级 UPDATE/DELETE 白名单"
if [[ "$DB_NAME" == "message_center" ]]; then
    "${MYSQL_BASE[@]}" < "${SCRIPT_DIR}/init-db.sql" >/tmp/db-init-4.log 2>&1 \
        || { cat /tmp/db-init-4.log >&2; die "步骤 4 失败"; }
else
    sed "s/message_center/${DB_NAME}/g" "${SCRIPT_DIR}/init-db.sql" > /tmp/init-db.$$.sql
    "${MYSQL_BASE[@]}" < /tmp/init-db.$$.sql >/tmp/db-init-4.log 2>&1 \
        || { cat /tmp/db-init-4.log >&2; rm -f /tmp/init-db.$$.sql; die "步骤 4 失败"; }
    rm -f /tmp/init-db.$$.sql
fi
if grep -q '跳过表级授权' /tmp/db-init-4.log 2>/dev/null; then
    cat /tmp/db-init-4.log >&2
    die "表级授权被跳过：表数不足 16，请检查 schema.sql 是否执行成功"
fi

# ---------------------------------------------------------------------
# 汇总核对
# ---------------------------------------------------------------------
AFTER_TABLES=$("${MYSQL_BASE[@]}" -N -B -e \
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='${DB_NAME}' AND table_name REGEXP '^t_'" 2>/dev/null || echo 0)
GEN_COL=$("${MYSQL_BASE[@]}" -N -B -e \
    "SELECT COUNT(*) FROM information_schema.columns
      WHERE table_schema='${DB_NAME}' AND table_name='t_scene_channel'
        AND column_name='primary_flag' AND extra LIKE '%GENERATED%'" 2>/dev/null || echo 0)
SCENE_CNT=$("${MYSQL_BASE[@]}" -N -B -e "SELECT COUNT(*) FROM ${DB_NAME}.t_scene" 2>/dev/null || echo 0)
CFG_CNT=$("${MYSQL_BASE[@]}" -N -B -e "SELECT COUNT(*) FROM ${DB_NAME}.t_sys_config" 2>/dev/null || echo 0)
AUDIT_UPD=$("${MYSQL_BASE[@]}" -N -B -e \
    "SELECT COUNT(*) FROM information_schema.table_privileges
      WHERE table_schema='${DB_NAME}' AND table_name='t_audit_log'
        AND grantee LIKE '%mc_app%' AND privilege_type IN ('UPDATE','DELETE')" 2>/dev/null || echo 0)

echo
log "================ 初始化结果 ================"
printf '  业务表数量    : %s （期望 16）\n' "$AFTER_TABLES"
printf '  生成列        : %s （期望 1，t_scene_channel.primary_flag STORED）\n' "$GEN_COL"
printf '  示例场景      : %s 条\n' "$SCENE_CNT"
printf '  系统配置      : %s 项\n' "$CFG_CNT"
printf '  审计表改删权  : %s （期望 0，只能追加）\n' "$AUDIT_UPD"
echo "============================================"

FAIL=0
(( AFTER_TABLES == 16 )) || { warn "表数不是 16，请核对 schema.sql 执行日志 /tmp/db-init-2.log"; FAIL=1; }
(( GEN_COL == 1 ))       || { warn "t_scene_channel.primary_flag 生成列缺失——单场景单主渠道约束将失效"; FAIL=1; }
(( AUDIT_UPD == 0 ))     || { warn "mc_app 仍能改删 t_audit_log，请检查 init-db.sql 是否执行到第 4 步"; FAIL=1; }

if (( FAIL )); then
    echo
    warn "以上问题不阻断启动，但会影响数据正确性。详见 /tmp/db-init-*.log"
    exit 1
fi
echo
log "数据库初始化完成。下一步：./ctl.sh start && ./verify.sh"
