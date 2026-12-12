# 企业统一消息发送平台 (message-center)

面向多业务系统的**统一消息出口**。业务系统只负责"发什么内容给谁"，平台负责"怎么可靠地送到"。

---

## 交付物索引

| 阶段 | 交付物 | 内容 |
|---|---|---|
| ✅ 设计基线 | [docs/01-架构设计.md](docs/01-架构设计.md) | 技术选型、总体架构、权责边界、关系模型、消息契约、核心模块、调度时序 |
| ✅ 设计基线 | [docs/02-数据库设计.md](docs/02-数据库设计.md) | 16 张表完整 DDL、索引理由、状态机、容量规划 |
| ✅ 设计基线 | [docs/03-接口设计.md](docs/03-接口设计.md) | 无凭证接入约定、对外/管理 API 设计、错误码、后台页面清单 |
| ✅ 接口文档 | [docs/08-接口调用文档.md](docs/08-接口调用文档.md) | 照着能跑通的调用手册（调用示例、业务 API、回调契约、管理 API 清单） |
| ✅ 设计基线 | [docs/04-监控与安全.md](docs/04-监控与安全.md) | Prometheus 指标、告警规则、密钥体系、脱敏、安全清单 |
| ✅ 设计基线 | [docs/05-落地计划.md](docs/05-落地计划.md) | Phase 1 范围、里程碑、15 项踩坑清单、22 项异常测试清单 |
| ✅ 源代码 | 9 个 Maven 模块 | 见下方"工程结构" |
| ✅ 测试报告 | [docs/06-测试报告.md](docs/06-测试报告.md) | 50 项用例实测结果 + 7 个缺陷的根因与修复 |
| ✅ 部署方案 | [docs/07-部署方案.md](docs/07-部署方案.md) + [deploy/](deploy/) | Ubuntu 22.04 部署手册、一键安装与启停脚本、systemd 单元、Nginx 示例 |
| ✅ 部署自检 | [deploy/preflight.sh](deploy/preflight.sh) + [deploy/verify.sh](deploy/verify.sh) | 装前 11 组前置条件、装后 22 项连通性验证，失败即给出可复制的修复命令 |
| ✅ 库表初始化 | [deploy/db-init.sh](deploy/db-init.sh) | 按正确顺序串起 建库授权→建表→灌配置→表级授权（顺序反了会报 1146/1147） |
| ✅ 接口文档 | [docs/08-接口调用文档.md](docs/08-接口调用文档.md) | 照着能跑通的调用手册（签名示例、业务 API、回调契约、管理 API 清单） |
| ✅ 联调手册 | [docs/09-渠道联调手册.md](docs/09-渠道联调手册.md) | 阿里云/微信错误码 → 归类 → 是否重试 → 处置全表，真实渠道联调 7 步与上线清单 |
| ✅ 部署记录 | [docs/10-部署记录.md](docs/10-部署记录.md) | 真机（115.159.194.149）部署实测：资源体检、8081/JVM 收口决策、验证结果、5 个部署期缺陷 |
| ✅ 测试脚本 | [scripts/smoke_test.py](scripts/smoke_test.py) | 50 项自动化验收，纯标准库，可直接在生产复制品上回归 |
| ✅ 联调工具 | [scripts/channel_drill.py](scripts/channel_drill.py) | 打一条真实短信/微信并跟踪到终态，用于真实渠道联调与上线验收 |
| ✅ 部署验收 | [scripts/deploy_e2e.py](scripts/deploy_e2e.py) | 真实端到端：建场景/模板/渠道 → 发送 → 幂等 → 清理，跑完不留脏数据 |

### 工程结构

```
message-center/
├── pom.xml                    聚合 POM（9 模块）
├── mc-common/                 ApiResult、ErrorCode、异常、雪花ID、脱敏、哈希
├── mc-domain/                 16 张表实体 + Mapper + 枚举
├── mc-infrastructure/         Redis(Lua 限流/锁)、AES-GCM、MyBatis、线程池、指标
├── mc-auth/                   HMAC 验签、凭证缓存、nonce、IP 白名单
├── mc-channel/
│   ├─ mc-channel-api/         MessageChannelSender SPI（新增渠道只依赖这里）
│   └─ mc-channel-impl/        阿里云短信、微信服务号、Mock
├── mc-core/                   受理责任链、路由、模板渲染、调度、重试、回调、查询
├── mc-api/                    对外 Controller + 请求上下文/白名单拦截器
├── mc-admin/                  管理 Controller + JWT + 审计
├── mc-bootstrap/              启动类、application-{dev,test,prod}.yml、db/*.sql
├── deploy/                   install.sh / preflight.sh / db-init.sh / verify.sh
│                             ctl.sh / systemd / nginx / init-db.sql
└── scripts/
    ├── smoke_test.py         50 项验收回归（跑在 MOCK 上）
    ├── channel_drill.py      真实渠道联调探针（发一条、盯到底）
    └── deploy_e2e.py         部署后的真实端到端（建→发→幂等→清理）
```

---

## 快速开始（本地 3 分钟）

```bash
# 1. 依赖：JDK 17+、Maven、MySQL 8.0.13+、Redis 6+
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS message_center DEFAULT CHARSET utf8mb4"

# 2. 构建
mvn -DskipTests package

# 3. 启动（dev profile 会自动建表并灌初始数据）
export MC_MASTER_KEY=$(openssl rand -base64 32)
export MC_DB_PASSWORD='你的数据库密码'
java -jar mc-bootstrap/target/message-center.jar --spring.profiles.active=dev

# 4. 健康检查
curl -s localhost:8080/actuator/health

# 5. 跑验收（50 项，含 MOCK 链路、重试死信、回调验签）
python3 scripts/smoke_test.py
```

首次启动会自动创建管理员 `admin`，密码取自 `MC_ADMIN_PASSWORD`（默认 `Admin@12345`），**登录后请立即修改**。


---

## 一页速览

### 技术栈

```
JDK 17 · Spring Boot 3.2 · MySQL 8.0 · Redis 7
有状态组件只有两个：MySQL + Redis（不引入 MQ、配置中心、调度框架）
```

### 核心链路

```
业务系统 ──POST /api/v1/messages──► IP 白名单 ──► 参数校验 ──► 场景校验
   │                                                      │
   │                                              黑名单 ──► 幂等去重 ──► 限流
   │                                                      │
   │                            sceneCode 路由 ◄───────────┘
   │                                 │
   │                           模板解析 + 变量校验 + 渲染
   │                                 │
   │                            落库 ACCEPTED
   │                                 │
   ◄── 同步结果 / 202 受理 ──────────┤
                                     ▼
                              渠道发送（短信/微信）
                                     │
                          成功 ──► SUCCESS ──► 回调
                          可重试 ──► 1m/5m/15m ──► 耗尽转死信 ──► 回调
                          不可重试 ──► FAILED ──► 回调
```

### 五个关键设计决策

| 决策 | 理由 |
|---|---|
| **不 fork austin，借鉴后重写** | austin 依赖 Apollo + xxl-job + Kafka，裁剪成本 > 重写成本；但保留其渠道 SPI、责任链、模板/数据分离三个思想 |
| **不引入 MQ，用 DB 队列** | 日 50 万以内单表无压力；DB 任务表可查、可改、可人工干预；抢占用 `UPDATE ... WHERE status=?` 无锁 |
| **模板按 (sceneCode, channelType) 版本化** | 同一业务事件在短信/微信/邮件上的内容形态完全不同，单一 content 必然退化为渠道 `if` 分支 |
| **tenantId 只做溯源，不参与路由** | 否则平台变成租户配置系统，配置量随"租户×场景×渠道"爆炸；99% 差异可用变量表达 |
| **自研白名单占位符渲染，禁用表达式引擎** | 模板内容由管理台配置，FreeMarker/SpEL 等于开放 RCE 入口 |

### 数据模型（16 张表）

```
配置类                          运行态                    治理类
├─ t_app          接入方        ├─ t_message           ├─ t_message_op_log
├─ t_scene        场景(路由键)   ├─ t_message_attempt   ├─ t_audit_log
├─ t_app_scene    授权          ├─ t_callback_task     ├─ t_sys_config
├─ t_template     模板版本      │                       └─ t_admin_user
├─ t_template_history 变更快照  │
├─ t_channel_instance 渠道实例  │
├─ t_scene_channel    渠道绑定  │
├─ t_blacklist        黑名单    │
└─ t_rate_limit_rule  限流      │
```

**三条强约束（DB 层强制，不靠应用判断）**

1. `uk_app_key` / `uk_scene_code` — 标识唯一且不可复用
2. `uk_dedup (sha256(scene|tenant|biz))` — 幂等最终防线
3. `uk_scene_primary` + 生成列 — 保证单场景单主渠道

### 接口一览

| 方法 | 路径 | 用途 |
|---|---|---|
| POST | `/api/v1/messages` | 发送消息（同步/异步） |
| GET | `/api/v1/messages/{messageId}` | 查询状态 |
| POST | `/api/v1/messages/preview` | 渲染预览（不发送，联调用） |
| POST | `/api/v1/messages/{id}/cancel` | 取消（重试间隙） |
| POST | `{callbackUrl}` | 平台 → 业务方回执回调 |
| — | `/admin/v1/**` | 管理接口（接入方/场景/模板/渠道/日志/黑名单/限流/配置） |

**认证**：`X-MC-Access-Key` + `X-MC-Timestamp` + `X-MC-Nonce` + `X-MC-Signature`
`Signature = Base64(HMAC-SHA256(secret, METHOD\nPATH\nQUERY\nSHA256(body)\nts\nnonce))`

### 部署形态

```
Nginx (TLS/限流)  ──►  message-center ×N (无状态)  ──►  MySQL 主从
                                                    └──►  Redis 主从
```

无状态设计：去重靠 DB 唯一索引、限流靠 Redis Lua、任务抢占靠 DB 乐观锁 —— 实例间无需协调。

---

## Phase 1 范围（本次建设）

**做**：接入鉴权 · sceneCode 路由 · 全局模板 · 短信 + 微信服务号 · 发送日志 · 基础重试 · 幂等 · 限流 · 黑名单 · MOCK · 管理 API · 监控

**不做**：前端页面 · 多渠道回退 · 模板灰度 · 邮件/企业微信/PushPlus/站内信 · 统计报表 · 租户级策略 · MQTT/WebSocket

详见 [05-落地计划.md](docs/05-落地计划.md)。

---

## 阅读建议

| 角色 | 建议顺序 |
|---|---|
| 架构评审 | 01 全文 → 02 第 0/1/6 节 → 05 第 2/5 节 |
| 后端开发 | 01 第 5/6 节 → 02 全文 → 03 第 1/3 节 → 05 第 3.3 节（踩坑清单） |
| 接入方 | **08 全文**（无凭证调用示例 + 发送接口 + 回调验签）→ 03 第 1/3 节（设计推导） |
| 运维 | **07 全文**（部署/升级/备份/告警）→ 04 全文 |
| 安全评审 | 04 第 2 节 → 02 第 2.1/3.1.3 节 |

