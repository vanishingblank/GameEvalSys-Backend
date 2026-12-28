-- ============================================================================
-- GameEvalSys 权威数据库 Schema（全新安装）
-- ============================================================================
-- 本文件用于 Docker 初始化（docker-entrypoint-initdb.d / deploy/test/init-test-db.sh）
-- 与 LXC 全新安装；必须可直接由 mariadb/mysql 客户端整体执行。
--
-- 内容生成方式：
--   本文件 = 数据库创建/USE 头部 + src/main/resources/db/migration/V1__baseline_schema.sql + V3+
--   主体（两处必须保持一致）。deploy/lxc-multi-ct/ct-mariadb/01-schema.sql 是
--   本文件的同步副本（字节一致，校验方式见 docs/operations/database-migration.md）。
--
-- 修改规则：
--   * 后续结构变更不要直接改本文件主体，而是新增 Flyway 迁移 V3+，并同步更新本文件
--     与 LXC 副本（便于全新安装与升级后结构一致）。
--   * 历史脚本 src/main/resources/db/sql.sql、testSql.sql、sqlScheduler*.sql、
--     src/main/resources/db/devDataTransfer/*.sql 已废弃，不再作为初始化依据。
--
-- 事件调度器：
--   文件尾部创建 update_project_status 事件；服务器需开启 event_scheduler
--   （Docker Compose 已带 --event-scheduler=ON；LXC/原生 MariaDB 请在服务配置中开启）。
--   不再执行 SET GLOBAL event_scheduler=ON，避免应用数据库用户无 SUPER 权限时失败。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS gameeval
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE gameeval;

-- ============================================================================
-- GameEvalSys 数据库基线 Schema（Flyway V1）
-- ============================================================================
-- 权威来源说明：
--   * 全新安装权威文件：deploy/shared/mariadb/01-schema.sql
--     （= 数据库创建/USE 头部 + 与本文件完全一致的主体）
--   * 本文件是 Flyway 在目标 schema 内执行的全新库基线；不含 CREATE DATABASE / USE。
--   * 已存在的库不会执行 V1：baseline-on-migrate 会把已有库标记为 V1 基线，
--     随后由 V2+ 增量迁移升级（见 V2__upgrade_from_legacy_deploy_schema.sql）。
--   * 已发布的迁移文件不可修改；后续结构变更请新增 V3、V4...
-- ============================================================================

SET NAMES utf8mb4;

-- 系统用户表
CREATE TABLE `sys_user` (
                            `id` bigint NOT NULL AUTO_INCREMENT COMMENT '用户ID',
                            `username` varchar(50) NOT NULL COMMENT '用户名（唯一）',
                            `password` varchar(100) NOT NULL COMMENT '密码（加密存储）',
                            `name` varchar(50) NOT NULL COMMENT '真实姓名',
                            `role` varchar(20) NOT NULL COMMENT '角色：super_admin/管理员 admin/打分用户 scorer/普通用户 normal',
                            `is_enabled` tinyint(1) DEFAULT 1 COMMENT '是否启用：1-是 0-否',
                            `is_deleted` tinyint(1) NOT NULL DEFAULT 0 COMMENT '软删除：0-否 1-是',
                            `deleted_time` datetime DEFAULT NULL COMMENT '删除时间',
                            `delete_token` bigint NOT NULL DEFAULT 0 COMMENT '删除占位token，活跃=0，已删=唯一值',
                            `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                            `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                            PRIMARY KEY (`id`),
                            UNIQUE KEY `uk_username_token` (`username`,`delete_token`),
                            KEY `idx_role` (`role`),
                            KEY `idx_is_deleted_enabled` (`is_deleted`,`is_enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统用户表';

-- 菜单路由表
CREATE TABLE `sys_menu` (
                           `id` bigint NOT NULL AUTO_INCREMENT COMMENT '菜单ID',
                           `parent_id` bigint DEFAULT 0 COMMENT '父级菜单ID，顶级为0',
                           `menu_code` varchar(64) NOT NULL COMMENT '菜单编码',
                           `menu_type` varchar(20) NOT NULL COMMENT '菜单类型：dir/menu/button',
                           `title` varchar(100) NOT NULL COMMENT '标题',
                           `path` varchar(255) NOT NULL COMMENT '路由路径',
                           `route_name` varchar(64) NOT NULL COMMENT '路由名称',
                           `icon` varchar(64) DEFAULT '' COMMENT '图标',
                           `hidden` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否隐藏',
                           `component_code` varchar(64) DEFAULT '' COMMENT '前端组件映射编码',
                           `sort_num` int NOT NULL DEFAULT 0 COMMENT '排序号',
                           `is_enabled` tinyint(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
                           `is_deleted` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否删除',
                           `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                           `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                           PRIMARY KEY (`id`),
                           UNIQUE KEY `uk_menu_code` (`menu_code`),
                           KEY `idx_parent_id` (`parent_id`),
                           KEY `idx_sort_num` (`sort_num`),
                           KEY `idx_enabled_deleted` (`is_enabled`,`is_deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单路由表';

-- 角色菜单关联表
CREATE TABLE `sys_role_menu` (
                                `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
                                `role_code` varchar(32) NOT NULL COMMENT '角色编码',
                                `menu_code` varchar(64) NOT NULL COMMENT '菜单编码',
                                `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                PRIMARY KEY (`id`),
                                UNIQUE KEY `uk_role_menu` (`role_code`, `menu_code`),
                                KEY `idx_role_code` (`role_code`),
                                KEY `idx_menu_code` (`menu_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色菜单关联表';

INSERT INTO `sys_menu` (`id`, `parent_id`, `menu_code`, `menu_type`, `title`, `path`, `route_name`, `icon`, `hidden`, `component_code`, `sort_num`, `is_enabled`, `is_deleted`) VALUE
    (1, 0, 'home', 'menu', '首页', '/home', 'home', 'HomeFilled', 0, 'normal-home', 1, 1, 0),
    (2, 0, 'scoring-list', 'menu', '打分项目列表', '/scoring', 'scoringRoot', 'Edit', 0, 'normal-scoring-list', 2, 1, 0),
    (6, 0, 'admin', 'dir', '管理面板', '/admin', 'adminRoot', 'Setting', 0, '', 3, 1, 0),
    (21, 0, 'statistic', 'dir', '数据统计', '/admin/statistic', 'statisticRoot', 'Histogram', 0, '', 4, 1, 0),
    (17, 0, 'super-admin', 'dir', '后台管理', '/super-admin', '/super-admin', 'Grid', 0, '', 5, 1, 0),
    (3, 2, 'scoring-project', 'menu', '项目打分', '/scoring/:projectId', 'projectScoring', '', 1, 'normal-project-scoring', 2, 1, 0),
    (7, 6, 'admin-project', 'menu', '项目管理', '/admin/project', 'projectList', 'Management', 0, 'admin-project-list', 5, 1, 0),
    (20, 6, 'admin-project-group', 'menu', '项目受审队伍管理', '/admin/project-groups', 'projectGroupList', 'User', 0, 'admin-project-group', 4, 1, 0),
    (11, 6, 'admin-reviewer-group', 'menu', '评审队伍管理', '/admin/reviewer-group', 'reviewerGroupList', 'UserFilled', 0, 'admin-reviewer-group', 1, 1, 0),
    (14, 6, 'admin-scoring-stds', 'menu', '打分标准', '/admin/scoring-stds', 'scoringStdList', 'Checked', 0, 'admin-scoring-stds', 3, 1, 0),
    (15, 6, 'admin-user', 'menu', '用户管理', '/admin/user', 'userList', 'User', 0, 'admin-user', 2, 1, 0),
    (8, 7, 'admin-project-edit', 'menu', '编辑项目', '/admin/project/edit/:id', 'projectEdit', 'Management', 1, 'admin-project-edit', 1, 1, 0),
    (12, 11, 'admin-reviewer-group-add', 'menu', '评审队伍添加', '/admin/reviewer-groups/add', 'reviewerGroupAdd', 'OfficeBuilding', 1, 'admin-reviewer-group-upsert', 1, 1, 0),
    (13, 11, 'admin-reviewer-group-edit', 'menu', '评审队伍编辑', '/admin/reviewer-groups/edit/:id', 'reviewerGroupEdit', 'OfficeBuilding', 1, 'admin-reviewer-group-upsert', 2, 1, 0),
    (16, 21, 'admin-statistic', 'menu', '平台统计', '/admin/statistic/platform', 'adminStatistic', 'Histogram', 0, 'admin-statistic', 1, 1, 0),
    (9, 21, 'admin-project-statistic', 'menu', '项目打分统计', '/admin/project/statistic', 'projectStatisticList', 'DataAnalysis', 0, 'admin-project-statistic', 2, 1, 0),
    (10, 9, 'admin-project-statistic-detail', 'menu', '打分统计详情', '/admin/project/statistic/:projectId', 'projectStatisticDetail', 'DataAnalysis', 1, 'admin-project-statistic-detail', 1, 1, 0),
    (18, 17, 'super-monitor-online', 'menu', '用户在线管理', '/super-admin/monitor/online', 'monitorOnline', 'UserFilled', 0, 'super-monitor-online', 3, 1, 0),
    (19, 17, 'super-monitor-server', 'menu', '服务器面板', '/super-admin/monitor/server', 'monitorServer', 'DataLine', 0, 'super-monitor-server', 2, 1, 0),
    (23, 17, 'super-admin-menu-management', 'menu', '菜单管理', '/super-admin/menu', 'menuManagement', 'Grid', 0, 'super-menu-management', 1, 1, 0);

INSERT INTO `sys_role_menu` (`role_code`, `menu_code`) VALUES
('normal', 'home'),

('scorer', 'home'),
('scorer', 'scoring-list'),
('scorer', 'scoring-project'),

('admin', 'home'),
('admin', 'admin'),
('admin', 'admin-project'),
('admin', 'admin-project-edit'),
('admin', 'admin-project-statistic'),
('admin', 'admin-project-statistic-detail'),
('admin', 'admin-reviewer-group'),
('admin', 'admin-reviewer-group-add'),
('admin', 'admin-reviewer-group-edit'),
('admin', 'admin-scoring-stds'),
('admin', 'admin-user'),
('admin', 'admin-statistic'),
('admin', 'admin-project-group'),

('super_admin', 'home'),
('super_admin', 'scoring-list'),
('super_admin', 'scoring-project'),
('super_admin', 'admin'),
('super_admin', 'admin-project'),
('super_admin', 'admin-project-edit'),
('super_admin', 'admin-project-statistic'),
('super_admin', 'admin-project-statistic-detail'),
('super_admin', 'admin-reviewer-group'),
('super_admin', 'admin-reviewer-group-add'),
('super_admin', 'admin-reviewer-group-edit'),
('super_admin', 'admin-scoring-stds'),
('super_admin', 'admin-user'),
('super_admin', 'admin-statistic'),
('super_admin', 'admin-project-group'),

('super_admin', 'super-admin-menu-management'),
('super_admin', 'super-monitor-online'),
('super_admin', 'super-monitor-server');

-- 打分标准主表
CREATE TABLE `scoring_standard` (
                                    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '标准ID',
                                    `creator_id` bigint NOT NULL COMMENT '创建人ID',
                                    `name` varchar(100) NOT NULL COMMENT '打分标准名称',
                                    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                    PRIMARY KEY (`id`),
                                    KEY `idx_creator_id` (`creator_id`),
                                    CONSTRAINT `fk_standard_creator` FOREIGN KEY (`creator_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打分标准主表';

-- 打分指标分类表
CREATE TABLE `scoring_indicator_category` (
                                             `id` bigint NOT NULL AUTO_INCREMENT COMMENT '分类ID',
                                             `standard_id` bigint NOT NULL COMMENT '所属打分标准ID',
                                             `name` varchar(100) NOT NULL COMMENT '分类名称',
                                             `description` varchar(500) DEFAULT '' COMMENT '分类说明',
                                             `sort` int DEFAULT 0 COMMENT '分类排序号',
                                             `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                             `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                             PRIMARY KEY (`id`),
                                             KEY `idx_standard_id` (`standard_id`),
                                             CONSTRAINT `fk_indicator_category_standard` FOREIGN KEY (`standard_id`) REFERENCES `scoring_standard` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打分指标分类表';

-- 打分指标表
CREATE TABLE `scoring_indicator` (
                                     `id` bigint NOT NULL AUTO_INCREMENT COMMENT '指标ID',
                                     `standard_id` bigint NOT NULL COMMENT '关联标准ID',
                                     `category_id` bigint DEFAULT NULL COMMENT '分类ID',
                                     `name` varchar(100) NOT NULL COMMENT '指标名称',
                                     `description` varchar(500) DEFAULT '' COMMENT '指标说明',
                                     `min_score` int NOT NULL COMMENT '分值最小值',
                                     `max_score` int NOT NULL COMMENT '分值最大值',
                                     `sort` int DEFAULT 0 COMMENT '排序号',
                                     `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                     PRIMARY KEY (`id`),
                                     KEY `idx_standard_id` (`standard_id`),
                                     KEY `idx_category_id` (`category_id`),
                                     CONSTRAINT `fk_indicator_standard` FOREIGN KEY (`standard_id`) REFERENCES `scoring_standard` (`id`) ON DELETE CASCADE,
                                     CONSTRAINT `fk_indicator_category` FOREIGN KEY (`category_id`) REFERENCES `scoring_indicator_category` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打分指标表';

-- 课题项目表
CREATE TABLE `project` (
                           `id` bigint NOT NULL AUTO_INCREMENT COMMENT '项目ID',
                           `name` varchar(200) NOT NULL COMMENT '项目名称',
                           `description` varchar(1000) DEFAULT '' COMMENT '项目描述',
                           `start_date` datetime NOT NULL COMMENT '起始时间',
                           `end_date` datetime NOT NULL COMMENT '结束时间',
                           `status` varchar(20) DEFAULT 'not_started' COMMENT '项目状态：not_started-未开始/ongoing-进行中/ended-已结束',
                           `is_enabled` tinyint(1) DEFAULT 1 COMMENT '是否启用：1-是 0-否',
                           `allow_submission` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否开启作业提交：1-是 0-否',
                           `submission_start_date` datetime DEFAULT NULL COMMENT '作业提交开始时间，为空时跟随项目开始时间',
                           `submission_end_date` datetime DEFAULT NULL COMMENT '作业提交截止时间，为空时跟随项目结束时间',
                           `submission_file_types` varchar(255) NOT NULL DEFAULT 'zip,rar,7z' COMMENT '允许提交的项目文件类型，逗号分隔',
                           `submission_ppt_types` varchar(255) NOT NULL DEFAULT 'ppt,pptx,pdf' COMMENT '允许提交的答辩材料文件类型，逗号分隔',
                           `submission_max_size` bigint NOT NULL DEFAULT 524288000 COMMENT '项目文件最大大小，单位字节',
                           `submission_ppt_max_size` bigint NOT NULL DEFAULT 104857600 COMMENT '答辩材料最大大小，单位字节',
                           `submission_required` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否要求学生必须提交：1-是 0-否',
                           `enable_ai_scoring` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否启用 AI 自动评分：1-是 0-否',
                           `enable_resubmit` tinyint(1) NOT NULL DEFAULT 1 COMMENT '截止前是否允许覆盖提交：1-是 0-否',
                           `is_deleted` tinyint(1) NOT NULL DEFAULT 0 COMMENT '软删除：0-否 1-是',
                           `standard_id` bigint NOT NULL COMMENT '关联打分标准ID',
                           `malicious_rule_type` varchar(20) NOT NULL DEFAULT 'AUTO' COMMENT '恶意打分判定规则：AUTO/THRESHOLD',
                           `malicious_score_lower` decimal(10,2) DEFAULT NULL COMMENT '恶意阈值下限（THRESHOLD模式）',
                           `malicious_score_upper` decimal(10,2) DEFAULT NULL COMMENT '恶意阈值上限（THRESHOLD模式）',
                           `creator_id` bigint NOT NULL COMMENT '创建人ID',
                           `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                           `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                           PRIMARY KEY (`id`),
                           KEY `idx_status` (`status`),
                           KEY `idx_project_is_deleted` (`is_deleted`),
                           KEY `idx_standard_id` (`standard_id`),
                           KEY `idx_creator_id` (`creator_id`),
                           CONSTRAINT `fk_project_standard` FOREIGN KEY (`standard_id`) REFERENCES `scoring_standard` (`id`) ON DELETE RESTRICT,
                           CONSTRAINT `fk_project_creator` FOREIGN KEY (`creator_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课题项目表';

-- ==========================================
-- 【调整 1】小组信息主表 (独立存在的小组库)
-- ==========================================
CREATE TABLE `project_group_info` (
                                      `id` bigint NOT NULL AUTO_INCREMENT COMMENT '小组ID (主键)',
                                      `name` varchar(100) NOT NULL COMMENT '小组名称',
                                      `description` varchar(500) DEFAULT '' COMMENT '小组描述',
                                      `is_enabled` tinyint(1) DEFAULT 1 COMMENT '是否启用：1-是 0-否',
                                      `is_deleted` tinyint(1) NOT NULL DEFAULT 0 COMMENT '软删除：0-否 1-是',
                                      `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                      `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                      PRIMARY KEY (`id`),
                                      KEY `idx_group_info_is_deleted` (`is_deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='小组信息主表';

-- ==========================================
-- 【调整 2】项目-小组关联表 (关系表)
-- ==========================================
CREATE TABLE `project_group` (
                                 `id` bigint NOT NULL AUTO_INCREMENT COMMENT '关联ID',
                                 `project_id` bigint NOT NULL COMMENT '项目ID',
                                 `group_info_id` bigint NOT NULL COMMENT '小组信息ID (关联 project_group_info)',
                                 `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                 `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                 PRIMARY KEY (`id`),
                                 UNIQUE KEY `uk_project_group` (`project_id`, `group_info_id`), -- 防止同一个小组在同一个项目中被重复添加
                                 KEY `idx_project_id` (`project_id`),
                                 KEY `idx_group_info_id` (`group_info_id`),
                                 CONSTRAINT `fk_rel_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE,
                                 CONSTRAINT `fk_rel_group_info` FOREIGN KEY (`group_info_id`) REFERENCES `project_group_info` (`id`) ON DELETE RESTRICT -- 限制：如果小组还在项目中使用，不允许直接删除小组信息
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目-小组关联表';

-- 项目-打分用户关联表
CREATE TABLE `project_scorer` (
                                  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '关联ID',
                                  `project_id` bigint NOT NULL COMMENT '项目ID',
                                  `user_id` bigint NOT NULL COMMENT '打分用户ID',
                                  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                  PRIMARY KEY (`id`),
                                  UNIQUE KEY `uk_project_user` (`project_id`,`user_id`),
                                  KEY `idx_user_id` (`user_id`),
                                  CONSTRAINT `fk_scorer_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE,
                                  CONSTRAINT `fk_scorer_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目-打分用户关联表';

-- 打分记录主表
CREATE TABLE `scoring_record` (
                                  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
                                  `project_id` bigint NOT NULL COMMENT '项目ID',
                                  `group_info_id` bigint NOT NULL COMMENT '被打分小组信息ID',
                                  `user_id` bigint NOT NULL COMMENT '打分用户ID',
                                  `total_score` decimal(10,2) NOT NULL COMMENT '总分',
                                  `is_malicious` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否恶意打分：0-否 1-是',
                                  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '打分时间',
                                  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                  PRIMARY KEY (`id`),
                                  UNIQUE KEY `uk_project_group_user` (`project_id`,`group_info_id`,`user_id`),
                                  KEY `idx_group_info_id` (`group_info_id`),
                                  KEY `idx_project_group_info` (`project_id`,`group_info_id`),
                                  KEY `idx_user_id` (`user_id`),
                                  KEY `idx_project_user_malicious` (`project_id`,`user_id`,`is_malicious`),
                                  CONSTRAINT `fk_record_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE,
                                  CONSTRAINT `fk_record_project_group_info` FOREIGN KEY (`project_id`, `group_info_id`)
                                      REFERENCES `project_group` (`project_id`, `group_info_id`) ON DELETE CASCADE,
                                  CONSTRAINT `fk_record_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打分记录主表';

-- 打分记录明细表
CREATE TABLE `scoring_record_detail` (
                                         `id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
                                         `record_id` bigint NOT NULL COMMENT '关联打分记录ID',
                                         `indicator_id` bigint NOT NULL COMMENT '指标ID',
                                         `score` decimal(10,2) NOT NULL COMMENT '该指标的打分值',
                                         PRIMARY KEY (`id`),
                                         UNIQUE KEY `uk_record_indicator` (`record_id`,`indicator_id`),
                                         KEY `idx_indicator_id` (`indicator_id`),
                                         CONSTRAINT `fk_detail_record` FOREIGN KEY (`record_id`) REFERENCES `scoring_record` (`id`) ON DELETE CASCADE,
                                         CONSTRAINT `fk_detail_indicator` FOREIGN KEY (`indicator_id`) REFERENCES `scoring_indicator` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打分记录明细表';

-- 项目统计汇总表（项目维度）
CREATE TABLE `project_statistics_project_summary` (
                                                    `project_id` bigint NOT NULL COMMENT '项目ID',
                                                    `raw_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '原始平均分',
                                                    `normalized_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '标准化后平均分',
                                                    `processed_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '处理后平均分',
                                                    `abnormal_count` int NOT NULL DEFAULT 0 COMMENT '异常评分数',
                                                    `sample_size` int NOT NULL DEFAULT 0 COMMENT '总样本数',
                                                    `valid_sample_size` int NOT NULL DEFAULT 0 COMMENT '有效样本数',
                                                    `updated_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                                    PRIMARY KEY (`project_id`),
                                                    CONSTRAINT `fk_psps_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目统计汇总表（项目维度）';

-- 项目统计汇总表（小组维度）
CREATE TABLE `project_statistics_group_summary` (
                                                   `project_id` bigint NOT NULL COMMENT '项目ID',
                                                   `group_id` bigint NOT NULL COMMENT '小组ID',
                                                   `group_name` varchar(100) NOT NULL COMMENT '小组名称',
                                                   `raw_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '原始平均分',
                                                   `normalized_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '标准化后平均分',
                                                   `processed_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '处理后平均分',
                                                   `abnormal_count` int NOT NULL DEFAULT 0 COMMENT '异常评分数',
                                                   `sample_size` int NOT NULL DEFAULT 0 COMMENT '总样本数',
                                                   `valid_sample_size` int NOT NULL DEFAULT 0 COMMENT '有效样本数',
                                                   `updated_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                                   PRIMARY KEY (`project_id`, `group_id`),
                                                   KEY `idx_psgs_project_id` (`project_id`),
                                                   CONSTRAINT `fk_psgs_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目统计汇总表（小组维度）';

-- 项目统计汇总表（指标维度）
CREATE TABLE `project_statistics_indicator_summary` (
                                                      `project_id` bigint NOT NULL COMMENT '项目ID',
                                                      `indicator_id` bigint NOT NULL COMMENT '指标ID',
                                                      `indicator_name` varchar(100) NOT NULL COMMENT '指标名称',
                                                      `raw_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '原始平均分',
                                                      `normalized_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '标准化后平均分',
                                                      `processed_average_score` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '处理后平均分',
                                                      `abnormal_count` int NOT NULL DEFAULT 0 COMMENT '异常评分数',
                                                      `total_abnormal_count` int NOT NULL DEFAULT 0 COMMENT '总异常评分数',
                                                      `sample_size` int NOT NULL DEFAULT 0 COMMENT '总样本数',
                                                      `valid_sample_size` int NOT NULL DEFAULT 0 COMMENT '有效样本数',
                                                      `updated_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                                      PRIMARY KEY (`project_id`, `indicator_id`),
                                                      KEY `idx_psis_project_id` (`project_id`),
                                                      CONSTRAINT `fk_psis_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目统计汇总表（指标维度）';

-- 项目统计汇总表（评委分布）
CREATE TABLE `project_statistics_scorer_distribution_summary` (
                                                                `project_id` bigint NOT NULL COMMENT '项目ID',
                                                                `user_id` bigint NOT NULL COMMENT '打分用户ID',
                                                                `user_name` varchar(100) NOT NULL COMMENT '打分用户姓名',
                                                                `score_range` varchar(20) NOT NULL COMMENT '分数区间',
                                                                `count` int NOT NULL DEFAULT 0 COMMENT '数量',
                                                                `updated_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                                                PRIMARY KEY (`project_id`, `user_id`, `score_range`),
                                                                KEY `idx_pssds_project_id` (`project_id`),
                                                                CONSTRAINT `fk_pssds_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目统计汇总表（评委分布）';

-- 评审组主表
CREATE TABLE `reviewer_group` (
                                  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '评审组ID',
                                  `name` varchar(100) NOT NULL COMMENT '评审组名称',
                                  `description` varchar(500) DEFAULT '' COMMENT '评审组描述',
                                  `creator_id` bigint NOT NULL COMMENT '创建人ID',
                                  `is_enabled` tinyint(1) DEFAULT 1 COMMENT '是否启用：1-是 0-否',
                                  `is_deleted` tinyint(1) NOT NULL DEFAULT 0 COMMENT '软删除：0-否 1-是',
                                  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                  PRIMARY KEY (`id`),
                                  KEY `idx_creator_id` (`creator_id`),
                                  KEY `idx_reviewer_group_is_deleted` (`is_deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='评审组主表';

-- 评审组成员关联表
CREATE TABLE `reviewer_group_member` (
                                         `id` bigint NOT NULL AUTO_INCREMENT COMMENT '关联ID',
                                         `group_id` bigint NOT NULL COMMENT '评审组ID',
                                         `user_id` bigint NOT NULL COMMENT '用户ID',
                                         `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '加入时间',
                                         PRIMARY KEY (`id`),
                                         UNIQUE KEY `uk_group_user` (`group_id`, `user_id`),
                                         KEY `idx_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='评审组成员关联表';


-- ==========================================
-- 学生作业提交记录表
-- ==========================================
CREATE TABLE `submission_record` (
                                     `id` bigint NOT NULL AUTO_INCREMENT COMMENT '提交记录ID',
                                     `project_id` bigint NOT NULL COMMENT '项目ID',
                                     `user_id` bigint NOT NULL COMMENT '学生用户ID',
                                     `description` varchar(500) DEFAULT '' COMMENT '提交说明',
                                     `status` varchar(20) NOT NULL DEFAULT 'pending' COMMENT '提交状态：pending/scoring/scored/returned',
                                     `submit_count` int NOT NULL DEFAULT 1 COMMENT '提交次数（覆盖提交递增）',
                                     `file_path` varchar(500) NOT NULL COMMENT '项目文件路径',
                                     `file_hash` varchar(128) NOT NULL COMMENT '项目文件哈希',
                                     `file_size` bigint NOT NULL COMMENT '项目文件大小（字节）',
                                     `file_original_name` varchar(255) NOT NULL COMMENT '项目文件原始名称',
                                     `ppt_path` varchar(500) NOT NULL COMMENT '答辩材料路径',
                                     `ppt_hash` varchar(128) NOT NULL COMMENT '答辩材料哈希',
                                     `ppt_size` bigint NOT NULL COMMENT '答辩材料大小（字节）',
                                     `ppt_original_name` varchar(255) NOT NULL COMMENT '答辩材料原始名称',
                                     `reviewer_id` bigint DEFAULT NULL COMMENT '最终评分教师ID',
                                     `final_score` decimal(10,2) DEFAULT NULL COMMENT '最终得分',
                                     `review_comment` varchar(1000) DEFAULT NULL COMMENT '教师评语',
                                     `reviewed_at` datetime DEFAULT NULL COMMENT '教师最终评分时间',
                                     `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '首次提交时间',
                                     `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
                                     PRIMARY KEY (`id`),
                                     UNIQUE KEY `uk_submission_project_user` (`project_id`,`user_id`),
                                     KEY `idx_submission_user` (`user_id`),
                                     KEY `idx_submission_status` (`status`),
                                     CONSTRAINT `fk_submission_record_project` FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT,
                                     CONSTRAINT `fk_submission_record_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT,
                                     CONSTRAINT `fk_submission_record_reviewer` FOREIGN KEY (`reviewer_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学生作业提交记录表';

-- ==========================================
-- 作业评分明细表（预留 AI / 教师双轨评分）
-- ==========================================
CREATE TABLE `submission_score` (
                                    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '评分记录ID',
                                    `submission_id` bigint NOT NULL COMMENT '提交记录ID',
                                    `scorer_id` bigint DEFAULT NULL COMMENT '评分人ID，AI 评分可为空',
                                    `scorer_type` varchar(20) NOT NULL DEFAULT 'teacher' COMMENT '评分来源：teacher/ai',
                                    `total_score` decimal(10,2) DEFAULT NULL COMMENT '总分',
                                    `max_score` decimal(10,2) DEFAULT NULL COMMENT '满分',
                                    `comment` varchar(1000) DEFAULT NULL COMMENT '评分说明',
                                    `dimension_scores` json DEFAULT NULL COMMENT '维度评分 JSON',
                                    `is_final` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否为最终分数：1-是 0-否',
                                    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                                    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                                    PRIMARY KEY (`id`),
                                    KEY `idx_submission_score_submission` (`submission_id`),
                                    KEY `idx_submission_score_final` (`is_final`),
                                    CONSTRAINT `fk_submission_score_submission` FOREIGN KEY (`submission_id`) REFERENCES `submission_record` (`id`) ON DELETE CASCADE,
                                    CONSTRAINT `fk_submission_score_user` FOREIGN KEY (`scorer_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='作业评分记录表';

-- ============================================================
-- 项目状态自动更新事件：每天 00:01 按项目起止时间重算 status
-- 说明：
-- - 服务器需开启事件调度器（Docker Compose 已通过 --event-scheduler=ON 开启；
--   LXC/原生 MariaDB 需在服务配置中设置 event_scheduler=ON）。
-- - 使用 IF NOT EXISTS，不覆盖已存在的自定义事件。
-- ============================================================
DELIMITER $$

CREATE EVENT IF NOT EXISTS update_project_status
ON SCHEDULE EVERY 1 DAY
STARTS TIMESTAMP(CURRENT_DATE, '00:01:00')
DO
BEGIN
    UPDATE project
    SET status = CASE
        WHEN NOW() < start_date THEN 'not_started'
        WHEN NOW() > end_date THEN 'ended'
        ELSE 'ongoing'
    END
    WHERE status <> CASE
            WHEN NOW() < start_date THEN 'not_started'
            WHEN NOW() > end_date THEN 'ended'
            ELSE 'ongoing'
    END;
END$$

DELIMITER ;
-- BEGIN V3__ai_generation.sql
-- P0: immutable request identity. No prompts, provider bodies or draft content.
CREATE TABLE IF NOT EXISTS ai_generation_run (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    requester_id BIGINT NOT NULL,
    feature VARCHAR(32) NOT NULL,
    idempotency_key VARBINARY(96) NOT NULL,
    input_hash CHAR(64) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(128) NOT NULL,
    prompt_version VARCHAR(32) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    input_tokens BIGINT NOT NULL DEFAULT 0,
    output_tokens BIGINT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(96),
    lease_until DATETIME(6),
    error_code VARCHAR(48),
    started_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6),
    UNIQUE KEY uk_ai_request (requester_id, feature, idempotency_key),
    KEY idx_ai_claim (status, lease_until, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- MINUTE: requests per user/feature. DAY: reserved + settled tokens across users.
CREATE TABLE IF NOT EXISTS ai_budget_bucket (
    period_type VARCHAR(8) NOT NULL,
    period_start DATETIME NOT NULL,
    requester_id BIGINT NOT NULL,
    feature VARCHAR(32) NOT NULL,
    amount BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (period_type, period_start, requester_id, feature)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ai_generation_call (
    run_id BIGINT NOT NULL,
    batch_no INT NOT NULL DEFAULT 0,
    attempt INT NOT NULL,
    budget_day DATE NOT NULL,
    reserved_tokens BIGINT NOT NULL,
    input_tokens BIGINT,
    output_tokens BIGINT,
    status VARCHAR(16) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6),
    PRIMARY KEY (run_id, batch_no, attempt),
    CONSTRAINT fk_ai_call_run FOREIGN KEY (run_id) REFERENCES ai_generation_run(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- END V3__ai_generation.sql
-- BEGIN V4__rubric_levels.sql
ALTER TABLE scoring_indicator ADD COLUMN IF NOT EXISTS rubric_levels JSON DEFAULT NULL;
-- END V4__rubric_levels.sql
-- BEGIN V5__ai_statistics_report.sql
-- READY is immutable. A retry replaces current_run_id only on a retryable FAILED row.
CREATE TABLE IF NOT EXISTS ai_statistics_report (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    current_run_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    snapshot_json JSON,
    content_json JSON,
    error_code VARCHAR(48),
    retryable TINYINT(1) NOT NULL DEFAULT 0,
    UNIQUE KEY uk_ai_report_current_run (current_run_id),
    KEY idx_ai_report_history (project_id, created_at, id),
    CONSTRAINT fk_ai_report_project FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE RESTRICT,
    CONSTRAINT fk_ai_report_run FOREIGN KEY (current_run_id) REFERENCES ai_generation_run(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- For REPORT, lease_until is also the earliest claim time while QUEUED.
-- attempts counts provider dispatches. lease_token fences successive worker owners.
ALTER TABLE ai_generation_run
    ADD COLUMN IF NOT EXISTS report_id BIGINT,
    ADD COLUMN IF NOT EXISTS lease_token INT NOT NULL DEFAULT 0,
    ADD INDEX IF NOT EXISTS idx_ai_report_claim (feature, status, lease_until, id),
    ADD INDEX IF NOT EXISTS idx_ai_run_report (report_id);
-- END V5__ai_statistics_report.sql
-- BEGIN V6__project_peer_roster.sql
-- 项目没有名单行时沿用原评分规则。仅显式启用后创建版本和成员。
CREATE TABLE IF NOT EXISTS project_peer_roster (
    project_id BIGINT NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    PRIMARY KEY (project_id),
    CONSTRAINT fk_peer_roster_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS project_peer_member (
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    group_info_id BIGINT NULL,
    review_only TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (project_id, user_id),
    KEY idx_peer_group (project_id, group_info_id),
    CONSTRAINT ck_peer_assignment CHECK (
        (review_only = 0 AND group_info_id IS NOT NULL) OR (review_only = 1 AND group_info_id IS NULL)
    ),
    CONSTRAINT fk_peer_member_roster FOREIGN KEY (project_id)
        REFERENCES project_peer_roster (project_id) ON DELETE CASCADE,
    CONSTRAINT fk_peer_member_scorer FOREIGN KEY (project_id, user_id)
        REFERENCES project_scorer (project_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT fk_peer_member_group FOREIGN KEY (project_id, group_info_id)
        REFERENCES project_group (project_id, group_info_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- END V6__project_peer_roster.sql
-- BEGIN V7__ai_submission_grading.sql
-- AI 作业评分：每个提交只保留一个当前任务引用，结果由租约任务发布。
CREATE TABLE IF NOT EXISTS ai_submission_grade (
    submission_id BIGINT NOT NULL,
    current_run_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    input_hash CHAR(64) NOT NULL,
    result_json JSON,
    error_code VARCHAR(48),
    retryable TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (submission_id),
    UNIQUE KEY uk_ai_submission_run (current_run_id),
    KEY idx_ai_submission_claim (status, updated_at),
    CONSTRAINT fk_ai_submission_grade_submission FOREIGN KEY (submission_id)
        REFERENCES submission_record (id) ON DELETE CASCADE,
    CONSTRAINT fk_ai_submission_grade_run FOREIGN KEY (current_run_id)
        REFERENCES ai_generation_run (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- AI 参考评分保存置信度与依据；AI 行 is_final 恒为 0。
ALTER TABLE submission_score
    ADD COLUMN IF NOT EXISTS ai_confidence DECIMAL(3,2) DEFAULT NULL,
    ADD COLUMN IF NOT EXISTS ai_reasoning TEXT DEFAULT NULL;

-- 学生提交入口与教师作业评分入口。
INSERT INTO sys_menu (parent_id, menu_code, menu_type, title, path, route_name, icon, hidden,
                      component_code, sort_num, is_enabled, is_deleted)
SELECT 0, 'normal-submission', 'menu', '提交作业', '/normal/submission', 'normalSubmission', 'Document',
       0, 'normal-submission', 2, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_code = 'normal-submission');

INSERT INTO sys_menu (parent_id, menu_code, menu_type, title, path, route_name, icon, hidden,
                      component_code, sort_num, is_enabled, is_deleted)
SELECT 0, 'scoring-submissions', 'menu', '作业评分', '/scoring/submissions', 'scoringSubmissions', 'Checked',
       0, 'scoring-submission', 3, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_code = 'scoring-submissions');

INSERT IGNORE INTO sys_role_menu (role_code, menu_code) VALUES
    ('normal', 'normal-submission'),
    ('scorer', 'scoring-submissions'),
    ('admin', 'scoring-submissions'),
    ('super_admin', 'scoring-submissions');
-- END V7__ai_submission_grading.sql
-- BEGIN V8__ai_settings.sql
-- 超级管理员可在前端维护的 AI 运行配置（单行）。未落库时沿用环境变量。
-- API Key 仅保存 AES-GCM 密文，接口永不回传明文或密文。
CREATE TABLE IF NOT EXISTS ai_settings (
    id TINYINT NOT NULL,
    enabled TINYINT(1) NOT NULL,
    rubric_enabled TINYINT(1) NOT NULL,
    review_enabled TINYINT(1) NOT NULL,
    report_enabled TINYINT(1) NOT NULL,
    submission_enabled TINYINT(1) NOT NULL,
    endpoint VARCHAR(512) NOT NULL,
    model VARCHAR(128) NOT NULL,
    api_key_ciphertext TEXT NULL,
    daily_tokens BIGINT NOT NULL,
    review_daily_tokens BIGINT NOT NULL,
    report_daily_tokens BIGINT NOT NULL,
    submission_daily_tokens BIGINT NOT NULL,
    requests_per_minute INT NOT NULL,
    max_output_tokens INT NOT NULL,
    timeout_seconds INT NOT NULL,
    report_worker_enabled TINYINT(1) NOT NULL,
    report_workers INT NOT NULL,
    report_lease_seconds INT NOT NULL,
    report_queue_limit INT NOT NULL,
    submission_worker_enabled TINYINT(1) NOT NULL,
    submission_workers INT NOT NULL,
    submission_lease_seconds INT NOT NULL,
    submission_queue_limit INT NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    updated_by BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_ai_settings_singleton CHECK (id = 1),
    CONSTRAINT fk_ai_settings_updated_by FOREIGN KEY (updated_by)
        REFERENCES sys_user (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 运行配置（单行，API Key 加密保存）';

INSERT INTO sys_menu (parent_id, menu_code, menu_type, title, path, route_name, icon, hidden,
                      component_code, sort_num, is_enabled, is_deleted)
SELECT p.id, 'super-ai-settings', 'menu', 'AI 配置', '/super-admin/ai-settings', 'aiSettings', 'Setting',
       0, 'super-ai-settings', 4, 1, 0
FROM sys_menu p
WHERE p.menu_code = 'super-admin' AND p.is_deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_code = 'super-ai-settings');

INSERT IGNORE INTO sys_role_menu (role_code, menu_code) VALUES
    ('super_admin', 'super-ai-settings');
-- END V8__ai_settings.sql
-- BEGIN V9__ai_feature_limits.sql
-- 旧配置保留原来各自可用的预算、最大输出、超时和材料范围。
-- 新版本在保存配置时显式写入所有列，回退到旧版本插入时仍兼容旧字段。
ALTER TABLE ai_settings
    ADD COLUMN IF NOT EXISTS review_max_output_tokens INT NOT NULL DEFAULT (max_output_tokens),
    ADD COLUMN IF NOT EXISTS review_timeout_seconds INT NOT NULL DEFAULT (timeout_seconds),
    ADD COLUMN IF NOT EXISTS report_max_output_tokens INT NOT NULL DEFAULT (max_output_tokens),
    ADD COLUMN IF NOT EXISTS report_timeout_seconds INT NOT NULL DEFAULT (timeout_seconds),
    ADD COLUMN IF NOT EXISTS submission_max_output_tokens INT NOT NULL DEFAULT (max_output_tokens),
    ADD COLUMN IF NOT EXISTS submission_timeout_seconds INT NOT NULL DEFAULT (timeout_seconds),
    ADD COLUMN IF NOT EXISTS rubric_brief_max_chars INT NOT NULL DEFAULT 2000,
    ADD COLUMN IF NOT EXISTS submission_material_max_chars INT NOT NULL DEFAULT 20000;
-- END V9__ai_feature_limits.sql
-- BEGIN V10__submission_ppt_mode.sql
-- 保留旧项目的答辩必交要求。新装预置和 Flyway 升级均可执行。
ALTER TABLE project
    ADD COLUMN IF NOT EXISTS submission_ppt_mode VARCHAR(16) NOT NULL DEFAULT 'REQUIRED'
        COMMENT '答辩材料提交方式：必交、选交或不收'
        CHECK (BINARY submission_ppt_mode IN ('REQUIRED', 'OPTIONAL', 'DISABLED'));

ALTER TABLE submission_record
    MODIFY COLUMN ppt_path VARCHAR(500) NULL COMMENT '答辩材料路径',
    MODIFY COLUMN ppt_hash VARCHAR(128) NULL COMMENT '答辩材料哈希',
    MODIFY COLUMN ppt_size BIGINT NULL COMMENT '答辩材料大小（字节）',
    MODIFY COLUMN ppt_original_name VARCHAR(255) NULL COMMENT '答辩材料原始名称';
-- END V10__submission_ppt_mode.sql
-- BEGIN V12__classroom_projects.sql
-- 班级是教师管理的可复用学生名单。现有评审团及历史项目保留原有语义。
CREATE TABLE IF NOT EXISTS classroom (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_classroom_owner (owner_id, id),
    CONSTRAINT fk_classroom_owner FOREIGN KEY (owner_id) REFERENCES sys_user (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='教师班级';

CREATE TABLE IF NOT EXISTS classroom_member (
    classroom_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (classroom_id, user_id),
    CONSTRAINT fk_classroom_member_room FOREIGN KEY (classroom_id) REFERENCES classroom (id) ON DELETE CASCADE,
    CONSTRAINT fk_classroom_member_user FOREIGN KEY (user_id) REFERENCES sys_user (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='班级学生名单';

CREATE TABLE IF NOT EXISTS classroom_project (
    project_id BIGINT NOT NULL,
    scoring_mode VARCHAR(7) NOT NULL,
    PRIMARY KEY (project_id),
    CONSTRAINT ck_classroom_project_scoring_mode CHECK (BINARY scoring_mode IN ('TEACHER', 'PEER', 'BOTH')),
    CONSTRAINT fk_classroom_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课堂项目发布信息';

-- 每位教师的发布编号独立，结果快照随课堂项目一同提交。
CREATE TABLE IF NOT EXISTS classroom_project_publication (
    teacher_id BIGINT NOT NULL,
    publication_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT,
    creation_response JSON,
    PRIMARY KEY (teacher_id, publication_key),
    UNIQUE KEY uk_classroom_publication_project (project_id),
    CONSTRAINT ck_classroom_publication_result CHECK ((project_id IS NULL) = (creation_response IS NULL)),
    CONSTRAINT fk_classroom_publication_teacher FOREIGN KEY (teacher_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_classroom_publication_project FOREIGN KEY (project_id) REFERENCES classroom_project (project_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课堂发布编号及首次发布结果';

CREATE TABLE IF NOT EXISTS classroom_project_student (
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    group_info_id BIGINT NOT NULL,
    PRIMARY KEY (project_id, user_id),
    KEY idx_classroom_project_student_user (user_id, project_id),
    KEY idx_classroom_project_student_group (project_id, group_info_id),
    CONSTRAINT fk_classroom_project_student_project FOREIGN KEY (project_id)
        REFERENCES classroom_project (project_id) ON DELETE CASCADE,
    CONSTRAINT fk_classroom_project_student_user FOREIGN KEY (user_id)
        REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_classroom_project_student_group FOREIGN KEY (project_id, group_info_id)
        REFERENCES project_group (project_id, group_info_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课堂项目发布时锁定的学生及作品组';

-- 隐藏深链接用于普通账号打开已经分配给自己的评分任务。
INSERT INTO sys_menu (parent_id, menu_code, menu_type, title, path, route_name, icon, hidden,
                      component_code, sort_num, is_enabled, is_deleted)
SELECT 0, 'classroom-peer-scoring', 'menu', '课堂评分任务', '/normal/peer-scoring/:projectId',
       'classroomPeerScoring', '', 1, 'normal-project-scoring', 3, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_code = 'classroom-peer-scoring');

INSERT IGNORE INTO sys_role_menu (role_code, menu_code) VALUES ('normal', 'classroom-peer-scoring');

-- 课堂教师沿用评分工作台，评分接口仍校验每个项目的评分分配。
INSERT IGNORE INTO sys_role_menu (role_code, menu_code)
SELECT 'admin', menu_code FROM sys_menu WHERE menu_code IN ('scoring-list', 'scoring-project');
-- END V12__classroom_projects.sql
