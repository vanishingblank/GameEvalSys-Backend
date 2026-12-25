package com.eval.gameeval.service.submission;

import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.models.entity.ScoringIndicator;
import com.eval.gameeval.models.entity.ScoringIndicatorCategory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class SubmissionRubricLoader {
    private final ScoringIndicatorCategoryMapper categories;
    private final ScoringIndicatorMapper indicators;

    public Optional<SubmissionRubric> load(Long standardId) {
        if (standardId == null) return Optional.empty();
        List<ScoringIndicatorCategory> categoryRows = categories.selectByStandardId(standardId);
        Map<Long, String> categoryNames = new LinkedHashMap<>();
        for (ScoringIndicatorCategory row : categoryRows) {
            categoryNames.put(row.getId(), row.getName() == null ? "" : row.getName());
        }
        List<ScoringIndicator> rows = indicators.selectByStandardId(standardId);
        if (rows.isEmpty()) return Optional.empty();
        List<SubmissionRubric.Item> items = new ArrayList<>();
        BigDecimal max = BigDecimal.ZERO;
        for (ScoringIndicator row : rows) {
            if (row.getMinScore() == null || row.getMaxScore() == null
                    || row.getMaxScore() < row.getMinScore() || row.getMaxScore() < 0) {
                return Optional.empty();
            }
            BigDecimal itemMax = BigDecimal.valueOf(row.getMaxScore());
            max = max.add(itemMax);
            items.add(new SubmissionRubric.Item(row.getId(),
                    categoryNames.getOrDefault(row.getCategoryId(), ""),
                    row.getName() == null ? "" : row.getName(),
                    row.getDescription() == null ? "" : row.getDescription(),
                    BigDecimal.valueOf(row.getMinScore()), itemMax,
                    row.getRubricLevels() == null ? List.of() : row.getRubricLevels()));
        }
        if (items.isEmpty() || max.signum() <= 0) return Optional.empty();
        return Optional.of(new SubmissionRubric(List.copyOf(items), max));
    }
}
