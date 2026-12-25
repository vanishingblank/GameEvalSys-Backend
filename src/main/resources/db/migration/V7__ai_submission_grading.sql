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
