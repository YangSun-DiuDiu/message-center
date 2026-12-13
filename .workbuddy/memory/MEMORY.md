# 项目长期上下文

> ## ⚠ 强制准则（用户明令，每次会话都必须遵守）
>
> **遇到不熟悉的功能，不要立即从零实现，先检索 GitHub 上同类的开源项目，比较实现思路，借鉴经过验证的设计。**
>
> 执行要求：
> - 动手写代码前，先确认自己是否真的「熟悉」这块功能。不确定就按不熟悉处理。
> - 先查同类开源项目的实现（GitHub 检索 / 读源码），比较几种思路的取舍，再决定怎么做。
> - 借鉴的是**经过验证的设计**，不是照抄。说明为什么采用或改造了某个方案。
> - 本项目已有约定优先于外部方案：外部设计与本仓库既有实践冲突时，先说明冲突点再取舍。
>
> **2. 一个场景只绑定一种渠道 —— 要么微信，要么短信，绝不允许同一场景挂多渠道。**
>
> 执行要求：
> - 配置时 `PUT /admin/v1/scenes/{sceneCode}/channels` 的 `channels` 数组**只放一个元素**，
>   `priority=1`、`fallbackEnabled=false`。多放一个即使 priority≥2 也违反本条。
> - 同一业务事件要同时发短信和微信，**必须拆成两个场景**（如 `OPS_ALERT_TRIGGERED` 与
>   `OPS_ALERT_TRIGGERED_WX`），由业务方按渠道选场景；**不得靠 priority 在同一场景里扇出**。
> - 单渠道场景的 `receiveType` 必须与渠道能力匹配（`ALIYUN_SMS` 只吃 `MOBILE`、
>   `WECHAT_MP` 只吃 `OPENID`），传错会被 `SceneRouter` 以 **400002**
>   「所有渠道均不支持接收人类型 X」拒掉。
> - **现在库层已能物理拦截**（2026-12-13 09:1x 起）：`t_scene_channel` 新增生成列
>   `active_flag = IF(status=1,1,NULL)` + 唯一索引 `uk_scene_active(scene_code, active_flag)`，
>   同一场景只允许一条启用绑定。违规提交报 `Duplicate entry` → 被全局异常处理器映射为
>   **400002「存在唯一约束冲突…」**，文案**不会**提示「一场景只能绑一个渠道」，别误判成并发问题。
>   `status=0` 的停用绑定不受限（`active_flag` 为 NULL，NULL 间不冲突）。
>   旧的 `uk_scene_primary(scene_code, primary_flag)` 仍保留，只保证单主渠道，不足以拦住备用绑定。
> - 业务校验仍在前：场景在该渠道下无 ACTIVE 模板时先报 **404001**，到不了库层约束。
> - `SceneRouter` 仍按 priority 升序做「能力匹配顺延」，代码层面不认这条约定，靠库约束兜底。
> - 已存在的多绑定一律视为**待整改的违规配置**，新增/调整场景时不得以此为先例。
> - `PUT .../channels` 是**整体覆盖**，改绑定时必须带全量目标列表，漏写会把已有绑定清掉。

## 这是什么

企业消息发送平台（后端 + 管理端 API，无前端）。9 个 Maven 模块，Spring Boot 3.2.5 / JDK 17 目标，
MyBatis-Plus + MySQL 8 + Redis。**单租户、无凭证接入**（2026-12-12 起，仅全局 IP 白名单把关），
平台负责受理、渲染、渠道路由、发送、重试、死信、回调与审计。

## 代码仓库与工作目录（2026-12-12 起以此为准）

| 项目 | 值 |
|---|---|
| **权威工作目录** | **`E:\gitee\message-center`** —— 唯一正式副本，含完整提交历史 |
| Git 仓库 | 独立仓库，分支 `main` **已跟踪 origin/main**，209 个已跟踪文件，HEAD `15dd7df` |
| 远端 | `https://github.com/YangSun-DiuDiu/message-center.git`（2026-12-12 20:2x 首次推送成功） |
| 项目上下文 | 本文件与 `.workbuddy/memory/YYYY-MM-DD.md`，均已纳入版本库 |
| 凭据本地副本 | `.workbuddy/memory/deploy-secrets.local.md`（已 gitignore，**严禁入库**） |
| 已废弃副本 | `C:\Users\Administrator\WorkBuddy\cupc-zs19sad0w0000\message-center 2`（瘦副本，无 `.git`，内容为 E 盘子集） |

注意：`C:\Users\Administrator\.git` 存在一个家目录级 Git 仓库（被误 init），在该目录下执行
`git add -A` 会把整个用户主目录纳入版本控制。**任何 git 操作都要在 `E:\gitee\message-center` 内显式执行。**

推送相关（2026-12-12 首次推送踩到的）：
- 认证走 Windows 凭据管理器（`credential.helper=manager`，账号 `4742224`），GCM 已有缓存凭据，
  非交互下带 `GIT_TERMINAL_PROMPT=0 GCM_INTERACTIVE=never` 即可推送。**仓库未配 user.email，
  已用仓库级 `user.email=4742224@qq.com` 补齐（与历史提交作者一致）。**
- 远端原有 GitHub 自动生成的 `Initial commit`（仅 1 行 README），与本地历史不相干；
  用 `git merge --allow-unrelated-histories` 合入、README 冲突取本地版本（`--ours`）。
  **不要用 force push 覆盖远端历史。**

## 生产部署（2026-12-12 16:24 首次 · 20:24 升级为单租户版）

| 项目 | 值 |
|---|---|
| **当前运行版本** | **`main@14ce66e`**（单租户版，20:24 上线，启动 7.19s，RSS 645 MB） |
| 主机 | **`192.168.1.55`**（主机名 `unicom`，内网；SSH 22 / MySQL 3306 / Redis 6379 可达） |
| 规格 | 8 vCPU / 15.9 GiB 内存（部署后可用 12.6 GiB）/ 28 GB 磁盘（剩 7.7 G，71% 已用） |
| 操作系统 | **Ubuntu 20.04.6 LTS (Focal)**，内核 5.4.0-216 —— ⚠️ 低于设计要求的 22.04+ |
| **业务部署目录** | **`/opt/message-center`** |
| 配置目录 | `/etc/message-center/message-center.env`（root:messagecenter，640） |
| 日志目录 | `/opt/message-center/logs/message-center.log`（另有 journalctl -u message-center） |
| 程序入口 | `/opt/message-center/message-center.jar`（systemd 单元 `message-center.service`） |
| 备份位置 | `/root/message-center.jar.bak-20261212-2024`、`/root/message_center-20261212-2024.sql.gz` |
| 运维脚本 | `/opt/message-center/deploy/{preflight,db-init,verify,ctl}.sh` |
| 联调脚本 | `/opt/message-center/scripts/{channel_drill,deploy_e2e}.py` |
| **监听端口** | **8091**（8080=nams-server、8081=nams-gateway、8082/8090 均被占用） |
| 运行用户 | `messagecenter`（系统用户，nologin） |
| 数据库 | 本机 MySQL 8.0.42，库 `message_center`，应用账号 `mc_app@127.0.0.1`（24 位随机口令） |
| Redis | 本机 **5.0.7**，db 0，无密码，`maxmemory=0` + `noeviction`，键前缀 `mc:` |
| JDK | OpenJDK 21.0.7（jar 为 17 target） |
| nginx | 已跑在 80，`sites-enabled` 只有 `apihub.conf`；**未为 message-center 增加反代** |

**上线后仍缺的两项配置**（接入真实业务前必须补，写进 env 后 restart）：
`mc.security.ip-whitelist` 为空 = 任何能连 8091 的机器可调用；`mc.callback.signing-secret`
为空 = 回调不带签名头。当前业务未接入（`t_message`=0），属可接受临时状态。

> 上一台生产机 `115.159.194.149`（腾讯云 Ubuntu 24.04，端口 8081）已停用，
> 其部署过程与修复记录保留在 `docs/10-部署记录.md` §1~§5，本节起以 192.168.1.55 为准。

### JVM 参数（drop-in 覆盖随包的 -Xms2g）

`/etc/systemd/system/message-center.service.d/jvm.conf`

```
-Xms512m -Xmx1g -XX:MaxMetaspaceSize=256m -XX:ReservedCodeCacheSize=64m
-XX:MaxDirectMemorySize=64m -XX:+UseG1GC -XX:MaxGCPauseMillis=200
-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/opt/message-center/logs
```

实测 RSS 约 620 MB。本机内存充裕，但同机还跑着 nams-server、nams-gateway、wvp、apihub
等多套 Java，留出余量比压榨堆更有价值。

### 端口怎么配（改端口只看这里）

端口**不再写死在脚本里**，取值链为：env 文件 `MC_SERVER_PORT` → 进程环境 → 8080。

```bash
MC_SERVER_PORT=8091   # 供 ctl.sh / verify.sh / deploy_e2e.py 拼健康检查地址
SERVER_PORT=8091      # Spring Boot 真正读取的键，两者必须一致
```

改端口只动 `/etc/message-center/message-center.env` 这两行，然后 `systemctl restart message-center`。

### 常用命令

```bash
systemctl status message-center / restart message-center
journalctl -u message-center -f
/opt/message-center/deploy/ctl.sh {start|stop|restart|status|health|logs|preflight|verify}
/opt/message-center/deploy/verify.sh          # 自动按 env 里的端口探测
mysql -uroot message_center                   # OS root 走 auth_socket，仅 unix socket 有效
mysql -uroot -h localhost ...                 # db-init.sh 必须带 -h localhost 才走 socket

# 端到端验收：必须在服务器本地跑，且必须显式指定 8091
set -a; . /etc/message-center/message-center.env; set +a
cd /opt/message-center && MC_BASE_URL=http://127.0.0.1:8091 python3 scripts/deploy_e2e.py
# ⚠️ deploy_e2e.py 的默认端口是 8081，不指定 MC_BASE_URL 会连不上而误判故障
```

### 从本机操作服务器（本地没有 sshpass / paramiko）

`pip install paramiko` 在本机装不上（超时）。可用 OpenSSH 10.3 的 askpass 强制模式：

```bash
cat > /tmp/mc-askpass.sh <<'EOF'
#!/bin/sh
printf '%s\n' "$MC_SSH_PASS"
EOF
chmod +x /tmp/mc-askpass.sh
export MC_SSH_PASS=$(awk -F'`' '$2=="root"{print $4}' .workbuddy/memory/deploy-secrets.local.md)
export SSH_ASKPASS=/tmp/mc-askpass.sh SSH_ASKPASS_REQUIRE=force DISPLAY=:0
ssh -o PreferredAuthentications=password -o PubkeyAuthentication=no root@192.168.1.55 '命令'
scp -o PreferredAuthentications=password -o PubkeyAuthentication=no 本地文件 root@192.168.1.55:/tmp/
```

密码从凭据文件读进环境变量，askpass 脚本本身不含明文。**不要把明文写进命令行或脚本。**
远程 MySQL 也可从本机直连：`sadmin@%` 允许远程，
`mysql -h 192.168.1.55 -u sadmin -p'口令' -N -B -e "..."`（`-N -B` + `grep -a` 才能正常看中文输出）。

### 口令存放

真实口令**不入库、不进 git**：服务器上 `/root/.mc-deploy-secrets`（600），本地副本
`.workbuddy/memory/deploy-secrets.local.md`（已 gitignore）。`MC_MASTER_KEY` 在
`/etc/message-center/message-center.env`，丢失则所有渠道凭据不可解密。

## 这台机器的既有环境（改动前必须先看）

- **同一台机器上还有多套业务**：`/opt` 下有 `nams-server`、`nams-gateway`、`nams-ui`、
  `apihub-server`、`apihub-ui`、`wvp-GB28181-pro`、`categraf`。其中
  `netsight-server.jar` 占 **8080**、`nams-gateway` 占 **8081**，8082/8090 同样被占。
  **改端口前先 `ss -lntp` 确认，别抢别人的。**
- MySQL 里已有 `netsight` / `apihub` / `modelapi` / `n9e` / `n9e_v6` / `wvp` / `wvp2` /
  `ry-vue*` 等多个库（还有一个库名带全角分号的脏数据 `wvp；`）。**只动 `message_center`，别碰其它库。**
- `sadmin@%` 是 `caching_sha2_password`，**带 `WITH GRANT OPTION`**（与旧机不同，旧机无授权权）。
  但 `root@%` 是 `auth_socket`，因此 `mysql -uroot` 只在 **unix socket** 下免密；
  `-h 127.0.0.1` 走 TCP 会认证失败 —— `db-init.sh` 必须传 `-h localhost`。
- `/etc/apt/sources.list` 是 focal(20.04) 阿里云源，与系统版本匹配；但其中
  `deb [arch=amd64] https://download.docker.com/linux/ubuntu focal stable` 已被 Docker 官方下线，
  导致 `apt-get update` 必报 `does not have a Release file`。**已注释该行**，
  备份在 `/etc/apt/sources.list.bak-20261212`。恢复方式：把该行开头的 `#` 去掉。
- Redis `bind 0.0.0.0` + 无密码 + `maxmemory=0`，且同机其它系统也在用同一个实例。
  **未改动**（改密码或 bind 会打断既有系统）。`noeviction` 对去重键是安全的。
- `ulimit -n` 软限偏小，systemd 单元已设 `LimitNOFILE=65535`，**必须走 systemd 启动**，别手工 `java -jar`。

## 契约与实现中容易踩的点（已固化在代码注释里）

- **鉴权已删除**（2026-12-12）：不再有 accessKey/accessSecret/时间戳/nonce/签名，
  改**单租户**。请求体不再有 `appKey`，落库的 `t_message.app_key` 恒等于
  `mc.security.tenant-name`（默认 `default`），只用于溯源统计。
- 现在唯一的访问控制是 `mc.security.ip-whitelist`（逗号分隔，支持 CIDR，空=不限）。
  调用方无凭证 ⇒ **生产必须靠网络隔离兜底**，别把端口暴露到不可信网络。
- 场景授权（`t_app_scene` / `SceneService.isAuthorized`）已删除；`t_app` 退化为运维档案，
  管理端 CRUD 保留但不再影响鉴权。`forceSend`/`MOCK` 改为全局开关
  （`mc.security.force-send-enabled` / `mock-enabled`），全局 QPS 为 `qps-limit`。
- 回调签名改为**全局密钥** `mc.callback.signing-secret`（HMAC-SHA256(secret, ts+"\n"+sha256(body))）；
  留空则**不下发** `X-MC-Signature` / `X-MC-Timestamp` 两个头。
- 去重键 `sha256(scene|tenant|biz)`，Redis SETNX 只是前置快筛，权威是 DB 唯一索引 `uk_dedup`；
  所以 Redis 键被驱逐只会多一次 DB 查询，不会重复发送。
- 去重命中返回 **code=0 + 首次 messageId + duplicated=true**，不是错误码。
- 错误码：`401005` IP 不在白名单、`400003` 接收人格式非法、`404003` 场景不存在；
  401001/401002/401003/401004/403001 已随鉴权下线（常量保留，勿复用编号）。
- 渠道凭据 `access_key_secret` 必须**加密**（AES-GCM），管理员密码才是哈希。
- 脚本里禁止 `cmd | grep -q`：`pipefail` 下 grep 提前退出会让管道变成 141（SIGPIPE），
  已因此误判过 systemd 单元「未安装」。
- 场景绑渠道的前置条件是「该场景在该渠道下已有 ACTIVE 模板」，否则报 TEMPLATE_NOT_FOUND。
- **真实客户端 IP 只在「TCP 对端 ∈ `mc.security.trusted-proxies`」时才采信 `X-Forwarded-For`**
  （从右往左跳过可信代理取首个不可信地址）。该列表默认空 = 只认 `getRemoteAddr()`；
  `server.forward-headers-strategy=none`，不要改回 native（内网客户端伪造 XFF 会被 Tomcat 采纳）。
  **给本服务加 nginx/网关反代时必须先填这个列表**，否则 IP 白名单会看到代理 IP 而全拒。
- `t_callback_task.status`：0 待发 / 1 成功 / 2 失败待重试 / 3 放弃 / **4 投递中**。
  回调投递靠 `tryClaim`（单语句原子抢占，120s 超时回收）互斥，不再依赖调度锁；
  `mc.callback.stuck-timeout-sec` 必须明显大于 `read-timeout-ms`。
- 对外 API 拦截器 `AccessGuardInterceptor` 只做 requestId + IP 白名单 + 上下文填充；
  Spring 在 `preHandle` 返回 false 时不回调 `afterCompletion`，MDC 必须在方法内 finally 清理。
- 代码评审结论与待办在 `docs/11-代码评审.md`（6 项 MAJOR，已修 3 项：XFF / MDC / 回调抢占）。

- **管理端 `instanceCode` 必须全小写**（`^[a-z0-9][a-z0-9_-]{2,63}$`），`ALIYUN_SMS_PROD` 报 400002；
  **`docs/03` 的示例写的是大写，以实现为准**。
- **接口响应里的 `code` 是字符串 `"0"`**，脚本判等用 `=="0"`，用 `== 0` 恒为假。
- **建模板要求 `sceneCode` 真实存在**（404003），没场景的第三方模板录不进平台；
  绑渠道前置是「该场景在该渠道下已有 ACTIVE 模板」，顺序不能颠倒。
- 阿里云渠道 `config`：`accessKeySecret` 落库加密、读取返回 `******`；`accessKeyId` 明文返回（设计如此）。
  发送时签名优先取模板 `signName`，回退实例 `config.signName`，两处皆空则报错。
- **场景清单（4 个，2026-12-13 12:2x 起，每个只绑 `aliyun_sms_prod`）**：
  `AUTH_SMS_CODE`→登录验证码（模板 id=4 / `SMS_512231197`）；
  `TICKET_CREATED`→**点检任务**（id=6 / `SMS_512780741`，变量 planName/deviceCount(INT)/planDate）；
  `OPS_ALERT_TRIGGERED`→设备离线五变量（id=7 / `SMS_512755790`，74 字 2 段）；
  `WORK_ORDER_DISPATCH`→**工单提醒**（id=11 / `SMS_512846259`，变量 orderNo/deviceName/tenantName/faultDesc，
  渲染 80 字 **2 段**）。点检与工单是**不同业务事件**，不得挤进同一场景靠版本覆盖。
- 微信公众号渠道（`docs/13`）：实例 `wechat_mp_prod`，`appSecret` 加密、`appId` 明文（同上规律）。
  三个必须记住的点：
  1. **路由按 `receiveType` 选渠道**（不是 priority 抢占）：MOBILE→短信、OPENID→微信。
     代码层面同一场景可以同时挂两条绑定，但**按强制准则 2，配置时只允许一个渠道** ——
     要双通道就拆两个场景。`SceneRouter` 的顺延只是「主渠道不支持该接收人类型」的能力匹配。
  2. **微信模板的 `content` 不发送**，只做平台渲染/审计；实际下发 `data` 键值对，
     key 是 `thing2` 这类**不带 `.DATA`** 的名字，值为 `{"value":…}`，映射靠模板 `extJson.fieldMapping`
  3. **平台不生成 openid**，须业务侧经网页授权/消息回调获取 —— 刻意不承担
  当前阻塞：出口 IP `123.152.163.201` 未进公众号白名单（`40164`），故**尚未真实送达过一条**；
  加白名单前 OPENID 调用会记 `AUTH_ERROR` 终态且不自动重试。
  **当前绑定状态**（2026-12-13 09:1x 整改后）：`OPS_ALERT_TRIGGERED` **只绑 `aliyun_sms_prod`**，
  微信绑定已删除；微信模板 `id=10` 保留为 ACTIVE 但**无渠道绑定**（孤立留档，不参与发送）。
  将来真要发微信须新建场景并在该场景重建模板（模板不能跨场景搬）。
- **`/preview` 不是校验器**：不跑必填、不跑 `strictVariables`、不跑类型转换，`code=0` 只代表能渲染。
  同理 `/test` 端点不读模板 `extJson`，验证不了 `fieldMapping`/`url`。
- **短信模板 `strict_variables=1`、微信模板 `0`**：一份"并集变量"在 preview 两边都过，真实发送时
  短信侧多余变量报 **400006**。按强制准则 2 拆场景后可自然规避（每个场景只有一个渠道），
  但把同一份变量原样投给两个场景仍会踩到，要么按场景传参，要么把短信模板改 strict=false（需新起版本）。
