package com.eval.gameeval.models.DTO.Submission;

import com.eval.gameeval.models.DTO.StrictString;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record SubmissionAiRetryRequest(
        @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") @DecimalMax("9223372036854775807")
        @JsonDeserialize(using = StrictString.class) String runId) {}
