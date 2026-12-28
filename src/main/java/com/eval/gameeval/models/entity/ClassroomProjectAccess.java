package com.eval.gameeval.models.entity;

import java.util.Objects;

public record ClassroomProjectAccess(Long teacherId, String scoringMode) {
    public boolean canManage(Long userId, String role) {
        return "super_admin".equals(role) || ("admin".equals(role) && Objects.equals(teacherId, userId));
    }
}
