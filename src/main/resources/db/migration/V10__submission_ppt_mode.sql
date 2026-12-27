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
