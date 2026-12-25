package com.eval.gameeval.service.submission;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;

import java.math.BigDecimal;
import java.util.List;

public record SubmissionRubric(List<Item> items, BigDecimal maxScore) {
    public record Item(Long id, String category, String name, String description,
                       BigDecimal minScore, BigDecimal maxScore, List<RubricLevel> levels) {}
}
