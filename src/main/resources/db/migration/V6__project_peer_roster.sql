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
