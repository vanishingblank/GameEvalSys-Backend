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
