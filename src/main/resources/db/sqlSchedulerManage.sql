-- ============================================================================
-- [已废弃 / 历史运维查询] 项目状态事件 update_project_status 的人工检查/调整语句
-- ============================================================================
-- 说明：
--   * 事件由权威 schema 与 Flyway V1/V2 创建；以下语句仅用于人工排障/临时调整。
--   * 如需修改事件定义/调度，请同步更新迁移与权威 schema，避免环境漂移；
--     详见 docs/operations/database-migration.md。
-- ============================================================================

-- 查看所有事件
SHOW EVENTS;

-- 查看事件详细信息
SHOW CREATE EVENT update_project_status;

-- 查看事件状态
SELECT
    EVENT_NAME,
    EVENT_SCHEMA,
    STATUS,
    EVENT_TYPE,
    EXECUTE_AT,
    INTERVAL_VALUE,
    INTERVAL_FIELD,
    STARTS,
    ENDS,
    LAST_EXECUTED,
    EVENT_DEFINITION
FROM information_schema.EVENTS
WHERE EVENT_NAME = 'update_project_status';

-- 暂停事件
ALTER EVENT update_project_status DISABLE;

-- 恢复事件
ALTER EVENT update_project_status ENABLE;

-- 修改事件执行时间
ALTER EVENT update_project_status
ON SCHEDULE EVERY 1 DAY
STARTS CONCAT(DATE_ADD(CURDATE(), INTERVAL 1 DAY), ' 03:00:00');