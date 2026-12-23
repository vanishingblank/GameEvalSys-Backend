-- ============================================================================
-- [已废弃 / 历史手工脚本] 项目状态事件 update_project_status 的手工创建脚本
-- ============================================================================
-- 说明：
--   * 事件 update_project_status 已由权威 schema（deploy/shared/mariadb/01-schema.sql）
--     与 Flyway V1/V2 创建，新环境不再需要执行本文件。
--   * 本文件保留仅作历史参考；其中包含重复的 MySQL/MariaDB 事件定义，直接执行可能
--     报错（事件已存在），不要作为初始化或升级步骤。
--   * 事件调度器需在服务配置中开启（Docker Compose 已 --event-scheduler=ON；
--     LXC/原生 MariaDB 请设置 event_scheduler=ON）。事件状态检查见
--     sqlSchedulerManage.sql 与 docs/operations/database-migration.md。
-- ============================================================================

--创建一个事件，定期（如每小时或每天）执行 UPDATE 语句，将 status 同步为正确的值。

-- 1.启用事件调度器
SET GLOBAL event_scheduler = ON;

-- 2.先删除旧的事件（如果存在）
DROP EVENT IF EXISTS update_project_status;

--  创建新事件（MySql版）
CREATE EVENT update_project_status
ON SCHEDULE EVERY 1 DAY
STARTS CONCAT(DATE_ADD(CURDATE(), INTERVAL 1 DAY), ' 01:00:00')  -- 明天凌晨1点开始
ON COMPLETION PRESERVE  -- 事件执行后保留，不删除
ENABLE  -- 启用事件
COMMENT '每天定时更新项目状态'
DO
BEGIN
    UPDATE project
    SET status = CASE
                 WHEN NOW() < start_date THEN 'not_started'
                 WHEN NOW() > end_date THEN 'ended'
                 ELSE 'ongoing'
    END
    WHERE status != CASE
        WHEN NOW() < start_date THEN 'not_started'
        WHEN NOW() > end_date THEN 'ended'
        ELSE 'ongoing'
    END;

    -- 可选：记录执行日志
    -- INSERT INTO event_log (event_name, execute_time, affected_rows)
    -- VALUES ('update_project_status', NOW(), ROW_COUNT());
END;

-- madiaDB版
DELIMITER $$

CREATE EVENT update_project_status
ON SCHEDULE EVERY 1 DAY
STARTS DATE_ADD(CURDATE(), INTERVAL 1 DAY)
ON COMPLETION PRESERVE  
ENABLE  
COMMENT '每天定时更新项目状态'
DO
BEGIN
    UPDATE project
    SET status = CASE
        WHEN NOW() < start_date THEN 'not_started'
        WHEN NOW() > end_date THEN 'ended'
        ELSE 'ongoing'
    END
    WHERE status != CASE
        WHEN NOW() < start_date THEN 'not_started'
        WHEN NOW() > end_date THEN 'ended'
        ELSE 'ongoing'
    END;
END$$

DELIMITER ;