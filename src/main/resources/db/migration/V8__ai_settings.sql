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
