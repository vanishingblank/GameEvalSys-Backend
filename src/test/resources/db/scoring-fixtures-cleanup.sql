-- 评分测试夹具清理脚本（仅用于隔离测试环境，禁止用于任何真实环境）
-- 用途：评分集成测试不做测试事务回滚（需验证真实提交/回滚与并发），因此每个测试方法结束后
--       由 AbstractScoringIntegrationTest#cleanupScoringFixtures() 通过 ScriptUtils 在独立连接上
--       执行本脚本，按外键依赖从子到父删除 scoring-fixtures.sql 插入的 9001~9007 夹具数据，
--       避免已提交的测试数据残留影响后续测试或其他测试类。
-- 注意：sys_user 1~4 由 test-fixtures.sql 以 INSERT IGNORE 维护，本脚本不删除。
DELETE FROM scoring_record_detail WHERE record_id IN (SELECT id FROM scoring_record WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007));
DELETE FROM scoring_record WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_statistics_project_summary WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_statistics_group_summary WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_statistics_indicator_summary WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_statistics_scorer_distribution_summary WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_scorer WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_group WHERE project_id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project WHERE id IN (9001, 9002, 9003, 9004, 9005, 9006, 9007);
DELETE FROM project_group_info WHERE id IN (9001, 9002);
DELETE FROM scoring_indicator WHERE standard_id IN (9001, 9002);
DELETE FROM scoring_indicator_category WHERE standard_id IN (9001, 9002);
DELETE FROM scoring_standard WHERE id IN (9001, 9002);
