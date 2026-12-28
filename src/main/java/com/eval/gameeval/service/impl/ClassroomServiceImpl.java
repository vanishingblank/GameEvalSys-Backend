package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ClassroomMapper;
import com.eval.gameeval.mapper.ClassroomMapper.MatchedStudent;
import com.eval.gameeval.mapper.ClassroomMapper.RosterMember;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Classroom.ClassroomRosterRequest;
import com.eval.gameeval.models.VO.ClassroomVO;
import com.eval.gameeval.models.entity.Classroom;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.service.ClassroomService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ClassroomServiceImpl implements ClassroomService {
    private final ClassroomMapper classroomMapper;
    private final UserMapper userMapper;

    public ClassroomServiceImpl(ClassroomMapper classroomMapper, UserMapper userMapper) {
        this.classroomMapper = classroomMapper;
        this.userMapper = userMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClassroomVO> list(Long currentUserId) {
        User teacher = requireTeacher(currentUserId);
        List<Classroom> rooms = classroomMapper.selectVisible(currentUserId, isSuperAdmin(teacher), null, false);
        if (rooms.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rooms.stream().map(Classroom::getId).toList();
        var membersByRoom = classroomMapper.selectMembers(ids, false).stream()
                .collect(Collectors.groupingBy(RosterMember::classroomId));
        return rooms.stream()
                .map(room -> toView(room, membersByRoom.getOrDefault(room.getId(), List.of())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ClassroomVO get(Long currentUserId, Long classroomId) {
        User teacher = requireTeacher(currentUserId);
        requirePositiveClassroomId(classroomId);
        Classroom room = classroomMapper.selectVisible(currentUserId, isSuperAdmin(teacher), List.of(classroomId), false)
                .stream().findFirst().orElseThrow(() -> BusinessException.notFound("班级不存在"));
        return loadView(room);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ClassroomVO create(Long currentUserId, ClassroomRosterRequest request) {
        requireTeacher(currentUserId);
        List<Long> students = matchStudents(request.usernames());
        Classroom room = new Classroom().setOwnerId(currentUserId).setName(request.name().strip());
        classroomMapper.insertClassroom(room);
        insertMembers(room.getId(), students);
        return loadView(room);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ClassroomVO update(Long currentUserId, Long classroomId, ClassroomRosterRequest request) {
        User teacher = requireTeacher(currentUserId);
        requirePositiveClassroomId(classroomId);
        Classroom room = classroomMapper.lockVisibleForUpdate(classroomId, currentUserId, isSuperAdmin(teacher));
        if (room == null) {
            throw BusinessException.notFound("班级不存在");
        }

        List<Long> students = matchStudents(request.usernames());
        room.setName(request.name().strip());
        classroomMapper.rename(classroomId, room.getName());
        classroomMapper.deleteMembers(classroomId);
        insertMembers(classroomId, students);
        return loadView(room);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<Long> resolvePublicationStudentIds(Long currentUserId, List<Long> classroomIds) {
        User teacher = requireTeacher(currentUserId);
        if (classroomIds == null || classroomIds.isEmpty()) {
            throw BusinessException.badRequest("请选择参与项目的班级");
        }

        Set<Long> distinct = new LinkedHashSet<>();
        for (Long classroomId : classroomIds) {
            requirePositiveClassroomId(classroomId);
            if (!distinct.add(classroomId)) {
                throw BusinessException.badRequest("班级不能重复选择");
            }
        }

        // 发布持班级共享锁，名单修改持同一班级排他锁。
        if (classroomMapper.selectVisible(currentUserId, isSuperAdmin(teacher), distinct, true).size() != distinct.size()) {
            throw BusinessException.forbidden("部分班级不可用于本次项目");
        }
        List<RosterMember> roster = classroomMapper.selectMembers(distinct, true);
        if (roster.isEmpty()) {
            throw BusinessException.badRequest("所选班级没有学生");
        }
        if (roster.stream().anyMatch(member -> !member.available())) {
            throw BusinessException.badRequest("所选班级包含不可用学生，请先更新班级名单");
        }
        return roster.stream().map(RosterMember::userId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private User requireTeacher(Long currentUserId) {
        if (currentUserId == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        User actor = userMapper.selectById(currentUserId);
        if (actor == null || !Boolean.TRUE.equals(actor.getIsEnabled())) {
            throw BusinessException.unauthorized("当前账号不可用");
        }
        if (!isSuperAdmin(actor) && !"admin".equals(actor.getRole())) {
            throw BusinessException.forbidden("没有班级管理权限");
        }
        return actor;
    }

    private static boolean isSuperAdmin(User teacher) {
        return "super_admin".equals(teacher.getRole());
    }

    private static void requirePositiveClassroomId(Long id) {
        if (id == null || id <= 0) {
            throw BusinessException.badRequest("班级 ID 无效");
        }
    }

    private List<Long> matchStudents(List<String> usernames) {
        if (usernames.isEmpty()) {
            return List.of();
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String username : usernames) {
            if (!distinct.add(username)) {
                throw BusinessException.badRequest("名单中有重复账号");
            }
        }
        var matched = classroomMapper.lockEnabledStudentsByUsernames(distinct).stream()
                .collect(Collectors.toMap(MatchedStudent::username, Function.identity()));
        // 数据库排序规则可折叠大小写，导入仍按完整账号的实际拼写核对。
        if (!matched.keySet().containsAll(distinct)) {
            throw BusinessException.badRequest("名单包含无法匹配的学生账号，请核对拼写和账号状态");
        }
        return distinct.stream().map(username -> matched.get(username).id()).toList();
    }

    private void insertMembers(Long classroomId, List<Long> studentIds) {
        if (!studentIds.isEmpty()) {
            classroomMapper.insertMembers(classroomId, studentIds);
        }
    }

    private ClassroomVO loadView(Classroom room) {
        return toView(room, classroomMapper.selectMembers(List.of(room.getId()), false));
    }

    private ClassroomVO toView(Classroom room, List<RosterMember> roster) {
        List<ClassroomVO.Member> members = roster.stream()
                .map(member -> new ClassroomVO.Member(Long.toString(member.userId()), member.username(),
                        member.name(), member.available()))
                .toList();
        return new ClassroomVO(room.getId().toString(), room.getName(), members);
    }
}
