-- B08 统计/异常标记/缓存一致性测试夹具清理脚本（仅用于隔离测试环境，禁止用于任何真实环境）
-- 用途：统计集成测试不做测试事务回滚（需验证真实提交/异步重算/缓存失效），每个测试方法结束后
--       由 AbstractStatisticsIntegrationTest#cleanupStatisticsFixtures() 在独立连接上执行本脚本，
--       按外键依赖从子到父删除 statistics-fixtures.sql 插入的 9300+ 夹具数据，避免残留影响其他测试类。
-- 注意：sys_user 1~4 由 test-fixtures.sql 以 INSERT IGNORE 维护，本脚本不删除；仅删除合成用户 9301。
DELETE FROM scoring_record_detail WHERE record_id IN (SELECT id FROM scoring_record WHERE project_id IN (9301, 9302));
DELETE FROM scoring_record WHERE project_id IN (9301, 9302);
DELETE FROM project_statistics_project_summary WHERE project_id IN (9301, 9302);
DELETE FROM project_statistics_group_summary WHERE project_id IN (9301, 9302);
DELETE FROM project_statistics_indicator_summary WHERE project_id IN (9301, 9302);
DELETE FROM project_statistics_scorer_distribution_summary WHERE project_id IN (9301, 9302);
DELETE FROM project_scorer WHERE project_id IN (9301, 9302);
DELETE FROM project_group WHERE project_id IN (9301, 9302);
DELETE FROM project WHERE id IN (9301, 9302);
DELETE FROM project_group_info WHERE id IN (9311, 9312, 9313, 9314);
DELETE FROM scoring_indicator WHERE standard_id = 9301;
DELETE FROM scoring_indicator_category WHERE standard_id = 9301;
DELETE FROM scoring_standard WHERE id = 9301;
DELETE FROM sys_user WHERE id = 9301;
