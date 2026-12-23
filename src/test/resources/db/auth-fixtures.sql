-- 认证 / RBAC 集成测试专用夹具（仅用于隔离测试环境，禁止用于任何真实环境）
-- 使用高 ID 区间（9000+）避免与自增数据或其他夹具冲突；随测试事务回滚，不依赖清理。
-- 固定密码：test123456（BCrypt 哈希与 test-fixtures.sql 一致）。
-- 用户：1=super_admin, 2=admin, 3=scorer, 4=normal（test-fixtures.sql）
--       9005=scorer2（仅项目 9002 授权）, 9006=normal2
-- 项目：9001（授权 scorer=3，评审组 9001），9002（授权 scorer=9005，评审组 9002）

INSERT INTO sys_user (id, username, password, name, role, is_enabled, is_deleted, delete_token)
VALUES (9005, 'test_scorer2', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试评审用户2', 'scorer', 1, 0, 0),
       (9006, 'test_normal2', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试普通用户2', 'normal', 1, 0, 0);

INSERT INTO scoring_standard (id, creator_id, name)
VALUES (9001, 1, '认证测试打分标准');

INSERT INTO scoring_indicator_category (id, standard_id, name, description, sort)
VALUES (9001, 9001, '功能实现', '功能实现指标', 0);

INSERT INTO scoring_indicator (id, standard_id, category_id, name, description, min_score, max_score, sort)
VALUES (9001, 9001, 9001, '完成度', '完成度指标', 0, 100, 0);

INSERT INTO project_group_info (id, name, description, is_enabled, is_deleted)
VALUES (9001, '认证测试小组A', '认证测试小组A', 1, 0),
       (9002, '认证测试小组B', '认证测试小组B', 1, 0);

INSERT INTO reviewer_group (id, name, description, creator_id, is_enabled, is_deleted)
VALUES (9001, '认证测试评审组1', '认证测试评审组1', 2, 1, 0),
       (9002, '认证测试评审组2', '认证测试评审组2', 2, 1, 0);

INSERT INTO reviewer_group_member (id, group_id, user_id)
VALUES (9001, 9001, 3),
       (9002, 9002, 9005);

INSERT INTO project (id, name, description, start_date, end_date, status, is_enabled, allow_submission,
                     standard_id, malicious_rule_type, creator_id)
VALUES (9001, '认证测试项目A', '认证测试项目A', NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY, 'ongoing', 1, 1,
        9001, 'AUTO', 2),
       (9002, '认证测试项目B', '认证测试项目B', NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY, 'ongoing', 1, 0,
        9001, 'AUTO', 2);

INSERT INTO project_group (id, project_id, group_info_id)
VALUES (9001, 9001, 9001),
       (9002, 9002, 9002);

INSERT INTO project_scorer (id, project_id, user_id)
VALUES (9001, 9001, 3),
       (9002, 9002, 9005);

INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score, is_malicious)
VALUES (9001, 9001, 9001, 3, 80.00, 0);

INSERT INTO scoring_record_detail (id, record_id, indicator_id, score)
VALUES (9001, 9001, 9001, 80.00);

-- 学生提交记录：9001 属于 normal(4)，9002 属于 normal2(9006)，用于验证普通用户数据隔离
INSERT INTO submission_record (id, project_id, user_id, description, status, submit_count,
                               file_path, file_hash, file_size, file_original_name,
                               ppt_path, ppt_hash, ppt_size, ppt_original_name,
                               reviewer_id, final_score, review_comment, reviewed_at)
VALUES (9001, 9001, 4, '认证测试提交-用户4', 'scored', 1,
        'test/project-a.zip', 'hash-a', 100, 'project-a.zip',
        'test/ppt-a.pdf', 'hash-ppt-a', 100, 'ppt-a.pdf',
        2, 88.50, '测试评语', NOW()),
       (9002, 9001, 9006, '认证测试提交-用户9006', 'scored', 1,
        'test/project-b.zip', 'hash-b', 100, 'project-b.zip',
        'test/ppt-b.pdf', 'hash-ppt-b', 100, 'ppt-b.pdf',
        2, 91.00, '测试评语2', NOW());
