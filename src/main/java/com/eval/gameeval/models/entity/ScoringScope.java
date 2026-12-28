package com.eval.gameeval.models.entity;

/**
 * 当前用户在单个项目的评分范围，仅在服务内部使用。
 * 互评项目中只有有效名单成员可评分，仅评审的 ownGroupId 为空。
 */
public record ScoringScope(Long projectId, boolean assigned, boolean peer, boolean eligible, Long ownGroupId,
                           boolean classroom) {
    public boolean allows(Long groupId) {
        return eligible && groupId != null && !groupId.equals(ownGroupId);
    }
}
