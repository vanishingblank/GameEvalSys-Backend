package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Project.PeerRosterRequest;
import com.eval.gameeval.models.VO.PeerRosterVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.service.PeerRosterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "projects")
@Validated
@RestController
@RequestMapping("/projects/{projectId}/peer-roster")
@RequiredArgsConstructor
public class PeerRosterController {
    private static final String ID = "[1-9][0-9]{0,18}";
    private static final String MAX_ID = "9223372036854775807";
    private final PeerRosterService roster;

    @Operation(summary = "管理员查看项目互评名单，未启用时版本为 0")
    @GetMapping
    public ResponseVO<PeerRosterVO> getPeerRoster(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId) {
        return ResponseVO.success(roster.get(Long.valueOf(projectId)));
    }

    @Operation(summary = "首次评分前按版本保存完整名单并启用互评，版本冲突需重新读取")
    @PutMapping
    public ResponseVO<PeerRosterVO> savePeerRoster(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @Valid @RequestBody PeerRosterRequest request) {
        return ResponseVO.success(roster.save(Long.valueOf(projectId), request));
    }
}
