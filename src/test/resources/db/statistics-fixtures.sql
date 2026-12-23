-- B08 统计/异常标记/缓存一致性测试夹具（仅用于隔离测试环境，禁止用于任何真实环境）
-- 固定 ID 段：9300+（标准/指标/小组/项目/评分记录），与 test-fixtures.sql 的用户 1~4 配套；
-- 额外合成评分用户 9301（scorer），用于 AUTO 规则 5 样本边界与 5 人评分场景。
-- 依赖：test-fixtures.sql 已插入 id=1~4 的 sys_user。
-- 本脚本可重复执行：先按外键安全顺序清理 9300+ 夹具，再插入干净数据。
--
-- 数据集（与 StatisticsOracle / 测试断言中的黄金值一一对应）：
--   项目 9301（THRESHOLD [6.00, 24.00]，ongoing，4 个小组）：6 条评分，3 个小组各 2 名评委；
--     9301 组 9311：u2=28.00（>24 恶意）、u3=24.00（==上界，非恶意）
--     9303 组 9312：u2=20.00、u3=16.00（均非恶意）
--     9305 组 9313：u2=4.00（<6 恶意）、u3=32.00（>24 恶意）
--     9314 组：空（用于写路径“新增评分”）
--   项目 9302（AUTO，ongoing，3 个小组，5 名评委 1/2/3/4/9301）：8 条评分；
--     组 9311：u1=20、u2=20、u3=20、u4=5（AUTO 离群低分，预置 is_malicious=1）
--     组 9312：u1=20、u2=20、u3=19、u4=19（19 为边界，不应判恶意）
--     组 9314：空（用于写路径 AUTO 规则边界/新增场景）

-- ========== 清理（按外键依赖从子到父） ==========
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

-- ========== 评分标准 / 分类 / 指标 ==========
INSERT INTO scoring_standard (id, creator_id, name)
VALUES (9301, 1, '统计一致性测试标准-三指标');

INSERT INTO scoring_indicator_category (id, standard_id, name, description, sort)
VALUES (9301, 9301, '综合', '统计一致性测试分类', 0);

INSERT INTO scoring_indicator (id, standard_id, category_id, name, description, min_score, max_score, sort)
VALUES (9301, 9301, 9301, '统计指标-功能', '0~10 分', 0, 10, 1),
       (9302, 9301, 9301, '统计指标-性能', '0~20 分', 0, 20, 2),
       (9303, 9301, 9301, '统计指标-创新', '1~5 分', 1, 5, 3);

-- ========== 小组 ==========
INSERT INTO project_group_info (id, name, description, is_enabled, is_deleted)
VALUES (9311, '统计小组A', '项目 9301/9302', 1, 0),
       (9312, '统计小组B', '项目 9301/9302', 1, 0),
       (9313, '统计小组C', '仅项目 9301', 1, 0),
       (9314, '统计小组D', '空小组，用于写路径新增评分', 1, 0);

-- ========== 合成评分用户（scorer） ==========
INSERT INTO sys_user (id, username, password, name, role, is_enabled, is_deleted, delete_token)
VALUES (9301, 'test_stats_scorer', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK',
        '统计测试评审', 'scorer', 1, 0, 0);

-- ========== 项目 ==========
INSERT INTO project (id, name, description, start_date, end_date, status, standard_id,
                     malicious_rule_type, malicious_score_lower, malicious_score_upper, creator_id)
VALUES (9301, '统计测试项目-阈值规则', 'ongoing + THRESHOLD [6.00, 24.00]',
        DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY), 'ongoing', 9301, 'THRESHOLD', 6.00, 24.00, 1),
       (9302, '统计测试项目-AUTO规则', 'ongoing + AUTO',
        DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY), 'ongoing', 9301, 'AUTO', NULL, NULL, 1);

-- ========== 项目-小组关联 ==========
INSERT INTO project_group (project_id, group_info_id)
VALUES (9301, 9311), (9301, 9312), (9301, 9313), (9301, 9314),
       (9302, 9311), (9302, 9312), (9302, 9314);

-- ========== 项目-评审用户关联 ==========
INSERT INTO project_scorer (project_id, user_id)
VALUES (9301, 2), (9301, 3), (9301, 9301),
       (9302, 1), (9302, 2), (9302, 3), (9302, 4), (9302, 9301);

-- ========== 评分记录（项目 9301：THRESHOLD，6 条；排名字段用不同 update_time 便于分页断言排序） ==========
INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score, is_malicious, create_time, update_time)
VALUES (9301, 9301, 9311, 2, 28.00, 1, DATE_SUB(NOW(), INTERVAL 6 HOUR), DATE_SUB(NOW(), INTERVAL 6 HOUR)),
       (9302, 9301, 9311, 3, 24.00, 0, DATE_SUB(NOW(), INTERVAL 5 HOUR), DATE_SUB(NOW(), INTERVAL 5 HOUR)),
       (9303, 9301, 9312, 2, 20.00, 0, DATE_SUB(NOW(), INTERVAL 5 HOUR), DATE_SUB(NOW(), INTERVAL 5 HOUR)),
       (9304, 9301, 9312, 3, 16.00, 0, DATE_SUB(NOW(), INTERVAL 4 HOUR), DATE_SUB(NOW(), INTERVAL 4 HOUR)),
       (9305, 9301, 9313, 2, 4.00, 1, DATE_SUB(NOW(), INTERVAL 4 HOUR), DATE_SUB(NOW(), INTERVAL 4 HOUR)),
       (9306, 9301, 9313, 3, 32.00, 1, DATE_SUB(NOW(), INTERVAL 3 HOUR), DATE_SUB(NOW(), INTERVAL 3 HOUR));

INSERT INTO scoring_record_detail (record_id, indicator_id, score)
VALUES (9301, 9301, 8.00), (9301, 9302, 16.00), (9301, 9303, 4.00),
       (9302, 9301, 7.00), (9302, 9302, 14.00), (9302, 9303, 3.00),
       (9303, 9301, 6.00), (9303, 9302, 12.00), (9303, 9303, 2.00),
       (9304, 9301, 5.00), (9304, 9302, 10.00), (9304, 9303, 1.00),
       (9305, 9301, 1.00), (9305, 9302, 2.00), (9305, 9303, 1.00),
       (9306, 9301, 9.00), (9306, 9302, 18.00), (9306, 9303, 5.00);

-- ========== 评分记录（项目 9302：AUTO，8 条；组 9311 中 u4=5.00 为离群低分，组 9312 最低 19.00 为边界） ==========
INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score, is_malicious, create_time, update_time)
VALUES (9311, 9302, 9311, 1, 20.00, 0, DATE_SUB(NOW(), INTERVAL 6 HOUR), DATE_SUB(NOW(), INTERVAL 6 HOUR)),
       (9312, 9302, 9311, 2, 20.00, 0, DATE_SUB(NOW(), INTERVAL 6 HOUR), DATE_SUB(NOW(), INTERVAL 6 HOUR)),
       (9313, 9302, 9311, 3, 20.00, 0, DATE_SUB(NOW(), INTERVAL 6 HOUR), DATE_SUB(NOW(), INTERVAL 6 HOUR)),
       (9314, 9302, 9311, 4, 5.00, 1, DATE_SUB(NOW(), INTERVAL 6 HOUR), DATE_SUB(NOW(), INTERVAL 6 HOUR)),
       (9315, 9302, 9312, 1, 20.00, 0, DATE_SUB(NOW(), INTERVAL 7 HOUR), DATE_SUB(NOW(), INTERVAL 7 HOUR)),
       (9316, 9302, 9312, 2, 20.00, 0, DATE_SUB(NOW(), INTERVAL 7 HOUR), DATE_SUB(NOW(), INTERVAL 7 HOUR)),
       (9317, 9302, 9312, 3, 19.00, 0, DATE_SUB(NOW(), INTERVAL 7 HOUR), DATE_SUB(NOW(), INTERVAL 7 HOUR)),
       (9318, 9302, 9312, 4, 19.00, 0, DATE_SUB(NOW(), INTERVAL 7 HOUR), DATE_SUB(NOW(), INTERVAL 7 HOUR));

INSERT INTO scoring_record_detail (record_id, indicator_id, score)
VALUES (9311, 9301, 6.00), (9311, 9302, 12.00), (9311, 9303, 2.00),
       (9312, 9301, 6.00), (9312, 9302, 12.00), (9312, 9303, 2.00),
       (9313, 9301, 6.00), (9313, 9302, 12.00), (9313, 9303, 2.00),
       (9314, 9301, 1.00), (9314, 9302, 3.00), (9314, 9303, 1.00),
       (9315, 9301, 6.00), (9315, 9302, 12.00), (9315, 9303, 2.00),
       (9316, 9301, 6.00), (9316, 9302, 12.00), (9316, 9303, 2.00),
       (9317, 9301, 6.00), (9317, 9302, 11.00), (9317, 9303, 2.00),
       (9318, 9301, 6.00), (9318, 9302, 11.00), (9318, 9303, 2.00);
