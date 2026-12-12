# 企业统一消息发送平台 (message-center)

面向多业务系统的**统一消息出口**。业务系统只负责"发什么内容给谁"，平台负责"怎么可靠地送到"。

---

## 交付物索引

| 阶段 | 文档 | 内容 |
|---|---|---|
| ✅ 设计基线 | [docs/01-架构设计.md](docs/01-架构设计.md) | 技术选型、总体架构、权责边界、关系模型、消息契约、核心模块、调度时序 |
| ✅ 设计基线 | [docs/02-数据库设计.md](docs/02-数据库设计.md) | 16 张表完整 DDL、索引理由、状态机、容量规划 |
| ✅ 设计基线 | [docs/03-接口设计.md](docs/03-接口设计.md) | 签名算法、对外/管理 API、错误码、后台页面清单 |
| ✅ 设计基线 | [docs/04-监控与安全.md](docs/04-监控与安全.md) | Prometheus 指标、告警规则、密钥体系、脱敏、安全清单 |
| ✅ 设计基线 | [docs/05-落地计划.md](docs/05-落地计划.md) | Phase 1 范围、里程碑、22 项异常测试清单、验收标准 |
| ⏳ 待产出 | 源代码 | Phase 1 实现 |
| ⏳ 待产出 | 测试报告 | 依据 05 文档 3.4 清单逐项记录 |
| ⏳ 待产出 | 部署方案 | Ubuntu 22.04 部署手册 + 脚本 |

---

## 一页速览

### 技术栈

```
JDK 17 · Spring Boot 3.2 · MySQL 8.0 · Redis 7
有状态组件只有两个：MySQL + Redis（不引入 MQ、配置中心、调度框架）
```

### 核心链路

```
业务系统 ──POST /api/v1/messages──► 签名校验 ──► 参数校验 ──► 场景授权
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
| 接入方 | 03 第 1/3 节（签名 + 发送接口 + 回调） |
| 运维 | 04 全文 → 05 第 4.4 节 |
| 安全评审 | 04 第 2 节 → 02 第 2.1/3.1.3 节 |
"# message-center" 
