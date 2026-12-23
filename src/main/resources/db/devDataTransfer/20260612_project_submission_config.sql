ALTER TABLE `project`
ADD COLUMN `allow_submission` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否开启作业提交：1-是 0-否',
ADD COLUMN `submission_start_date` datetime DEFAULT NULL COMMENT '作业提交开始时间，为空时跟随项目开始时间',
ADD COLUMN `submission_end_date` datetime DEFAULT NULL COMMENT '作业提交截止时间，为空时跟随项目结束时间',
ADD COLUMN `submission_file_types` varchar(255) NOT NULL DEFAULT 'zip,rar,7z' COMMENT '允许提交的项目文件类型，逗号分隔',
ADD COLUMN `submission_ppt_types` varchar(255) NOT NULL DEFAULT 'ppt,pptx,pdf' COMMENT '允许提交的答辩材料文件类型，逗号分隔',
ADD COLUMN `submission_max_size` bigint NOT NULL DEFAULT 524288000 COMMENT '项目文件最大大小，单位字节',
ADD COLUMN `submission_ppt_max_size` bigint NOT NULL DEFAULT 104857600 COMMENT '答辩材料最大大小，单位字节',
ADD COLUMN `submission_required` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否要求学生必须提交：1-是 0-否',
ADD COLUMN `enable_ai_scoring` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否启用 AI 自动评分：1-是 0-否',
ADD COLUMN `enable_resubmit` tinyint(1) NOT NULL DEFAULT 1 COMMENT '截止前是否允许覆盖提交：1-是 0-否';
