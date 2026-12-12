#!/usr/bin/env bash
# =====================================================================
#  企业消息中心 — Ubuntu 22.04 一键安装脚本
#
#  用法：
#    sudo ./install.sh                    # 安装 JRE + 目录 + systemd，数据库需自备
#    sudo ./install.sh --with-local-db    # 顺带安装 mysql-server 与 redis-server
#    sudo ./install.sh --skip-jre         # 已有 JDK 17+ 时跳过
#
#  幂等：可重复执行。已存在的目录/账号/单元文件会被更新而不是报错。
# =====================================================================
set -euo pipefail

APP_NAME="message-center"
APP_DIR="/opt/${APP_NAME}"
CONF_DIR="/etc/${APP_NAME}"
APP_USER="messagecenter"
JAR_SOURCE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/mc-bootstrap/target/message-center.jar"
SERVICE_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/message-center.service"
ENV_EXAMPLE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/message-center.env.example"

WITH_LOCAL_DB=0
SKIP_JRE=0
for arg in "$@"; do
  case "$arg" in
    --with-local-db) WITH_LOCAL_DB=1 ;;
    --skip-jre)      SKIP_JRE=1 ;;
    -h|--help)       sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "未知参数: $arg"; exit 1 ;;
  esac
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

apt-get install -y -qq curl ca-certificates tzdata openssl >/dev/null
timedatectl set-timezone Asia/Shanghai 2>/dev/null || warn "时区设置失败，请手工检查（签名时间戳容差依赖时钟准确）"

if [[ $WITH_LOCAL_DB -eq 1 ]]; then
  if ! dpkg -l | grep -q mysql-server; then
    log "安装 mysql-server 与 redis-server（仅测试/单机部署建议）"
    apt-get install -y -qq mysql-server redis-server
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
# 3. 部署 jar 与 SQL 脚本
# ---------------------------------------------------------------------
[[ -f "$JAR_SOURCE" ]] || die "未找到 jar：$JAR_SOURCE（请先在项目根执行 mvn -DskipTests package）"
log "复制 jar 到 $APP_DIR"
install -o "$APP_USER" -g "$APP_USER" -m 644 "$JAR_SOURCE" "$APP_DIR/${APP_NAME}.jar"

SQL_DIR="$(dirname "$JAR_SOURCE")/../src/main/resources/db"
if [[ -d "$SQL_DIR" ]]; then
  install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR/db"
  install -o "$APP_USER" -g "$APP_USER" -m 644 "$SQL_DIR"/*.sql "$APP_DIR/db/"
else
  warn "未找到 SQL 目录 $SQL_DIR（只上传了 jar 的场景）。"
  warn "请手工把 db/schema.sql 与 db/data.sql 拷到 $APP_DIR/db/ 后再初始化数据库。"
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
  warn "该密钥丢失后，库中所有渠道凭证不可解密，需重新录入"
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
# 6. 自检
# ---------------------------------------------------------------------
echo
log "================ 安装完成 ================"
echo "  应用目录   : $APP_DIR"
echo "  配置文件   : $CONF_DIR/${APP_NAME}.env"
echo "  日志       : journalctl -u ${APP_NAME} -f"
echo
echo "  下一步："
echo "   1) vi $CONF_DIR/${APP_NAME}.env      # 填写数据库/Redis 密码"
echo "   2) mysql -uroot -p -e \"CREATE DATABASE IF NOT EXISTS message_center DEFAULT CHARSET utf8mb4\""
echo "   3) mysql -uroot -p message_center < $APP_DIR/db/schema.sql"
echo "   4) mysql -uroot -p message_center < $APP_DIR/db/data.sql"
echo "   5) systemctl start ${APP_NAME}"
echo "   6) curl -s localhost:8080/actuator/health"
echo
echo "  首次启动会自动创建管理员 admin，密码取自 MC_ADMIN_PASSWORD，请登录后立即修改。"
echo "=========================================="
