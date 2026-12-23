-- 评分提交/事务回滚/并发测试夹具（仅用于隔离测试环境，禁止用于任何真实环境）
-- 固定 ID 段：9001~9007（项目/标准/指标/小组），与测试用户 1~4（test-fixtures.sql）配套使用。
-- 依赖：test-fixtures.sql 已插入 id=1~4 的 sys_user。
-- 本脚本可重复执行：先按外键安全顺序清理 9001+ 夹具，再插入干净数据。

-- ========== 清理（按外键依赖从子到父） ==========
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

-- ========== 评分标准 ==========
-- 9001：3 个指标（0~10、0~20、1~5），用于完整评分/边界值/精度/越界校验
-- 9002：无指标，用于“标准未配置指标”校验
INSERT INTO scoring_standard (id, creator_id, name)
VALUES (9001, 1, '评分提交测试标准-三指标'),
       (9002, 1, '评分提交测试标准-无指标');

INSERT INTO scoring_indicator_category (id, standard_id, name, description, sort)
VALUES (9001, 9001, '综合', '评分提交集成测试分类', 0);

INSERT INTO scoring_indicator (id, standard_id, category_id, name, description, min_score, max_score, sort)
VALUES (9001, 9001, 9001, '功能完整性', '0~10 分，允许小数', 0, 10, 1),
       (9002, 9001, 9001, '性能表现', '0~20 分', 0, 20, 2),
       (9003, 9001, 9001, '创新程度', '1~5 分（最小值非 0）', 1, 5, 3);

-- ========== 项目 ==========
-- 9001：进行中 + 阈值恶意规则（总分 <5 或 >30 判为恶意）
-- 9002：进行中 + AUTO 自动规则
-- 9003：not_started（状态校验）
-- 9004：ended（状态校验）
-- 9005：进行中但标准 9002 无指标
-- 9006：状态 ongoing 但开始时间在未来（时间窗口校验）
-- 9007：状态 ongoing 但结束时间已过（时间窗口校验）
INSERT INTO project (id, name, description, start_date, end_date, status, standard_id,
                     malicious_rule_type, malicious_score_lower, malicious_score_upper, creator_id)
VALUES (9001, '评分测试项目-阈值规则', 'ongoing + THRESHOLD [5,30]',
        DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY), 'ongoing', 9001, 'THRESHOLD', 5.00, 30.00, 1),
       (9002, '评分测试项目-AUTO规则', 'ongoing + AUTO',
        DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY), 'ongoing', 9001, 'AUTO', NULL, NULL, 1),
       (9003, '评分测试项目-未开始', 'not_started',
        DATE_ADD(NOW(), INTERVAL 2 DAY), DATE_ADD(NOW(), INTERVAL 3 DAY), 'not_started', 9001, 'THRESHOLD', 5.00, 30.00, 1),
       (9004, '评分测试项目-已结束', 'ended',
        DATE_SUB(NOW(), INTERVAL 3 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY), 'ended', 9001, 'THRESHOLD', 5.00, 30.00, 1),
       (9005, '评分测试项目-标准无指标', '标准未配置指标',
        DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY), 'ongoing', 9002, 'THRESHOLD', 5.00, 30.00, 1),
       (9006, '评分测试项目-未到开始时间', 'ongoing 但 start_date 在未来',
        DATE_ADD(NOW(), INTERVAL 2 DAY), DATE_ADD(NOW(), INTERVAL 3 DAY), 'ongoing', 9001, 'THRESHOLD', 5.00, 30.00, 1),
       (9007, '评分测试项目-已过结束时间', 'ongoing 但 end_date 已过',
        DATE_SUB(NOW(), INTERVAL 3 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY), 'ongoing', 9001, 'THRESHOLD', 5.00, 30.00, 1);

-- ========== 小组 ==========
-- 9001：已加入项目 9001~9007
-- 9002：未加入任何项目（“小组不属于该项目”校验）
INSERT INTO project_group_info (id, name, description, is_enabled, is_deleted)
VALUES (9001, '评分测试小组A', '已加入项目 9001~9007', 1, 0),
       (9002, '评分测试小组B', '未加入任何项目', 1, 0);

INSERT INTO project_group (project_id, group_info_id)
VALUES (9001, 9001),
       (9002, 9001),
       (9003, 9001),
       (9004, 9001),
       (9005, 9001),
       (9006, 9001),
       (9007, 9001);

-- ========== 评审用户 ==========
-- 用户 2（admin）与 3（scorer）在项目 9001/9002 上均为评审；用户 3 覆盖其余项目；
-- 用户 4（normal）未加入任何项目，用于 403 校验。
INSERT INTO project_scorer (project_id, user_id)
VALUES (9001, 2), (9001, 3),
       (9002, 2), (9002, 3),
       (9003, 3), (9004, 3), (9005, 3), (9006, 3), (9007, 3);
