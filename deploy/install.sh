#!/usr/bin/env bash
# =====================================================================
#  企业消息中心 — Ubuntu 22.04 一键安装脚本
#
#  用法：
#    sudo ./install.sh                    # 安装 JRE + 目录 + systemd，数据库需自备
#    sudo ./install.sh --with-local-db    # 顺带安装 mysql-server 与 redis-server
#    sudo ./install.sh --skip-jre         # 已有 JDK 17+ 时跳过
#    sudo ./install.sh --skip-preflight   # 跳过安装前自检（不推荐，见下）
#
#  本脚本不碰数据库 schema：建库建表授权交给 db-init.sh，
#  因为那一步需要 MySQL root 口令，而 root 口令不应写在安装脚本的参数里。
#
#  幂等：可重复执行。已存在的目录/账号/单元文件会被更新而不是报错；
#       已存在的 env 文件（含主密钥）不会被覆盖。
# =====================================================================
set -euo pipefail

APP_NAME="message-center"
APP_DIR="/opt/${APP_NAME}"
CONF_DIR="/etc/${APP_NAME}"
APP_USER="messagecenter"
DEPLOY_SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${DEPLOY_SRC}/.." && pwd)"
JAR_SOURCE="${PROJECT_ROOT}/mc-bootstrap/target/message-center.jar"
SERVICE_FILE="${DEPLOY_SRC}/message-center.service"
ENV_EXAMPLE="${DEPLOY_SRC}/message-center.env.example"

WITH_LOCAL_DB=0
SKIP_JRE=0
SKIP_PREFLIGHT=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --with-local-db)  WITH_LOCAL_DB=1 ;;
    --skip-jre)       SKIP_JRE=1 ;;
    --skip-preflight) SKIP_PREFLIGHT=1 ;;
    -h|--help)        sed -n '2,18p' "$0"; exit 0 ;;
    *) echo "未知参数: $1"; exit 1 ;;
  esac
  shift
done

log()  { printf '\033[32m[%s]\033[0m %s\n' "$(date +%H:%M:%S)" "$*"; }
warn() { printf '\033[33m[WARN]\033[0m %s\n' "$*"; }
die()  { printf '\033[31m[FAIL]\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "请用 root 或 sudo 执行"

# ---------------------------------------------------------------------
# 1. 系统依赖
# ---------------------------------------------------------------------
log "更新 apt 索引"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq

if [[ $SKIP_JRE -eq 0 ]]; then
  if ! command -v java >/dev/null 2>&1; then
    log "安装 OpenJDK 17 (headless)"
    apt-get install -y -qq openjdk-17-jre-headless
  else
    JAVA_MAJOR=$(java -version 2>&1 | awk -F'"' '/version/ {print $2}' | cut -d. -f1)
    log "已安装 JDK $JAVA_MAJOR，跳过"
    [[ "$JAVA_MAJOR" -ge 17 ]] || die "JDK 版本过低（需要 17+），或使用 --skip-jre 自行指定"
  fi
fi

# iproute2 提供 ss（preflight 用它判断端口归属与监听状态），mysql-client 供 db-init/verify 使用
apt-get install -y -qq curl ca-certificates tzdata openssl iproute2 >/dev/null
timedatectl set-timezone Asia/Shanghai 2>/dev/null || warn "时区设置失败，请手工检查（retry_at 与签名时间戳都依赖它）"

if [[ $WITH_LOCAL_DB -eq 1 ]]; then
  # 同 verify.sh：pipefail 下 `dpkg -l | grep -q` 会因 SIGPIPE(141) 误判为「未安装」
  PKG_LIST=$(dpkg -l 2>/dev/null) || PKG_LIST=""
  if [[ "$PKG_LIST" != *mysql-server* ]]; then
    log "安装 mysql-server 与 redis-server（仅测试/单机部署建议）"
    apt-get install -y -qq mysql-server redis-server mysql-client
    # 单机部署时把 Redis 策略调成不会驱逐去重键的模式
    if [[ -f /etc/redis/redis.conf ]]; then
      sed -i 's/^# *maxmemory-policy .*/maxmemory-policy volatile-lru/' /etc/redis/redis.conf || true
      systemctl restart redis-server || warn "Redis 重启失败，请手工检查"
    fi
  fi
fi

# ---------------------------------------------------------------------
# 2. 系统用户与目录
# ---------------------------------------------------------------------
if ! id -u "$APP_USER" >/dev/null 2>&1; then
  log "创建系统用户 $APP_USER"
  useradd --system --no-create-home --shell /usr/sbin/nologin "$APP_USER"
fi

log "创建目录 $APP_DIR 与 $CONF_DIR"
install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR"
install -d -o "$APP_USER" -g "$APP_USER" -m 750 "$APP_DIR/logs"
install -d -o root -g "$APP_USER" -m 750 "$CONF_DIR"

# ---------------------------------------------------------------------
# 3. 部署 jar、SQL 与运维脚本
# ---------------------------------------------------------------------
[[ -f "$JAR_SOURCE" ]] || die "未找到 jar：$JAR_SOURCE（请先在项目根执行 mvn -DskipTests package）"
log "复制 jar 到 $APP_DIR"
install -o "$APP_USER" -g "$APP_USER" -m 644 "$JAR_SOURCE" "$APP_DIR/${APP_NAME}.jar"

SQL_DIR="${PROJECT_ROOT}/mc-bootstrap/src/main/resources/db"
if [[ -d "$SQL_DIR" ]]; then
  install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR/db"
  install -o "$APP_USER" -g "$APP_USER" -m 644 "$SQL_DIR"/*.sql "$APP_DIR/db/"
else
  warn "未找到 SQL 目录 $SQL_DIR（只上传了 jar 的场景）。"
  warn "请手工把 db/schema.sql 与 db/data.sql 拷到 $APP_DIR/db/ 后再初始化数据库。"
fi

# 运维脚本随包落地，避免"脚本在开发者机器上、运维手里没有"
log "复制运维脚本到 $APP_DIR/deploy 与 $APP_DIR/scripts"
install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR/deploy"
for f in preflight.sh verify.sh db-init.sh ctl.sh init-db.sql message-center.env.example nginx.conf.example; do
  if [[ -f "${DEPLOY_SRC}/$f" ]]; then
    install -o "$APP_USER" -g "$APP_USER" -m 755 "${DEPLOY_SRC}/$f" "$APP_DIR/deploy/"
  fi
done
if [[ -f "${PROJECT_ROOT}/scripts/channel_drill.py" ]]; then
  install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR/scripts"
  install -o "$APP_USER" -g "$APP_USER" -m 755 "${PROJECT_ROOT}/scripts/channel_drill.py" "$APP_DIR/scripts/"
  [[ -f "${PROJECT_ROOT}/scripts/deploy_e2e.py" ]] \
    && install -o "$APP_USER" -g "$APP_USER" -m 755 "${PROJECT_ROOT}/scripts/deploy_e2e.py" "$APP_DIR/scripts/"
fi
# 部署文档随包落地：systemd 单元的 Documentation= 指向这里
if [[ -f "${PROJECT_ROOT}/docs/07-部署方案.md" ]]; then
  install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR/docs"
  install -o "$APP_USER" -g "$APP_USER" -m 644 "${PROJECT_ROOT}/docs/07-部署方案.md" "$APP_DIR/docs/"
fi

# ---------------------------------------------------------------------
# 4. 环境变量文件
# ---------------------------------------------------------------------
if [[ ! -f "$CONF_DIR/${APP_NAME}.env" ]]; then
  log "生成环境变量文件（首次安装）"
  install -o root -g "$APP_USER" -m 640 "$ENV_EXAMPLE" "$CONF_DIR/${APP_NAME}.env"
  # 自动生成主密钥与 JWT 密钥，避免用占位值上线
  MASTER_KEY=$(openssl rand -base64 32)
  JWT_SECRET=$(openssl rand -hex 32)
  sed -i "s|^MC_MASTER_KEY=.*|MC_MASTER_KEY=${MASTER_KEY}|" "$CONF_DIR/${APP_NAME}.env"
  sed -i "s|^MC_ADMIN_JWT_SECRET=.*|MC_ADMIN_JWT_SECRET=${JWT_SECRET}|" "$CONF_DIR/${APP_NAME}.env"
  warn "已自动生成 MC_MASTER_KEY，请立即离线备份：$CONF_DIR/${APP_NAME}.env"
  warn "该密钥丢失后，库中所有渠道凭据不可解密，需重新录入"
  warn "数据库与 Redis 密码、管理员初始密码仍需手工填写：vi $CONF_DIR/${APP_NAME}.env"
else
  log "环境变量文件已存在，保留不动：$CONF_DIR/${APP_NAME}.env"
fi

# ---------------------------------------------------------------------
# 5. systemd
# ---------------------------------------------------------------------
log "安装 systemd 单元"
install -o root -g root -m 644 "$SERVICE_FILE" "/etc/systemd/system/${APP_NAME}.service"
systemctl daemon-reload
systemctl enable "${APP_NAME}.service" >/dev/null

# ---------------------------------------------------------------------
# 6. 安装后自检
#
#    放在这里而不是脚本最前面，是因为最前面 Java 还没装、env 文件还没生成，
#    那两项必然报缺失，属于"自己吓自己"。此时 JRE 已就位、密钥已生成，
#    检查结果才有意义——失败就停在"还没告诉用户去启动"这一步，
#    而不是等用户 systemctl start 之后对着日志猜。
#
#    --skip-env：跳过 env 文件里的凭据检查。首次安装时 MC_DB_PASSWORD 必然
#    还是 CHANGE_ME（要等用户按下一步提示填写），这一步不能算安装失败。
# ---------------------------------------------------------------------
if [[ $SKIP_PREFLIGHT -eq 1 ]]; then
  warn "已跳过安装后自检（--skip-preflight）"
elif [[ -f "$APP_DIR/deploy/preflight.sh" ]]; then
  log "运行安装后自检"
  if ! bash "$APP_DIR/deploy/preflight.sh" --skip-env; then
    echo
    warn "自检发现阻断项（见上方 FAIL）。安装文件已就位，但服务不应启动。"
    warn "修复后重跑：sudo $0            或直接继续："
    warn "  $APP_DIR/deploy/db-init.sh -u root -p '<MySQL root 口令>' && $APP_DIR/deploy/ctl.sh start"
    exit 1
  fi
fi

# ---------------------------------------------------------------------
# 7. 完成
# ---------------------------------------------------------------------
echo
log "================ 安装完成 ================"
echo "  应用目录   : $APP_DIR"
echo "  配置文件   : $CONF_DIR/${APP_NAME}.env"
echo "  运维脚本   : $APP_DIR/deploy/{db-init,ctl,verify,preflight}.sh"
echo "  日志       : journalctl -u ${APP_NAME} -f"
echo
echo "  下一步（按顺序）："
echo "   1) vi $CONF_DIR/${APP_NAME}.env          # 填 MC_DB_PASSWORD / MC_REDIS_PASSWORD / MC_ADMIN_PASSWORD"
echo "   2) $APP_DIR/deploy/db-init.sh -u root -p '<MySQL root 口令>'"
echo "        # 内部按 建库授权 → schema.sql → data.sql → 表级授权 的顺序执行"
echo "        # 顺序不能反：表级 GRANT 要求表已存在"
echo "   3) $APP_DIR/deploy/ctl.sh start"
echo "   4) $APP_DIR/deploy/verify.sh             # 22 项连通性验证，全绿才算装好"
echo "   5) $APP_DIR/deploy/verify.sh --e2e       # 可选：打一条消息验证端到端（需 DRILL_* 环境变量）"
echo
echo "  首次启动会自动创建管理员 admin，密码取自 MC_ADMIN_PASSWORD，"
echo "  登录后请立即调用 POST /admin/v1/auth/change-password 修改。"
echo "=========================================="
