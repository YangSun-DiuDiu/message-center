-- =====================================================================
--  企业消息中心 - 表结构
--  适用 MySQL 8.0.13+（依赖 STORED 生成列，5.7 不支持）
--  本脚本幂等：可重复执行，仅创建缺失的表
-- =====================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. t_app 接入方
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app (
  id                     BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  app_key                VARCHAR(64)     NOT NULL                COMMENT '接入方唯一标识，创建后不可修改',
  app_secret_cipher      VARCHAR(512)    NOT NULL                COMMENT 'accessSecret 的 AES-256-GCM 密文',
  app_secret_prev_cipher VARCHAR(512)    DEFAULT NULL            COMMENT '上一代密钥密文，轮换过渡期使用',
  secret_rotate_at       DATETIME(3)     DEFAULT NULL            COMMENT '密钥轮换时间，过期后 prev 失效',
  app_name               VARCHAR(128)    NOT NULL                COMMENT '接入方名称，如"运维管理平台"',
  status                 TINYINT         NOT NULL DEFAULT 1      COMMENT '0禁用 1启用',
  ip_whitelist           VARCHAR(512)    DEFAULT NULL            COMMENT '逗号分隔，支持 CIDR；NULL=不限',
  record_reject_log      TINYINT         NOT NULL DEFAULT 1      COMMENT '是否记录被拒绝的请求',
  force_send_enabled     TINYINT         NOT NULL DEFAULT 0      COMMENT '是否允许 forceSend 绕过幂等与黑名单',
  mock_enabled           TINYINT         NOT NULL DEFAULT 0      COMMENT '接入方级 MOCK',
  qps_limit              INT             NOT NULL DEFAULT 50     COMMENT '接入方级 QPS 上限，0=不限',
  contact                VARCHAR(128)    DEFAULT NULL            COMMENT '技术联系人',
  remark                 VARCHAR(255)    DEFAULT NULL,
  created_by             VARCHAR(64)     DEFAULT NULL,
  created_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by             VARCHAR(64)     DEFAULT NULL,
  updated_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  deleted                TINYINT         NOT NULL DEFAULT 0      COMMENT '软删标记；appKey 不复用',
  PRIMARY KEY (id),
  UNIQUE KEY uk_app_key (app_key),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入方';

-- ---------------------------------------------------------------------
-- 2. t_scene 场景
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_scene (
  id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  scene_code           VARCHAR(64)     NOT NULL              COMMENT '全局唯一场景码，路由主键，创建后不可改',
  scene_name           VARCHAR(128)    NOT NULL              COMMENT '场景名称',
  biz_domain           VARCHAR(32)     DEFAULT NULL          COMMENT '业务域：OPS/TICKET/ALERT/APPROVAL/AUTH',
  scene_group_code     VARCHAR(64)     DEFAULT NULL          COMMENT '扩展位：场景分组，Phase1 为 NULL',
  channel_pool_code    VARCHAR(64)     DEFAULT NULL          COMMENT '扩展位：渠道池，Phase1 为 NULL',
  allow_fallback       TINYINT         NOT NULL DEFAULT 0    COMMENT '是否允许主渠道失败后切备用渠道',
  fallback_delay_ms    INT             NOT NULL DEFAULT 0    COMMENT '切备用前的等待毫秒',
  dedup_window_seconds INT             NOT NULL DEFAULT 86400 COMMENT '幂等窗口(秒)，仅用于 Redis 前置缓存 TTL',
  retry_policy_json    VARCHAR(512)    DEFAULT NULL          COMMENT '覆盖全局重试阶梯，如 [60,300,900]',
  max_retry            INT             NOT NULL DEFAULT 3    COMMENT '最大重试次数',
  default_receive_type VARCHAR(16)     DEFAULT NULL          COMMENT '默认接收人类型，仅文档提示',
  mock_enabled         TINYINT         NOT NULL DEFAULT 0    COMMENT '场景级 MOCK',
  status               TINYINT         NOT NULL DEFAULT 1    COMMENT '0停用 1启用',
  description          VARCHAR(512)    DEFAULT NULL,
  created_by           VARCHAR(64)     DEFAULT NULL,
  created_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by           VARCHAR(64)     DEFAULT NULL,
  updated_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_scene_code (scene_code),
  KEY idx_biz_domain (biz_domain),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场景（路由主键）';

-- ---------------------------------------------------------------------
-- 3. t_app_scene 接入方场景授权（平台唯一权限边界）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_scene (
  id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  app_key    VARCHAR(64)     NOT NULL,
  scene_code VARCHAR(64)     NOT NULL,
  status     TINYINT         NOT NULL DEFAULT 1  COMMENT '0撤销 1授权',
  remark     VARCHAR(255)    DEFAULT NULL,
  created_by VARCHAR(64)     DEFAULT NULL,
  created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_app_scene (app_key, scene_code),
  KEY idx_scene (scene_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入方-场景授权关系';

-- ---------------------------------------------------------------------
-- 4. t_template 模板（按场景+渠道版本化）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_template (
  id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  scene_code              VARCHAR(64)     NOT NULL            COMMENT '所属场景',
  scene_group_code        VARCHAR(64)     DEFAULT NULL        COMMENT '扩展位，Phase1 为 NULL',
  channel_type            VARCHAR(32)     NOT NULL            COMMENT '同一场景每渠道一套版本序列',
  version                 INT             NOT NULL            COMMENT '版本号，同 (scene,channel) 下自增',
  status                  VARCHAR(16)     NOT NULL            COMMENT 'DRAFT/GRAY/ACTIVE/OFFLINE',
  title                   VARCHAR(255)    DEFAULT NULL        COMMENT '邮件主题、站内信标题',
  content                 TEXT            NOT NULL            COMMENT '含 ${var} 占位符的模板正文',
  third_party_template_id VARCHAR(128)    DEFAULT NULL        COMMENT '第三方物理模板号',
  sign_name               VARCHAR(64)     DEFAULT NULL        COMMENT '短信签名；NULL 取实例默认',
  variables_json          TEXT            NOT NULL            COMMENT '变量契约 JSON',
  strict_variables        TINYINT         NOT NULL DEFAULT 0  COMMENT '1=未定义变量即拒绝',
  ext_json                VARCHAR(1024)   DEFAULT NULL        COMMENT '渠道扩展配置',
  gray_rule_json          VARCHAR(512)    DEFAULT NULL        COMMENT '灰度规则',
  change_summary          VARCHAR(255)    DEFAULT NULL        COMMENT '变更摘要',
  effective_at            DATETIME(3)     DEFAULT NULL        COMMENT '定时生效时间，NULL=立即',
  created_by              VARCHAR(64)     NOT NULL,
  created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by              VARCHAR(64)     DEFAULT NULL,
  updated_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_scene_channel_version (scene_code, channel_type, version),
  KEY idx_scene_channel_status (scene_code, channel_type, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板（按场景+渠道版本化）';

-- ---------------------------------------------------------------------
-- 5. t_template_history 模板变更快照（回滚依据）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_template_history (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  template_id    BIGINT UNSIGNED NOT NULL,
  scene_code     VARCHAR(64)     NOT NULL,
  channel_type   VARCHAR(32)     NOT NULL,
  version        INT             NOT NULL,
  action         VARCHAR(24)     NOT NULL COMMENT 'CREATE/UPDATE/PUBLISH/GRAY/PROMOTE/OFFLINE/ROLLBACK',
  snapshot_json  MEDIUMTEXT      NOT NULL COMMENT '变更后的完整快照',
  change_summary VARCHAR(255)    DEFAULT NULL,
  operator       VARCHAR(64)     NOT NULL COMMENT '操作人账号',
  operator_ip    VARCHAR(64)     DEFAULT NULL,
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_template (template_id, id),
  KEY idx_scene (scene_code, channel_type, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板变更历史（审计+回滚依据）';

-- ---------------------------------------------------------------------
-- 6. t_channel_instance 渠道实例（全局）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_channel_instance (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  instance_code VARCHAR(64)     NOT NULL            COMMENT '实例编码，如 ALIYUN_SMS_PROD',
  channel_type  VARCHAR(32)     NOT NULL            COMMENT 'ALIYUN_SMS/WECHAT_MP/WECOM_APP/EMAIL/PUSHPLUS/SITE_INBOX/MQTT/WEBSOCKET',
  instance_name VARCHAR(128)    NOT NULL            COMMENT '如"阿里云短信-生产账号"',
  config_json   TEXT            NOT NULL            COMMENT '渠道配置，敏感值以 ENC(...) 包裹',
  reliability   VARCHAR(16)     NOT NULL DEFAULT 'RELIABLE' COMMENT 'RELIABLE/BEST_EFFORT',
  mock_enabled  TINYINT         NOT NULL DEFAULT 0  COMMENT '1=走 MockSender，不真实发送',
  qps_limit     INT             NOT NULL DEFAULT 100 COMMENT '渠道实例级 QPS，0=不限',
  weight        INT             NOT NULL DEFAULT 100 COMMENT '同类型多实例的负载权重',
  timeout_ms    INT             NOT NULL DEFAULT 5000 COMMENT '单次调用超时',
  status        TINYINT         NOT NULL DEFAULT 1  COMMENT '0停用 1启用',
  remark        VARCHAR(255)    DEFAULT NULL,
  created_by    VARCHAR(64)     DEFAULT NULL,
  created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by    VARCHAR(64)     DEFAULT NULL,
  updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_instance_code (instance_code),
  KEY idx_channel_type (channel_type, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='渠道实例（全局，配置入库）';

-- ---------------------------------------------------------------------
-- 7. t_scene_channel 场景渠道绑定
--    primary_flag 生成列 + 唯一索引，在数据库层强制"单场景单主渠道"
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_scene_channel (
  id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  scene_code            VARCHAR(64)     NOT NULL,
  channel_instance_code VARCHAR(64)     NOT NULL,
  priority              INT             NOT NULL DEFAULT 1  COMMENT '1=主渠道(唯一) 2+=备用渠道',
  fallback_enabled      TINYINT         NOT NULL DEFAULT 0  COMMENT '备用渠道是否参与回退',
  status                TINYINT         NOT NULL DEFAULT 1  COMMENT '0停用 1启用',
  remark                VARCHAR(255)    DEFAULT NULL,
  created_by            VARCHAR(64)     DEFAULT NULL,
  created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  primary_flag          TINYINT GENERATED ALWAYS AS (IF(priority = 1 AND status = 1, 1, NULL)) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_scene_instance (scene_code, channel_instance_code),
  UNIQUE KEY uk_scene_primary (scene_code, primary_flag),
  KEY idx_instance (channel_instance_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场景-渠道实例绑定';

-- ---------------------------------------------------------------------
-- 8. t_blacklist 黑名单（三级）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_blacklist (
  id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  scope_type   VARCHAR(16)     NOT NULL            COMMENT 'GLOBAL/APP/SCENE',
  scope_value  VARCHAR(64)     NOT NULL            COMMENT 'GLOBAL 为 *；APP 为 appKey；SCENE 为 sceneCode',
  list_type    VARCHAR(16)     NOT NULL            COMMENT 'RECEIVER/IP',
  target_value VARCHAR(256)    NOT NULL            COMMENT '手机号/邮箱/openid/userId 或 IP/CIDR',
  reason       VARCHAR(255)    DEFAULT NULL,
  source       VARCHAR(32)     NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL/AUTO',
  expire_at    DATETIME(3)     DEFAULT NULL        COMMENT 'NULL=永久',
  status       TINYINT         NOT NULL DEFAULT 1,
  created_by   VARCHAR(64)     DEFAULT NULL,
  created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_scope_target (scope_type, scope_value, list_type, target_value),
  KEY idx_target (target_value, list_type),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='黑名单（三级）';

-- ---------------------------------------------------------------------
-- 9. t_rate_limit_rule 限流规则（三级）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_rate_limit_rule (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  scope_type  VARCHAR(16)     NOT NULL            COMMENT 'APP/SCENE/CHANNEL',
  scope_value VARCHAR(64)     NOT NULL            COMMENT 'appKey / sceneCode / instanceCode',
  limit_type  VARCHAR(8)      NOT NULL DEFAULT 'QPS' COMMENT 'QPS/QPM/QPD',
  threshold   INT             NOT NULL            COMMENT '阈值',
  burst       INT             NOT NULL DEFAULT 0  COMMENT '令牌桶容量，0=等于 threshold',
  status      TINYINT         NOT NULL DEFAULT 1,
  remark      VARCHAR(255)    DEFAULT NULL,
  created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_scope (scope_type, scope_value, limit_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='限流规则（三级）';

-- ---------------------------------------------------------------------
-- 10. t_message 消息主表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_message (
  id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  message_id            VARCHAR(40)     NOT NULL            COMMENT '对外消息ID，雪花算法字符串',
  app_key               VARCHAR(64)     NOT NULL,
  scene_code            VARCHAR(64)     NOT NULL,
  tenant_id             VARCHAR(64)     DEFAULT NULL        COMMENT '仅溯源，不参与路由',
  biz_id                VARCHAR(128)    NOT NULL            COMMENT '业务唯一标识',
  dedup_key             CHAR(64)        NOT NULL            COMMENT 'sha256(scene|tenant|biz)，幂等唯一键',
  receive_type          VARCHAR(16)     NOT NULL            COMMENT 'MOBILE/OPENID/EMAIL/USER_ID',
  receive_value         VARCHAR(256)    NOT NULL            COMMENT '原始接收值（列级权限控制）',
  receive_masked        VARCHAR(256)    NOT NULL            COMMENT '脱敏展示值',
  send_mode             VARCHAR(8)      NOT NULL DEFAULT 'SYNC' COMMENT 'SYNC/ASYNC',
  channel_type          VARCHAR(32)     DEFAULT NULL        COMMENT '实际使用的渠道类型',
  channel_instance_code VARCHAR(64)     DEFAULT NULL        COMMENT '实际使用的渠道实例',
  template_id           BIGINT UNSIGNED DEFAULT NULL,
  template_version      INT             DEFAULT NULL,
  variables_json        TEXT            DEFAULT NULL        COMMENT '入参变量快照(敏感项已脱敏)',
  rendered_title        VARCHAR(512)    DEFAULT NULL,
  rendered_content      TEXT            DEFAULT NULL        COMMENT '渲染后正文(敏感项已脱敏)',
  status                VARCHAR(24)     NOT NULL            COMMENT 'REJECTED/ACCEPTED/SENDING/SUCCESS/FAILED/FAILED_RETRYABLE/DEAD_LETTER/CANCELLED',
  retry_count           INT             NOT NULL DEFAULT 0  COMMENT '已重试次数',
  max_retry             INT             NOT NULL DEFAULT 3,
  next_retry_at         DATETIME(3)     DEFAULT NULL        COMMENT '下次重试时间',
  error_code            VARCHAR(64)     DEFAULT NULL,
  error_msg             VARCHAR(512)    DEFAULT NULL,
  cost_ms               INT             DEFAULT NULL        COMMENT '端到端耗时',
  callback_url          VARCHAR(512)    DEFAULT NULL,
  callback_status       TINYINT         NOT NULL DEFAULT 0  COMMENT '0无需 1待发 2成功 3放弃',
  force_send            TINYINT         NOT NULL DEFAULT 0,
  mock                  TINYINT         NOT NULL DEFAULT 0  COMMENT '1=MOCK 发送，未真实投递',
  client_ip             VARCHAR(64)     DEFAULT NULL,
  request_id            VARCHAR(64)     DEFAULT NULL        COMMENT '链路追踪ID',
  worker_id             VARCHAR(64)     DEFAULT NULL        COMMENT '处理实例标识',
  dispatch_at           DATETIME(3)     DEFAULT NULL        COMMENT '抢占时间，用于卡死检测',
  created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  finished_at           DATETIME(3)     DEFAULT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_message_id (message_id),
  UNIQUE KEY uk_dedup (dedup_key),
  KEY idx_app_created (app_key, created_at),
  KEY idx_scene_created (scene_code, created_at),
  KEY idx_tenant_created (tenant_id, created_at),
  KEY idx_status_retry (status, next_retry_at),
  KEY idx_created (created_at),
  KEY idx_biz (biz_id),
  KEY idx_receive (receive_value),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息主表（受理记录+发送状态）';

-- ---------------------------------------------------------------------
-- 11. t_message_attempt 发送尝试明细
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_message_attempt (
  id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  message_id            VARCHAR(40)     NOT NULL,
  attempt_no            INT             NOT NULL            COMMENT '第几次尝试，从 1 开始',
  channel_type          VARCHAR(32)     NOT NULL,
  channel_instance_code VARCHAR(64)     NOT NULL,
  request_payload       TEXT            DEFAULT NULL        COMMENT '渠道请求报文（脱敏后）',
  response_payload      TEXT            DEFAULT NULL        COMMENT '渠道响应报文（脱敏后）',
  third_party_msg_id    VARCHAR(128)    DEFAULT NULL        COMMENT '第三方回执ID',
  success               TINYINT         NOT NULL,
  retryable             TINYINT         NOT NULL DEFAULT 0,
  error_code            VARCHAR(64)     DEFAULT NULL,
  error_msg             VARCHAR(512)    DEFAULT NULL,
  cost_ms               INT             DEFAULT NULL,
  mock                  TINYINT         NOT NULL DEFAULT 0  COMMENT '是否 MOCK 发送',
  created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_message_attempt (message_id, attempt_no),
  KEY idx_message (message_id),
  KEY idx_third_party (third_party_msg_id),
  KEY idx_created (created_at),
  KEY idx_error (error_code, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='发送尝试明细（每次调用渠道一条）';

-- ---------------------------------------------------------------------
-- 12. t_callback_task 回执回调任务
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_callback_task (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  message_id    VARCHAR(40)     NOT NULL,
  app_key       VARCHAR(64)     NOT NULL,
  callback_url  VARCHAR(512)    NOT NULL,
  payload_json  TEXT            NOT NULL            COMMENT '回调报文，签名前原文',
  status        TINYINT         NOT NULL DEFAULT 0  COMMENT '0待发 1成功 2失败待重试 3放弃 4投递中',
  retry_count   INT             NOT NULL DEFAULT 0,
  next_retry_at DATETIME(3)     DEFAULT NULL,
  http_status   INT             DEFAULT NULL,
  last_error    VARCHAR(512)    DEFAULT NULL,
  created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_message (message_id),
  KEY idx_status_retry (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='回执回调任务';

-- ---------------------------------------------------------------------
-- 13. t_message_op_log 消息人工操作日志
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_message_op_log (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  message_id    VARCHAR(40)     NOT NULL,
  op_type       VARCHAR(24)     NOT NULL            COMMENT 'REDELIVER/CANCEL/MARK_SUCCESS/CHANGE_RECEIVER',
  before_status VARCHAR(24)     DEFAULT NULL,
  after_status  VARCHAR(24)     DEFAULT NULL,
  operator      VARCHAR(64)     NOT NULL,
  operator_ip   VARCHAR(64)     DEFAULT NULL,
  remark        VARCHAR(512)    DEFAULT NULL        COMMENT '操作原因，重投时必填',
  detail_json   VARCHAR(1024)   DEFAULT NULL        COMMENT '新旧值(脱敏)',
  created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_message (message_id, created_at),
  KEY idx_operator (operator, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息人工操作日志';

-- ---------------------------------------------------------------------
-- 14. t_audit_log 管理操作审计（只 INSERT，不授予 UPDATE/DELETE）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_audit_log (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  module      VARCHAR(32)     NOT NULL            COMMENT 'APP/SCENE/TEMPLATE/CHANNEL/BLACKLIST/RATE_LIMIT/CONFIG/MESSAGE',
  action      VARCHAR(32)     NOT NULL            COMMENT 'CREATE/UPDATE/DELETE/PUBLISH/ROLLBACK/...',
  target_id   VARCHAR(64)     DEFAULT NULL        COMMENT '操作对象标识',
  detail_json TEXT            DEFAULT NULL        COMMENT '变更详情（敏感值已脱敏）',
  operator    VARCHAR(64)     NOT NULL,
  operator_ip VARCHAR(64)     DEFAULT NULL,
  success     TINYINT         NOT NULL DEFAULT 1,
  error_msg   VARCHAR(512)    DEFAULT NULL,
  created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_module_time (module, created_at),
  KEY idx_operator (operator, created_at),
  KEY idx_target (target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理操作审计';

-- ---------------------------------------------------------------------
-- 15. t_sys_config 系统配置
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_sys_config (
  id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  config_key   VARCHAR(64)     NOT NULL,
  config_value VARCHAR(512)    NOT NULL,
  value_type   VARCHAR(16)     NOT NULL DEFAULT 'STRING' COMMENT 'STRING/INT/BOOL/JSON',
  description  VARCHAR(255)    DEFAULT NULL,
  editable     TINYINT         NOT NULL DEFAULT 1  COMMENT '0=只读(代码级开关)',
  updated_by   VARCHAR(64)     DEFAULT NULL,
  updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_config_key (config_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统配置';

-- ---------------------------------------------------------------------
-- 16. t_admin_user 管理员账号
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_admin_user (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  username      VARCHAR(64)     NOT NULL,
  password_hash VARCHAR(128)    NOT NULL            COMMENT 'BCrypt(cost=10)',
  display_name  VARCHAR(64)     DEFAULT NULL,
  role          VARCHAR(32)     NOT NULL DEFAULT 'VIEWER' COMMENT 'ADMIN/OPERATOR/VIEWER',
  status        TINYINT         NOT NULL DEFAULT 1,
  last_login_at DATETIME(3)     DEFAULT NULL,
  created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理员账号';
