# 项目长期上下文

## 这是什么

企业消息发送平台（后端 + 管理端 API，无前端）。9 个 Maven 模块，Spring Boot 3.2.5 / JDK 17 目标，
MyBatis-Plus + MySQL 8 + Redis。业务系统通过 accessKey/accessSecret 签名调用，平台负责受理、
渲染、渠道路由、发送、重试、死信、回调与审计。

## 代码仓库与工作目录（2026-12-12 起以此为准）

| 项目 | 值 |
|---|---|
| **权威工作目录** | **`E:\gitee\message-center`** —— 唯一正式副本，含完整提交历史 |
| Git 仓库 | 独立仓库，分支 `main`，212 个已跟踪文件，HEAD `aeb204a` |
| 远端 | `https://github.com/YangSun-DiuDiu/message-center.git`（**从未 push/fetch，本地无 origin/main**） |
| 项目上下文 | 本文件与 `.workbuddy/memory/YYYY-MM-DD.md`，均已纳入版本库 |
| 凭据本地副本 | `.workbuddy/memory/deploy-secrets.local.md`（已 gitignore，**严禁入库**） |
| 已废弃副本 | `C:\Users\Administrator\WorkBuddy\cupc-zs19sad0w0000\message-center 2`（瘦副本，无 `.git`，内容为 E 盘子集） |

注意：`C:\Users\Administrator\.git` 存在一个家目录级 Git 仓库（被误 init），在该目录下执行
`git add -A` 会把整个用户主目录纳入版本控制。**任何 git 操作都要在 `E:\gitee\message-center` 内显式执行。**

## 生产部署（2026-12-12 完成）

| 项目 | 值 |
|---|---|
| 主机 | 115.159.194.149（腾讯云，VM-0-10-ubuntu，Ubuntu 24.04.4 LTS） |
| 规格 | 2 vCPU（AMD EPYC 7K83）/ 1.9 GiB 内存 / 50 GB 磁盘 / 2 GiB swap |
| **业务部署目录** | **`/opt/message-center`** |
| 配置目录 | `/etc/message-center/message-center.env`（root:messagecenter，640） |
| 日志目录 | `/opt/message-center/logs/message-center.log`（另有 journalctl -u message-center） |
| 程序入口 | `/opt/message-center/message-center.jar`（systemd 单元 `message-center.service`） |
| 运维脚本 | `/opt/message-center/deploy/{preflight,db-init,verify,ctl}.sh` |
| 联调脚本 | `/opt/message-center/scripts/{channel_drill,deploy_e2e}.py` |
| **监听端口** | **8081**（8080 被另一套系统 `/opt/nams-server` 占用，不可抢占） |
| 运行用户 | `messagecenter`（系统用户，nologin） |
| 数据库 | 本机 MySQL 8.0.46，库 `message_center`，应用账号 `mc_app@127.0.0.1` |
| Redis | 本机 7.0.15，db 0，无密码（沿用现状），键前缀 `mc:` |
| JDK | OpenJDK 21.0.12（jar 为 17 target，运行在 21 上） |
| 公网暴露 | 仅 80/443 由 nginx 监听；8080/8081 从公网不可达（安全组未放行） |

### JVM 参数（本机专用，已用 systemd drop-in 覆盖随包的 -Xmx2g）

`/etc/systemd/system/message-center.service.d/jvm.conf`

```
-Xms192m -Xmx320m -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=48m
-XX:MaxDirectMemorySize=32m -XX:+UseSerialGC -Xss512k
-Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8
-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/opt/message-center/logs
```

实测 RSS 约 330 MB，VmSwap 0。整机可用内存只剩约 540 MB，**这是本环境最大的容量约束**。

### 常用命令

```bash
systemctl status message-center / restart message-center
journalctl -u message-center -f
/opt/message-center/deploy/ctl.sh {start|stop|restart|status|health|logs|preflight|verify}
/opt/message-center/deploy/verify.sh --base-url http://127.0.0.1:8081
mysql -uroot message_center            # OS root 走 auth_socket 免密
```

### 口令存放

真实口令**不入库、不进 git**：服务器上 `/root/.mc-deploy-secrets`（600），本地副本
`.workbuddy/memory/deploy-secrets.local.md`（已 gitignore）。`MC_MASTER_KEY` 在
`/etc/message-center/message-center.env`，丢失则所有渠道凭据不可解密。

## 这台机器的既有环境（改动前必须先看）

- 已有另一套业务：`/opt/nams-server` 下的 `netsight-server.jar` 独占 **8080**，机器上还有 nginx（80/443）、
  Prometheus（9090）、Grafana（3000）、Alertmanager（9093）、snmp_exporter、categraf、云镜 agent。
  内存已用 1.2 G，**不要在这台机器上再加 JVM 应用或调大 `-Xmx`**。
- MySQL 里已有 `netsight` / `netsight-test` / `apihub` / `modelapi` / `warm-flow` 四个库，
  `sadmin` 账号只有 `GRANT CREATE ON *.*` 与这几个库的权限，**没有 GRANT OPTION**，
  建账号授权限必须用 `mysql -uroot`（OS root → auth_socket）。
- `/etc/apt/sources.list` 里残留了一整套 **focal(20.04)** 源（含 aliyun 与 docker 源），而系统是
  noble(24.04)，`apt-get update` 必报 GPG 错误。**未修改**，安装时用一次性 apt shim 绕过。
  这是需要单独处理的隐患：在 noble 上启用 focal 源，一旦 apt 真装包可能引入旧发行版依赖。
- Redis `maxmemory=0` + `noeviction`，且 `bind 0.0.0.0` 无密码。未改动（会影响既有系统）。
- `ulimit -n` 软限 1024，systemd 单元已设 `LimitNOFILE=65535`，故必须走 systemd 启动。

## 契约与实现中容易踩的点（已固化在代码注释里）

- 签名串：`METHOD\nPATH\nCANONICAL_QUERY\nSHA256(body)\ntimestamp\nnonce`，Base64；
  **时间戳是毫秒**，容差 300s。
- 去重键 `sha256(scene|tenant|biz)`，Redis SETNX 只是前置快筛，权威是 DB 唯一索引 `uk_dedup`；
  所以 Redis 键被驱逐只会多一次 DB 查询，不会重复发送。
- 去重命中返回 **code=0 + 首次 messageId + duplicated=true**，不是错误码。
- 错误码：401001 签名不匹配、401002 accessKey 不存在、400003 接收人格式非法。
- `app_secret` 必须**加密**（HMAC 验签要明文），管理员密码才是哈希。
- 脚本里禁止 `cmd | grep -q`：`pipefail` 下 grep 提前退出会让管道变成 141（SIGPIPE），
  已因此误判过 systemd 单元「未安装」。
- 场景绑渠道的前置条件是「该场景在该渠道下已有 ACTIVE 模板」，否则报 TEMPLATE_NOT_FOUND。
