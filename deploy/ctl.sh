#!/usr/bin/env bash
# =====================================================================
#  启动 / 停止 / 重启 / 状态 / 健康检查
#  用法：./ctl.sh {start|stop|restart|status|health|logs|preflight|verify}
#  在 systemd 管理的主机上等价于 systemctl 的薄封装，但会额外做前置校验。
# =====================================================================
set -uo pipefail

APP_NAME="message-center"
APP_DIR="/opt/${APP_NAME}"
CONF_DIR="/etc/${APP_NAME}"
ENV_FILE="${CONF_DIR}/${APP_NAME}.env"
PID_FILE="${APP_DIR}/${APP_NAME}.pid"
# 端口不写死：同一台机器上常有多套 Java 服务抢 8080/8081，
# 取值优先级 env 文件 MC_SERVER_PORT > 进程环境 MC_SERVER_PORT > 8080
_ENV_PORT=$(sed -n 's/^MC_SERVER_PORT=//p' "$ENV_FILE" 2>/dev/null | tail -1)
PORT="${MC_SERVER_PORT:-${_ENV_PORT:-8080}}"
HEALTH_URL="http://127.0.0.1:${PORT}/actuator/health"

log()  { printf '\033[32m[%s]\033[0m %s\n' "$(date +%H:%M:%S)" "$*"; }
warn() { printf '\033[33m[WARN]\033[0m %s\n' "$*"; }
die()  { printf '\033[31m[FAIL]\033[0m %s\n' "$*" >&2; exit 1; }

preflight() {
  [[ -f "$APP_DIR/${APP_NAME}.jar" ]] || die "未找到 jar：$APP_DIR/${APP_NAME}.jar"
  [[ -f "$ENV_FILE" ]] || die "未找到环境变量文件：$ENV_FILE"
  # shellcheck disable=SC1090
  set -a; source "$ENV_FILE"; set +a

  [[ -n "${MC_MASTER_KEY:-}" && "$MC_MASTER_KEY" != CHANGE_ME* ]] \
    || die "MC_MASTER_KEY 未配置。生成方式：openssl rand -base64 32"
  [[ -n "${MC_DB_PASSWORD:-}" && "$MC_DB_PASSWORD" != CHANGE_ME ]] \
    || die "MC_DB_PASSWORD 未配置"

  # 时钟偏差会让所有签名请求 401003，启动前先看一眼
  # 不用 `timedatectl | grep -q`：pipefail 下 grep 提前退出会让管道变成 141
  if command -v timedatectl >/dev/null 2>&1; then
    TD_OUT=$(timedatectl 2>/dev/null) || TD_OUT=""
    [[ "$TD_OUT" == *"System clock synchronized: yes"* ]] \
      || warn "系统时钟未同步（NTP），签名时间戳容差 300s，请尽快校准"
  fi
}

do_start() {
  preflight
  if systemctl is-active --quiet "${APP_NAME}"; then
    warn "服务已在运行"; return 0
  fi
  log "启动 ${APP_NAME}"
  systemctl start "${APP_NAME}"
  for i in $(seq 1 60); do
    if curl -fsS --max-time 2 "$HEALTH_URL" >/dev/null 2>&1; then
      log "健康检查通过（${i}s）"
      curl -s "$HEALTH_URL"; echo
      return 0
    fi
    if ! systemctl is-active --quiet "${APP_NAME}"; then
      systemctl status "${APP_NAME}" --no-pager -l | tail -40
      die "进程已退出，请查看日志：journalctl -u ${APP_NAME} -n 200 --no-pager"
    fi
    sleep 1
  done
  die "启动超时（60s 内健康检查未通过），请查看日志：journalctl -u ${APP_NAME} -n 200"
}

do_stop() {
  log "停止 ${APP_NAME}（优雅停机，最长 45s）"
  systemctl stop "${APP_NAME}"
  log "已停止"
}

do_status() {
  systemctl status "${APP_NAME}" --no-pager -l | head -20
  echo
  curl -s "$HEALTH_URL" 2>/dev/null | head -c 600 || echo "健康检查不可达"
  echo
}

do_health() {
  curl -s -o /dev/null -w "HTTP %{http_code}  耗时 %{time_total}s\n" "$HEALTH_URL"
  curl -s "$HEALTH_URL"; echo
}

case "${1:-}" in
  start)   do_start ;;
  # 委托给随包落地的独立脚本，避免两份自检逻辑各写一遍、日后改漏一处
  preflight) exec "$APP_DIR/deploy/preflight.sh" "${@:2}" ;;
  verify)    exec "$APP_DIR/deploy/verify.sh" "${@:2}" ;;
  stop)    do_stop ;;
  restart) do_stop; sleep 2; do_start ;;
  status)  do_status ;;
  health)  do_health ;;
  logs)    journalctl -u "${APP_NAME}" -n "${2:-200}" --no-pager ;;
  *) echo "用法: $0 {start|stop|restart|status|health|logs [行数]|preflight|verify}"; exit 1 ;;
esac
