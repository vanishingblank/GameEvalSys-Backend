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
