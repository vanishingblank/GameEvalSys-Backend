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
