package com.eval.gameeval.service;

import com.eval.gameeval.models.DTO.Classroom.ClassroomRosterRequest;
import com.eval.gameeval.models.VO.ClassroomVO;

import java.util.List;
import java.util.Set;

public interface ClassroomService {
    List<ClassroomVO> list(Long currentUserId);

    ClassroomVO get(Long currentUserId, Long classroomId);

    ClassroomVO create(Long currentUserId, ClassroomRosterRequest request);

    ClassroomVO update(Long currentUserId, Long classroomId, ClassroomRosterRequest request);

    /** 从已核权的班级取学生快照，必须由项目发布事务调用。 */
    Set<Long> resolvePublicationStudentIds(Long currentUserId, List<Long> classroomIds);
}
