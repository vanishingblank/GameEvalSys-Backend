package com.eval.gameeval.service.submission;

import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.models.entity.ScoringIndicator;
import com.eval.gameeval.models.entity.ScoringIndicatorCategory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
        Map<Long, Integer> categoryOrder = new HashMap<>();
        for (int index = 0; index < categoryRows.size(); index++) {
            categoryOrder.put(categoryRows.get(index).getId(), index);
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
            Integer index = categoryOrder.get(row.getCategoryId());
            ScoringIndicatorCategory category = index == null ? null : categoryRows.get(index);
            items.add(new SubmissionRubric.Item(row.getId(),
                    category == null || category.getName() == null ? "" : category.getName(),
                    row.getName() == null ? "" : row.getName(),
                    row.getDescription() == null ? "" : row.getDescription(),
                    BigDecimal.valueOf(row.getMinScore()), itemMax,
                    row.getRubricLevels() == null ? List.of() : row.getRubricLevels(),
                    category == null ? null : category.getId(),
                    category == null || category.getDescription() == null ? "" : category.getDescription()));
        }
        if (items.isEmpty() || max.signum() <= 0) return Optional.empty();
        // 分类和指标分别按 sort、id 查询。稳定排序保留各分类内的原指标顺序。
        items.sort(Comparator.comparingInt(item -> categoryOrder.getOrDefault(item.categoryId(), Integer.MAX_VALUE)));
        return Optional.of(new SubmissionRubric(List.copyOf(items), max));
    }
}
