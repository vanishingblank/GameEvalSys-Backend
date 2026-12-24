package com.eval.gameeval.models.DTO.Scoring;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record AiRubricDraft(
        @Schema(minLength = 1, maxLength = 30) String name,
        List<Category> categories
) {
    public record Category(
            @Schema(minLength = 1, maxLength = 50) String name,
            @Schema(maxLength = 200) String description,
            List<Indicator> indicators
    ) {}

    public record Indicator(
            @Schema(minLength = 1, maxLength = 50) String name,
            @Schema(maxLength = 200) String description,
            @Schema(minimum = "0", maximum = "99") int minScore,
            @Schema(minimum = "1", maximum = "100") int maxScore,
            @Schema(description = "开启分档时为 2–5 个连续档位，关闭时为空数组") List<RubricLevel> rubricLevels
    ) {}

    public record GenerateRequest(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 20, maxLength = 2000) String brief,
            @Schema(minimum = "1", maximum = "100", defaultValue = "100") int totalScore,
            @Schema(defaultValue = "true") boolean includeRubricLevels
    ) {}

    public record ReviseRequest(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AiRubricDraft draft,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 2, maxLength = 300) String instruction,
            @Schema(minimum = "1", maximum = "100", defaultValue = "100") int totalScore,
            @Schema(defaultValue = "true") boolean includeRubricLevels
    ) {}

    public record Result(
            @Schema(example = "9007199254740993") String generationId,
            AiRubricDraft draft,
            Validation validation
    ) {}

    public record Validation(int totalMaxScore, int indicatorCount, boolean rubricLevelsValid, List<String> warnings) {}
}
