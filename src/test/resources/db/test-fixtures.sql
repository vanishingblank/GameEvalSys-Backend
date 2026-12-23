-- 确定性测试夹具（仅用于隔离测试环境，禁止用于任何真实环境）
-- 集成测试依赖固定用户 ID：
--   1 = super_admin
--   2 = admin
--   3 = scorer（非管理员，用于 403 断言）
--   4 = normal
-- 所有测试账号的口令均为 test123456（BCrypt 哈希见下）。
-- 使用 INSERT IGNORE 保证重复执行/并发测试时幂等；测试事务回滚后不会遗留数据。
INSERT IGNORE INTO sys_user (id, username, password, name, role, is_enabled, is_deleted, delete_token)
VALUES (1, 'test_super_admin', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试超级管理员', 'super_admin', 1, 0, 0),
       (2, 'test_admin', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试管理员', 'admin', 1, 0, 0),
       (3, 'test_scorer', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试评审用户', 'scorer', 1, 0, 0),
       (4, 'test_normal', '$2a$10$xZQRnbvQHfN0lq5h3RD2quTqCpcPyMVsfJa4NDwI7l7knhO9xNcVK', '测试普通用户', 'normal', 1, 0, 0);
