# 项目长期上下文

> ## ⚠ 强制准则（用户明令，每次会话必须遵守）
>
> **1. 不熟悉的功能，不要立即从零实现 —— 先检索 GitHub 上同类开源项目，比较实现思路，借鉴经过验证的设计。**
> 不确定是否「熟悉」就按不熟悉处理；借鉴的是**设计**不是照抄，并说明取舍理由。
> 本项目既有约定优先于外部方案，冲突时先说明冲突点再取舍。
>
> **2. 一个场景只绑定一种渠道 —— 要么微信，要么短信，绝不允许同一场景挂多渠道。**
> - `PUT /admin/v1/scenes/{sceneCode}/channels` 的 `channels` 数组**只放一个元素**，`priority=1`、`fallbackEnabled=false`。
> - 同一业务事件要发两种渠道 ⇒ **拆成两个场景**（如 `OPS_ALERT_TRIGGERED` / `OPS_ALERT_TRIGGERED_WX`），不得靠 priority 扇出。
> - `receiveType` 必须与渠道能力匹配：`ALIYUN_SMS`→`MOBILE`、`WECHAT_MP`→`OPENID`，
>   否则 `SceneRouter` 报 **400002**「所有渠道均不支持接收人类型 X」。
> - **库层已物理兜底**（2026-12-13 起）：`t_scene_channel` 生成列
>   `active_flag = IF(status=1,1,NULL)` + 唯一索引 `uk_scene_active(scene_code, active_flag)`。
>   违规提交报 `Duplicate entry` → 全局异常处理器映射为 **400002「存在唯一约束冲突…」**，
>   文案**不提**「一场景一渠道」，**别误判成并发问题**；`status=0` 的停用绑定不受限（NULL 不冲突）。
>   旧 `uk_scene_primary` 只保证单主渠道，拦不住备用绑定。既有双绑定 = 待整改违规配置，不得当先例。
> - 业务校验在前：场景在该渠道下无 ACTIVE 模板先报 **404001**，到不了库层约束。
> - `PUT .../channels` 是**整体覆盖**，改绑必须带全量目标列表，漏写会清掉已有绑定。
>
> **3. 命名规范（强制）：本平台叫「消息平台」；其它产生消息、往本平台提交消息的系统统一叫「业务平台」；「115 那台」叫 netsight 业务平台。**
> - 对话、文档、日志、代码注释一律用这三个称谓；不再混用「接入方 / 调用方 / 上游 / 平台」等含糊说法（原「接入方」= 业务平台，原「平台」= 消息平台）。
> - 「netsight 业务平台」= NetSight（点检 / 工单 / 设备离线 / 登录验证码等通知的来源，调用来源 IP `10.200.0.1`）；它是**业务平台**，不是消息平台。

## 这是什么

企业消息发送平台（后端 + 管理端 API，无前端）。9 个 Maven 模块（mc-common/mc-auth/mc-core/mc-api/
mc-admin/mc-domain/mc-infrastructure/mc-channel(-impl)/mc-bootstrap），Spring Boot 3.2.5 / JDK 17 target，
MyBatis-Plus + MySQL 8 + Redis。**单租户、无凭证接入**（2026-12-12 起，仅全局 IP 白名单把关），
负责受理、渲染、渠道路由、发送、重试、死信、回调与审计。

## 代码仓库

| 项 | 值 |
|---|---|
| **权威工作目录** | **`E:\gitee\message-center`**（唯一正式副本，含完整历史） |
| 远端 | `https://github.com/YangSun-DiuDiu/message-center.git`，`main` 已跟踪 origin/main |
| 已废弃副本 | `C:\Users\Administrator\WorkBuddy\...\message-center 2`（瘦副本，无 .git） |

- **Git 操作必须在 `E:\gitee\message-center` 内显式执行**：家目录 `C:\Users\Administrator\.git` 是被误 init 的仓库，
  在那执行 `git add -A` 会把整个用户主目录纳入版本控制。
- 推送走 Windows 凭据管理器（账号 4742224），非交互加 `GIT_TERMINAL_PROMPT=0 GCM_INTERACTIVE=never`；
  仓库级 `user.email=4742224@qq.com` 已补。远端有 GitHub 自动 Initial commit，已用
  `merge --allow-unrelated-histories` 合入、README 取 `--ours`。**禁止 force push**。

## 生产环境

| 项 | 值 |
|---|---|
| 主机 | **`192.168.1.55`**（主机名 unicom，内网；SSH 22 / MySQL 3306 / Redis 6379 可达） |
| 系统 | Ubuntu 20.04.6 LTS，8 vCPU / 15.9 GiB / 28 GB 盘，OpenJDK 21.0.7（jar 17 target） |
| 部署目录 | **`/opt/message-center`**，jar 名 `message-center.jar`，systemd `message-center.service` |
| 配置 | `/etc/message-center/message-center.env`（root:messagecenter 640） |
| 端口 | **8091**（8080=nams-server、8081=nams-gateway、8082/8090 也被占，改端口前先 `ss -lntp`） |
| 日志 | `/opt/message-center/logs/message-center.log` + `journalctl -u message-center` |
| 运维脚本 | `/opt/message-center/deploy/{preflight,db-init,verify,ctl}.sh`、`scripts/{channel_drill,deploy_e2e}.py` |
| 运行用户 | `messagecenter`（nologin）。**必须走 systemd 启动**（LimitNOFILE=65535），别手工 `java -jar` |
| DB / Redis | 本机 MySQL 8.0.42 库 `message_center`；Redis 5.0.7 db0 无密码，键前缀 `mc:` |

旧机 `115.159.194.149` 已停用，其记录留在 `docs/10-部署记录.md` §1~§5。

JVM（`/etc/systemd/system/message-center.service.d/jvm.conf`）：
`-Xms512m -Xmx1g -XX:MaxMetaspaceSize=256m -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=64m
-XX:+UseG1GC -XX:MaxGCPauseMillis=200 -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/opt/message-center/logs`，实测 RSS ≈620 MB。

端口取值链：env `MC_SERVER_PORT`（给脚本拼地址）→ 进程环境 `SERVER_PORT`（Spring 真正读）→ 8080，两者必须一致。

**上线后仍缺的两项**（接真实业务前必须补，写 env 后 restart）：`mc.security.ip-whitelist` 为空 = 任何能连 8091 的机器可调用；
`mc.callback.signing-secret` 为空 = 回调不下发 `X-MC-Signature`/`X-MC-Timestamp`。

### 常用命令

```bash
systemctl status|restart message-center ; journalctl -u message-center -f
/opt/message-center/deploy/ctl.sh {start|stop|restart|status|health|logs|preflight|verify}
mysql -uroot -h localhost message_center      # root 是 auth_socket，必须走 unix socket
set -a; . /etc/message-center/message-center.env; set +a
cd /opt/message-center && MC_BASE_URL=http://127.0.0.1:8091 python3 scripts/deploy_e2e.py
```
`deploy_e2e.py` 默认端口 8081，**不指定 MC_BASE_URL 会连不上而误判故障**。

### 从本机操作服务器

本机没 sshpass/paramiko（pip 装不上）。用 OpenSSH askpass 强制模式：`/tmp/mc-askpass.sh` 只回显
`$MC_SSH_PASS`，口令由 `awk -F'`' '$2=="root"{print $4}' .workbuddy/memory/deploy-secrets.local.md` 读进环境，
配合 `SSH_ASKPASS_REQUIRE=force DISPLAY=:0 -o PubkeyAuthentication=no`。**明文不进命令行/脚本**。
（可直接复用已写好的 `/tmp/mcrun.sh`，用法：`sh /tmp/mcrun.sh "远程命令"`。）
远程 MySQL 也可直连：`mysql -h 192.168.1.55 -u sadmin -p'口令' -N -B -e "..."`（`-N -B` + `grep -a` 才看得清中文）。

### 账号与口令

- MySQL：`root` 无口令但 `auth_socket`（仅 unix socket）；`sadmin@%`/`Chinaunicom@1358` 带 GRANT OPTION（可远程）；
  应用账号 `mc_app@127.0.0.1` 仅本机。**`db-init.sh` 必须传 `-h localhost`**，走 TCP 会认证失败。
- 口令不入库不进 git：服务器 `/root/.mc-deploy-secrets`（600），本地副本 `.workbuddy/memory/deploy-secrets.local.md`（已 gitignore）。
  `MC_MASTER_KEY` 在 env 文件，**丢失则所有渠道凭据不可解密**，须离线另存。

## 这台机器的既有环境（改动前先看）

- `/opt` 下还有 `nams-server`、`nams-gateway`、`nams-ui`、`apihub-server`、`apihub-ui`、`wvp-GB28181-pro`、`categraf`。
- MySQL 里还有 `netsight`/`apihub`/`modelapi`/`n9e`/`n9e_v6`/`wvp`/`wvp2`/`ry-vue*`（含一条脏库名 `wvp；`）。**只动 `message_center`。**
- `/etc/apt/sources.list` 里 docker 官方 focal 源已下线，会导致 `apt-get update` 必报无 Release 文件，**该行已注释**，
  备份 `/etc/apt/sources.list.bak-20261212`。
- Redis 与本机其它系统共用、无密码、`maxmemory=0` + `noeviction`，**未改动**（改密码/bind 会打断别人）。`noeviction` 对限流/锁键安全（去重键已停用）。
- nginx 跑在 80，`sites-enabled` 只有 `apihub.conf`，**未给 message-center 加反代**。

## 契约与实现要点

- 鉴权已删除（2026-12-12）：无 accessKey/accessSecret/时间戳/nonce/签名，单租户；请求体无 `appKey`，
  `t_message.app_key` 恒为 `mc.security.tenant-name`（默认 `default`），仅用于溯源。
- 唯一访问控制是 `mc.security.ip-whitelist`（逗号分隔，支持 CIDR，空=不限）⇒ 生产必须靠网络隔离兜底。
- 场景授权（`t_app_scene`/`SceneService.isAuthorized`）已删；`t_app` 退化为运维档案，管理端 CRUD 保留但不再影响鉴权。
  `forceSend`/`MOCK` 改为全局开关（`force-send-enabled`/`mock-enabled`），全局 QPS 为 `qps-limit`。
- 回调签名：HMAC-SHA256(secret, ts+"\n"+sha256(body))，全局密钥，留空则不下发签名头。
- **职责边界（用户明令，2026-12-16）**：业务平台负责「是否通知、通知谁、内容、是否二次催办」——每次提交必须给唯一 `bizId`；
  消息平台**不做业务判断**，业务平台交来的正常消息一律受理转发，只做协议/能力校验与平台保护（黑名单/限流）。
- **平台不做去重（2026-12-16 13:4x 起，用户明令「彻底不做去重」）**：同一 `scene+tenant+bizId` 重复提交 = 各自新消息，
  一律生成新 `messageId` 并再次投递（不去重、不拦截、不返回 duplicated 命中）。判断是否重复归业务平台。
  - 已删除代码：`IdempotentHandler` / `IdempotentService` / `IdempotentHitException`；`MessageAcceptService` 去掉幂等分支与
    `DuplicateKeyException` 兜底，直接 `insert`。响应字段 `duplicated` 保留恒 `false`（兼容）。
  - 生产库变更（已执行，备份 `/root/t_message.bak-20261216-1347.sql`）：`ALTER TABLE t_message DROP INDEX uk_dedup, ADD KEY idx_dedup (dedup_key);`
    `schema.sql`/`docs` 已同步；`dedup_window_seconds`、`dedup.redis.ttl.sec`、`t_message.dedup_key` 仅留档无约束；
    旧 Redis `mc:dedup:*` 已删除（现恒 0 个）。`forceSend` 现仅绕黑名单（仍受 `force-send-enabled` 默认关闭约束，否则 403002）。
  - 实测（2026-12-16 13:47）：同 bizId `DEDUP-OFF-TEST-20261216-1348` 连发 2 次 TICKET_CREATED → 2 个 messageId
    `MSG391466302625157120` / `MSG391466305993183232`，均 SUCCESS、mock=0，dedup_key 相同。
  - 代价须知：业务平台超时重试 / 重复点击会重复发送与重复计费，平台不再兜底。
- `t_callback_task.status`：0 待发/1 成功/2 失败待重试/3 放弃/**4 投递中**，靠 `tryClaim` 单语句原子抢占（120s 回收），
  `mc.callback.stuck-timeout-sec` 必须明显大于 `read-timeout-ms`。
- `AccessGuardInterceptor` 只做 requestId + IP 白名单 + 上下文填充；Spring 在 `preHandle` 返 false 时不回调
  `afterCompletion`，MDC 必须在方法内 finally 清理。
- 真实客户端 IP 仅在「TCP 对端 ∈ `mc.security.trusted-proxies`」时才采信 `X-Forwarded-For`（从右往左取首个不可信）；
  `server.forward-headers-strategy=none` 不要改回 native。**加 nginx/网关反代必须先填 trusted-proxies**，否则白名单看到代理 IP 全拒。
- 渠道凭据 `access_key_secret`/`appSecret` **加密**（AES-GCM，读回显示 `******`），`accessKeyId`/`appId` 明文（设计如此）；
  管理员密码才是哈希。
- 签名优先级：模板 `signName` → 实例 `config.signName`，两处皆空则报错。
- 评审结论与待办见 `docs/11-代码评审.md`（6 项 MAJOR 已修 3：XFF/MDC/回调抢占，但后两项无运行期证据）。

### 对外发送接口

`POST /api/v1/messages`，体：`sceneCode` / `bizId` / `tenantId?` / `receiveType` / `receiveValue` / `variables` / `forceSend?` / `callbackUrl?`；
头 `X-MC-Send-Mode: ASYNC` 走异步。另有 `POST /api/v1/messages/preview`、`GET /api/v1/messages/{id}`、`GET /api/v1/messages`。

## 场景与模板现状（2026-12-13 12:2x）

| 场景 | 模板 id/版本 | 阿里云 Code | 变量 | 段数 |
|---|---|---|---|---|
| `AUTH_SMS_CODE` 登录验证码 | 4 v1 ACTIVE | SMS_512231197 | code | 1 |
| `TICKET_CREATED` 点检任务 | 6 v1 ACTIVE | SMS_512780741 | planName/deviceCount(INT)/planDate | 1 |
| `OPS_ALERT_TRIGGERED` 设备离线 | 7 v2 ACTIVE | SMS_512755790 | deviceName/deviceIp/time/location/tenantName（5 个全必填） | 2 |
| `WORK_ORDER_DISPATCH` 工单提醒 | 11 v1 ACTIVE | SMS_512846259 | orderNo/deviceName/tenantName/faultDesc | 2 |

- 四个场景**全部只绑 `aliyun_sms_prod`**（priority=1、fallbackEnabled=false），符合准则 2。
- 渠道实例：`aliyun_sms_prod`（ALIYUN_SMS，mock_enabled=0 真实投递，签名「慈溪思刊信息技术有限公司」，cn-hangzhou）、
  `wechat_mp_prod`（WECHAT_MP，mock_enabled=0）。
- 点检与工单是**不同业务事件**，不得挤进同一场景靠版本覆盖（会把已验证的模板顶成 OFFLINE）。
- 微信模板 `id=10` v2 ACTIVE 但**无渠道绑定**（孤立留档，不参与发送）；将来发微信须新建场景并在该场景重建模板（模板不能跨场景搬）。

## 踩坑清单（每条都真实踩过）

1. **管理端 `instanceCode` 必须全小写**（`^[a-z0-9][a-z0-9_-]{2,63}$`），`ALIYUN_SMS_PROD` 报 400002；`docs/03` 示例的大写是错的。
2. **响应 `code` 是字符串 `"0"`**，脚本判等用 `=="0"`，`== 0` 恒假。
3. **`/preview` 不是校验器**：不跑必填、不跑 strict、不跑类型转换，`code=0` 只代表能渲染。`/test` 端点也不读 `extJson`。
4. **平台无试运行态**，过校验即真实投递（曾因此多发一条短信）。
5. `receiveType` 只认 `MOBILE/OPENID/EMAIL/USER_ID`，传 `PHONE` 报 400002。
6. **中文 `bizId` 乱码**是 Git Bash heredoc 编码问题，非平台缺陷；bizId 一律用 ASCII。中文变量用「本地写 JSON → base64 → 远端 `base64 -d` → `curl --data-binary @file`」。
7. **脚本禁止 `cmd | grep -q`**：`pipefail` 下 grep 提前退出让管道变 141（SIGPIPE），已误判过 systemd 单元「未安装」。用 `grep -a -v` 过滤 SSH 的 post-quantum 告警。
8. 建模板要求 `sceneCode` 真实存在（404003）；绑渠道前置是「该场景在该渠道下已有 ACTIVE 模板」，顺序不能颠倒。
9. 短信模板 `strict_variables=1`、微信 `0`：并集变量在 preview 两边都过，真实发短信时多余变量报 **400006**。
10. 微信：**`content` 不参与发送**，实际下发 `data` 键值对，key 是 `thing2` 这类**不带 `.DATA`** 的名字，值 `{"value":…}`，映射靠模板 `extJson.fieldMapping`。
11. 微信**不生成 openid**（须业务侧网页授权/消息回调拿）；出口 IP `123.152.163.201` 未进公众号白名单（`40164`），
    故**至今未真实送达过一条微信**；加白名单前 OPENID 调用会落 `AUTH_ERROR` 终态且不自动重试。
12. 表结构易记错：`t_channel_instance.mock_enabled`（不是 mock_flag）、`t_message` 无 `third_party_msg_id`（在 `t_message_attempt`）、`t_template` 用 `third_party_template_id`（不是 code）。

## 错误码

`400002` 参数/能力不匹配（含唯一约束冲突）· `400003` 手机号非法 · `400004` 必填变量缺失 · `400005` 类型转换失败 ·
`400006` 严格变量多余 · `401005` IP 不在白名单 · `404001` 该渠道下无启用模板 · `404003` 场景不存在。
401001~401004 / 403001 已随鉴权下线（常量保留，勿复用编号）。

## 待办

- 访客审批 2 条模板（SMS_512676790 / SMS_512631808）需新建 `VISITOR_APPROVAL` 场景才能录入。
- 微信：出口 IP 加白 + 真实 openid；`mc.security.ip-whitelist`、`mc.callback.signing-secret` 仍为空。
- 代码评审遗留：M4 默认管理员口令、M5 微信 token 入日志、M6 缺测试；M2/M3 缺运行期证据。
- 文档：`docs/12` 变量表已修正（`OPS_ALERT_TRIGGERED` 实为 5 变量），`docs/03` 的 instanceCode 大写示例仍待改。
