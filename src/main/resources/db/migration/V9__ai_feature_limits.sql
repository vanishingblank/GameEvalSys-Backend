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
