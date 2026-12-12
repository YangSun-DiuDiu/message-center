-- =====================================================================
--  企业消息中心 - 初始数据
--  全部使用 INSERT IGNORE，可重复执行
--  注意：接入方（t_app）与渠道实例（t_channel_instance）不在本文件初始化，
--       因为它们的密钥必须用部署实例的 MC_MASTER_KEY 加密，
--       由管理台创建（密钥仅在创建时返回一次明文）。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 系统配置
-- ---------------------------------------------------------------------
INSERT IGNORE INTO t_sys_config (config_key, config_value, value_type, description, editable) VALUES
('send.sync.timeout.ms',           '10000',        'INT',  '同步发送等待渠道超时(ms)', 1),
('retry.ladder.default',           '[60,300,900]', 'JSON', '全局重试阶梯(秒)', 1),
('dispatch.scan.batch',            '200',          'INT',  '调度单次捞取条数', 1),
('dispatch.stuck.timeout.sec',     '60',           'INT',  'SENDING 卡死判定阈值(秒)', 1),
('dedup.redis.ttl.sec',            '86400',        'INT',  'Redis 去重键 TTL(秒)', 1),
('callback.retry.ladder',          '[30,120,600]', 'JSON', '回调重试阶梯(秒)', 1),
('signature.timestamp.window.sec', '300',          'INT',  '签名时间戳容差(秒)', 1),
('mock.global.enabled',            'false',        'BOOL', '全平台 MOCK 总开关（生产禁用，修改需二次确认）', 1),
('reject.log.enabled',             'true',         'BOOL', '是否记录被拒绝请求', 1),
('message.retention.days',         '90',           'INT',  '消息保留天数', 1);

-- 代码级开关：改了会与代码假设不一致，管理台不可编辑
INSERT IGNORE INTO t_sys_config (config_key, config_value, value_type, description, editable) VALUES
('security.receive.value.plain',   'true',         'BOOL', 'receive_value 是否明文存储（false 需配合列加密改造）', 0);

-- ---------------------------------------------------------------------
-- 2. 示例场景（Phase 1 验收用）
-- ---------------------------------------------------------------------
INSERT IGNORE INTO t_scene
  (scene_code, scene_name, biz_domain, allow_fallback, dedup_window_seconds,
   retry_policy_json, max_retry, default_receive_type, description)
VALUES
  ('AUTH_SMS_CODE', '短信验证码', 'AUTH', 0, 300, '[30]', 1, 'MOBILE',
   '登录/注册验证码。只重试一次，重试间隔 30 秒；幂等窗口 5 分钟'),

  ('TICKET_CREATED', '工单已创建', 'TICKET', 0, 86400, NULL, 3, 'USER_ID',
   '工单受理通知。使用全局重试阶梯 [60,300,900]'),

  ('OPS_ALERT_TRIGGERED', '运维告警触发', 'OPS', 1, 3600, '[60,300,900,1800]', 4, 'MOBILE',
   '告警通知。允许主渠道终态失败后切换备用渠道');

-- ---------------------------------------------------------------------
-- 3. 说明
-- ---------------------------------------------------------------------
-- 管理员账号由应用启动时自动创建（见 StartupInitializer），
-- 密码取自 mc.admin.bootstrap-password 或环境变量 MC_ADMIN_PASSWORD，默认 Admin@12345。
-- 如不希望应用自动创建，可预先执行：
--   INSERT INTO t_admin_user (username, password_hash, display_name, role, status)
--   VALUES ('admin', '<BCrypt 密文>', '系统管理员', 'ADMIN', 1);
