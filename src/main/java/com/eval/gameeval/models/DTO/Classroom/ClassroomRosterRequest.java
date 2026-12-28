package com.eval.gameeval.models.DTO.Classroom;

import com.eval.gameeval.models.DTO.Project.PeerRosterRequest.StrictString;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public record ClassroomRosterRequest(
        @NotBlank(message = "班级名称不能为空")
        @Size(max = 100, message = "班级名称不能超过100个字符")
        String name,

        @NotNull(message = "请提供班级名单")
        @JsonDeserialize(contentUsing = StrictString.class)
        List<@NotBlank(message = "名单包含空账号")
             @Pattern(regexp = "[^\\r\\n]+", message = "单个账号不能包含换行")
             @Size(max = 50, message = "账号不能超过50个字符") String> usernames
) {}
