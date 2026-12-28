package com.eval.gameeval.models.DTO.Project;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest.StrictString;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record ClassroomProjectRequest(
        @NotNull @Pattern(regexp = "[A-Za-z0-9._-]{8,64}") @JsonDeserialize(using = StrictString.class)
        @Schema(description = "教师本次发布的唯一编号；复用同一编号时返回该教师的首次发布结果", minLength = 8, maxLength = 64)
        String publicationKey,
        @NotNull @Valid Settings project,
        @NotEmpty @Size(max = 20) @JsonDeserialize(contentUsing = StrictString.class)
        List<@NotNull @Pattern(regexp = ID) @DecimalMax(LONG_MAX) String> classroomIds,
        @NotEmpty @Size(max = 100) List<@NotNull @Valid Team> teams,
        @NotNull Mode scoringMode,
        @Size(max = 30) @JsonDeserialize(contentUsing = StrictString.class)
        List<@NotBlank @Size(max = 100) String> guestUsernames
) {
    private static final String ID = "[1-9][0-9]{0,18}";
    private static final String LONG_MAX = "9223372036854775807";

    public enum Mode {
        TEACHER, PEER, BOTH;

        public boolean includesPeerScoring() {
            return this != TEACHER;
        }
    }

    public record Team(
            @NotBlank @Size(max = 100) String name,
            @NotEmpty @Size(max = 1000) @JsonDeserialize(contentUsing = StrictString.class)
            List<@NotNull @Pattern(regexp = ID) @DecimalMax(LONG_MAX) String> memberIds
    ) {}

    /** 与旧创建入口共用项目参数与提交配置，参与名单通过独立字段提交。 */
    @Data
    public static class Settings {
        @NotBlank @Size(max = 200)
        private String name;
        @Size(max = 1000)
        private String description;
        @NotNull @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
        private LocalDateTime startDate;
        @NotNull @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
        private LocalDateTime endDate;
        private Boolean isEnabled = true;
        @NotNull @Pattern(regexp = ID) @DecimalMax(LONG_MAX) @JsonDeserialize(using = StrictString.class)
        private String standardId;
        @Pattern(regexp = "AUTO|THRESHOLD")
        private String maliciousRuleType = "AUTO";
        private BigDecimal maliciousScoreLower;
        private BigDecimal maliciousScoreUpper;
        private Boolean allowSubmission = false;
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
        private LocalDateTime submissionStartDate;
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
        private LocalDateTime submissionEndDate;
        @Size(max = 255)
        private String submissionFileTypes = "zip,rar,7z";
        @Size(max = 255)
        private String submissionPptTypes = "ppt,pptx,pdf";
        @JsonSetter(nulls = Nulls.FAIL) @Pattern(regexp = "REQUIRED|OPTIONAL|DISABLED")
        private String submissionPptMode = "REQUIRED";
        @Min(1)
        private Long submissionMaxSize = 524288000L;
        @Min(1)
        private Long submissionPptMaxSize = 104857600L;
        private Boolean submissionRequired = false;
        private Boolean enableAiScoring = false;
        private Boolean enableResubmit = true;

        public ProjectCreateDTO toProjectSettings() {
            var dto = new ProjectCreateDTO();
            BeanUtils.copyProperties(this, dto, "standardId");
            return dto.setStandardId(Long.valueOf(standardId));
        }
    }
}
