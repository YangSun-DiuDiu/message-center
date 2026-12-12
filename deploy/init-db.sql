-- =====================================================================
--  数据库账号与最小权限初始化
--  执行：mysql -uroot -p < deploy/init-db.sql
--  说明：应用账号只授予必要的 DML 权限，DDL 由发布流程单独执行。
--        t_audit_log 额外收窄为"只能插入、不能改删"，
--        这样即使应用被攻破，也无法抹掉审计痕迹。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS message_center
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_general_ci;

-- 生产环境请替换为强密码，并与 MC_DB_PASSWORD 保持一致
CREATE USER IF NOT EXISTS 'mc_app'@'%' IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD';

GRANT SELECT, INSERT, UPDATE, DELETE ON message_center.* TO 'mc_app'@'%';

-- 审计表：撤销 UPDATE / DELETE，只留 INSERT 与 SELECT
REVOKE UPDATE, DELETE ON message_center.t_audit_log FROM 'mc_app'@'%';

-- 运维/报表只读账号（不含 t_message.receive_value 的查看需求时，用视图或列权限）
-- CREATE USER IF NOT EXISTS 'mc_ro'@'%' IDENTIFIED BY 'CHANGE_ME';
-- GRANT SELECT ON message_center.* TO 'mc_ro'@'%';

FLUSH PRIVILEGES;

-- ---------------------------------------------------------------------
-- 列级权限示例：禁止只读账号查看接收人原文
-- ---------------------------------------------------------------------
-- GRANT SELECT (id, message_id, app_key, scene_code, tenant_id, biz_id, receive_type,
--               receive_masked, channel_type, status, created_at, finished_at)
--   ON message_center.t_message TO 'mc_ro'@'%';

SELECT user, host FROM mysql.user WHERE user LIKE 'mc_%';
SHOW GRANTS FOR 'mc_app'@'%';
