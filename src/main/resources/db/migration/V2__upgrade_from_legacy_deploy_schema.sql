-- ============================================================================
-- GameEvalSys 增量迁移 V2：旧版部署 Schema → 当前权威 Schema（幂等）
-- ============================================================================
-- 适用对象：
--   * 旧版 deploy/shared/mariadb/01-schema.sql（2026-06 前后的 HEAD）创建的库：
--     缺 project 的提交/恶意规则配置列、scoring_record.is_malicious 与
--     idx_project_user_malicious、submission_record/submission_score 表、项目状态事件。
--   * 已执行部分历史 devDataTransfer 脚本的库。
--   * 已经是最新结构的库（如 sql.sql 初始化的库）：本迁移为无操作。
--
-- 不适用对象：
--   * 2026-04-21 软删除改造之前的历史库（testSql.sql 时代：缺 is_deleted、project
--     起止时间为 DATE、缺 scoring_indicator_category 等）。这类库请先从备份恢复，
--     或按 src/main/resources/db/devDataTransfer/README.md 记录的历史顺序手工升级到
--     2026-04 之后的结构，再交由 Flyway 执行本迁移。
--
-- 幂等与安全：
--   * 全部 DDL 使用 IF NOT EXISTS；只新增列/索引/表/事件，不删除、不修改既有数据与对象。
--   * 列新增顺序（AFTER ...）与 V1__baseline_schema.sql 对齐，升级完成后结构与
--     全新安装一致。
--   * 事件使用 CREATE EVENT IF NOT EXISTS：已有事件（含自定义调度）不会被覆盖。
--   * 依赖 MariaDB 10.1+ 的 ADD COLUMN/INDEX IF NOT EXISTS 语法（部署基线为 MariaDB 11.4）。
-- ============================================================================

SET NAMES utf8mb4;

-- 幂等的 IF NOT EXISTS 语句在对象已存在时会产生 1060/1050/1537 等 Note 级提示；
-- 关闭 Note 输出，避免被 Flyway/客户端误读为 WARNING（仅影响当前会话，真实错误仍会报错）。
-- MariaDB 11.4+ 使用 note_verbosity（sql_notes 在 11.4 已弃用）；更早版本回退到 sql_notes。
SET @mig_note_verbosity = (SELECT VARIABLE_VALUE FROM information_schema.GLOBAL_VARIABLES WHERE VARIABLE_NAME = 'note_verbosity');
SET @mig_note_sql = IF(@mig_note_verbosity IS NOT NULL, 'SET SESSION note_verbosity = 0', 'SET SESSION sql_notes = 0');
PREPARE mig_note_stmt FROM @mig_note_sql;
EXECUTE mig_note_stmt;
DEALLOCATE PREPARE mig_note_stmt;

-- 1) project：作业提交 + AI 评分 + 恶意打分判定规则配置列（顺序与 V1 一致）
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `allow_submission` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否开启作业提交：1-是 0-否' AFTER `is_enabled`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_start_date` datetime DEFAULT NULL COMMENT '作业提交开始时间，为空时跟随项目开始时间' AFTER `allow_submission`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_end_date` datetime DEFAULT NULL COMMENT '作业提交截止时间，为空时跟随项目结束时间' AFTER `submission_start_date`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_file_types` varchar(255) NOT NULL DEFAULT 'zip,rar,7z' COMMENT '允许提交的项目文件类型，逗号分隔' AFTER `submission_end_date`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_ppt_types` varchar(255) NOT NULL DEFAULT 'ppt,pptx,pdf' COMMENT '允许提交的答辩材料文件类型，逗号分隔' AFTER `submission_file_types`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_max_size` bigint NOT NULL DEFAULT 524288000 COMMENT '项目文件最大大小，单位字节' AFTER `submission_ppt_types`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_ppt_max_size` bigint NOT NULL DEFAULT 104857600 COMMENT '答辩材料最大大小，单位字节' AFTER `submission_max_size`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `submission_required` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否要求学生必须提交：1-是 0-否' AFTER `submission_ppt_max_size`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `enable_ai_scoring` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否启用 AI 自动评分：1-是 0-否' AFTER `submission_required`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `enable_resubmit` tinyint(1) NOT NULL DEFAULT 1 COMMENT '截止前是否允许覆盖提交：1-是 0-否' AFTER `enable_ai_scoring`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `malicious_rule_type` varchar(20) NOT NULL DEFAULT 'AUTO' COMMENT '恶意打分判定规则：AUTO/THRESHOLD' AFTER `standard_id`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `malicious_score_lower` decimal(10,2) DEFAULT NULL COMMENT '恶意阈值下限（THRESHOLD模式）' AFTER `malicious_rule_type`;
ALTER TABLE `project`
    ADD COLUMN IF NOT EXISTS `malicious_score_upper` decimal(10,2) DEFAULT NULL COMMENT '恶意阈值上限（THRESHOLD模式）' AFTER `malicious_score_lower`;

-- 2) scoring_record：恶意打分标记与筛选索引
ALTER TABLE `scoring_record`
    ADD COLUMN IF NOT EXISTS `is_malicious` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否恶意打分：0-否 1-是' AFTER `total_score`;
ALTER TABLE `scoring_record`
    ADD INDEX IF NOT EXISTS `idx_project_user_malicious` (`project_id`, `user_id`, `is_malicious`);

-- 3) 学生作业提交与评分表（定义与 V1 完全一致）
-- ==========================================
-- 学生作业提交记录表
-- ==========================================
CREATE TABLE IF NOT EXISTS `submission_record` (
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
CREATE TABLE IF NOT EXISTS `submission_score` (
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

-- 4) 项目状态自动更新事件（不覆盖已有事件；服务器需开启 event_scheduler）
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
