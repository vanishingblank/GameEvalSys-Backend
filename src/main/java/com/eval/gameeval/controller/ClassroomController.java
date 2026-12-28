package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Classroom.ClassroomRosterRequest;
import com.eval.gameeval.models.VO.ClassroomVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.ClassroomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "classrooms", description = "教师班级与学生名单")
@RestController
@RequestMapping("/classrooms")
public class ClassroomController {
    private final CurrentUserContext currentUser;
    private final ClassroomService classrooms;

    public ClassroomController(CurrentUserContext currentUser, ClassroomService classrooms) {
        this.currentUser = currentUser;
        this.classrooms = classrooms;
    }

    @GetMapping
    @Operation(operationId = "listClassrooms")
    public ResponseVO<List<ClassroomVO>> list() {
        return ResponseVO.success("查询成功", classrooms.list(currentUser.getCurrentUserId()));
    }

    @GetMapping("/{classroomId}")
    @Operation(operationId = "getClassroom")
    public ResponseVO<ClassroomVO> get(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$")) @PathVariable Long classroomId) {
        return ResponseVO.success("查询成功", classrooms.get(currentUser.getCurrentUserId(), classroomId));
    }

    @PostMapping
    @Operation(operationId = "createClassroom")
    public ResponseVO<ClassroomVO> create(@Valid @RequestBody ClassroomRosterRequest request) {
        return ResponseVO.success("班级已添加", classrooms.create(currentUser.getCurrentUserId(), request));
    }

    @PutMapping("/{classroomId}")
    @Operation(operationId = "updateClassroom")
    public ResponseVO<ClassroomVO> update(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$")) @PathVariable Long classroomId,
            @Valid @RequestBody ClassroomRosterRequest request) {
        return ResponseVO.success("班级已更新", classrooms.update(currentUser.getCurrentUserId(), classroomId, request));
    }
}
