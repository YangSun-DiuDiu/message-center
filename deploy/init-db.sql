-- =====================================================================
--  数据库账号与最小权限初始化
--
--  ⚠ 执行顺序（不能反）：
--      1) mysql -uroot -p < deploy/init-db.sql          -- 建库建账号
--      2) mysql -uroot -p message_center < schema.sql    -- 建表（16 张）
--      3) mysql -uroot -p message_center < data.sql      -- 初始配置与示例场景
--      4) mysql -uroot -p < deploy/init-db.sql           -- 再跑一次，施加表级权限
--
--    或者直接用 deploy/db-init.sh，它会按上面顺序串起来执行。
--
--  为什么必须两阶段：
--    MySQL 的 GRANT 在「表不存在」时会报
--      ERROR 1146 (42S02) Table 'xxx.t_app' doesn't exist
--    而库级授权又需要在建表前完成（否则应用起不来）。所以本文件设计成
--    可重复执行：第一次只完成建库/建号/库级授权，第二次补齐表级权限。
--    缺表时不会抛 1146，而是明确提示「先跑 schema.sql」。
--
--  为什么不用「先授库级、再 REVOKE 单表」：
--    MySQL 默认 partial_revokes=OFF，对只持有库级权限的账号执行
--      REVOKE UPDATE, DELETE ON db.t_audit_log FROM 'mc_app'@'%';
--    会报 ERROR 1147 (42000) There is no such grant defined for user ...
--    而前面的 GRANT 已经提交，结果是「脚本报错退出，但审计表实际仍有删改权限」。
--    因此改为白名单式授权：库级只给 SELECT/INSERT，UPDATE/DELETE 逐表显式授予。
--
--  原则：应用账号不含任何 DDL 权限；建表由发布流程用管理员账号执行。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS message_center
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_general_ci;

-- ---------------------------------------------------------------------
-- 1. 应用账号
--    上线前必须把下面的口令改成强口令，并与 MC_DB_PASSWORD 保持一致。
--    注意 CREATE USER IF NOT EXISTS 对已存在账号不改口令，重置需单独执行：
--      ALTER USER 'mc_app'@'%' IDENTIFIED BY '新口令';
--    生产建议把 '%' 收窄为应用主机网段，如 'mc_app'@'10.0.1.%'。
-- ---------------------------------------------------------------------
CREATE USER IF NOT EXISTS 'mc_app'@'%' IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD';

-- ---------------------------------------------------------------------
-- 2. 库级基础权限：全部表可读 + 可插入（不需要表存在，建表前即可执行）
-- ---------------------------------------------------------------------
GRANT SELECT, INSERT ON message_center.* TO 'mc_app'@'%';

-- ---------------------------------------------------------------------
-- 3. 表级权限分包：写成一个存储过程，缺表时整体跳过并给出提示，
--    而不是让脚本在中途抛一个 1146 半途而废。
-- ---------------------------------------------------------------------
DROP PROCEDURE IF EXISTS message_center.mc_apply_table_grants;

DELIMITER $$

CREATE PROCEDURE message_center.mc_apply_table_grants()
BEGIN
    DECLARE tbl_cnt INT DEFAULT 0;

    SELECT COUNT(*) INTO tbl_cnt
      FROM information_schema.tables
     WHERE table_schema = 'message_center'
       AND table_name REGEXP '^t_';

    IF tbl_cnt < 16 THEN
        SELECT CONCAT('提示：message_center 库中仅有 ', tbl_cnt,
                      '/16 张表，已跳过表级授权。请先执行 schema.sql 与 data.sql，再重跑本文件。') AS notice;
    ELSE
        -- UPDATE：仅限有状态流转或可编辑的表
        --   t_message        发送状态机（ACCEPTED→SENDING→SUCCESS/FAILED_RETRYABLE/…）
        --   t_callback_task  回调任务状态与重试次数
        --   t_template       上下线、灰度、转正（版本内容另存 t_template_history）
        --   t_sys_config     运行期开关
        --   t_admin_user     登录时间、改密
        GRANT UPDATE ON message_center.t_app              TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_scene            TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_template         TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_channel_instance TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_blacklist        TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_rate_limit_rule  TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_sys_config       TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_admin_user       TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_message          TO 'mc_app'@'%';
        GRANT UPDATE ON message_center.t_callback_task    TO 'mc_app'@'%';

        -- DELETE：仅限纯配置表（管理端物理删除）。
        -- 业务表 t_message / t_message_attempt / t_callback_task 只做状态流转，
        -- 永不物理删除——这是发送日志可审计的前提。
        -- 后续如需保留期清理，应另设运维账号单独授权，不给应用账号 DELETE。
        GRANT DELETE ON message_center.t_app              TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_app_scene        TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_scene            TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_scene_channel    TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_channel_instance TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_blacklist        TO 'mc_app'@'%';
        GRANT DELETE ON message_center.t_rate_limit_rule  TO 'mc_app'@'%';

        -- 以下四类表故意不授予 UPDATE/DELETE（只能追加与查询）：
        --   t_audit_log        管理端操作审计
        --   t_message_op_log   发送记录上的人工干预流水
        --   t_message_attempt  每次投递的尝试明细
        --   t_template_history 模板变更版本
        -- 应用被攻破时，攻击者无法抹掉这些痕迹。

        SELECT '表级权限已施加（16 张表齐全）' AS notice;
    END IF;
END$$

DELIMITER ;

CALL message_center.mc_apply_table_grants();
DROP PROCEDURE message_center.mc_apply_table_grants;

FLUSH PRIVILEGES;

-- ---------------------------------------------------------------------
-- 4. 列级权限示例：只读报表账号不应看到接收人原文
-- ---------------------------------------------------------------------
-- CREATE USER IF NOT EXISTS 'mc_ro'@'%' IDENTIFIED BY 'CHANGE_ME';
-- GRANT SELECT (id, message_id, app_key, scene_code, tenant_id, biz_id, receive_type,
--               receive_masked, channel_type, status, created_at, finished_at)
--   ON message_center.t_message TO 'mc_ro'@'%';

-- ---------------------------------------------------------------------
-- 5. 回显，便于人工核对（verify.sh 会把同样的期望做成断言）
-- ---------------------------------------------------------------------
SELECT user, host FROM mysql.user WHERE user LIKE 'mc\_%';
SHOW GRANTS FOR 'mc_app'@'%';
