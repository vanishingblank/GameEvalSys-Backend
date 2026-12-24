package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Score;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.util.stream.Collectors.groupingBy;

/** A project-wide population of totals, or of scores for exactly one indicator. */
record ReportStatistics(Summary project, Map<Long, Summary> groups) {
    private record Value(Score score, BigDecimal normalized) {}

    record Summary(int count, List<Score> valid, BigDecimal raw, BigDecimal normalized, BigDecimal processed) {
        int size() {
            return valid.size();
        }
    }

    static ReportStatistics compute(List<Score> scores) {
        BigDecimal population = mean(scores.stream().map(Score::raw).toList());
        Map<Long, BigDecimal> centers = new HashMap<>();
        scores.stream().collect(groupingBy(Score::scorer)).forEach((scorer, rows) -> {
            if (rows.size() >= 2) centers.put(scorer, mean(rows.stream().map(Score::raw).toList()));
        });
        List<Value> values = scores.stream().map(score -> {
            BigDecimal center = centers.get(score.scorer());
            BigDecimal shifted = center == null ? score.raw() : score.raw().subtract(center).add(population);
            return new Value(score, shifted.setScale(2, RoundingMode.HALF_UP));
        }).toList();
        Map<Long, Summary> groups = new HashMap<>();
        values.stream().collect(groupingBy(v -> v.score().group()))
                .forEach((id, rows) -> groups.put(id, summarize(rows)));
        return new ReportStatistics(summarize(values), groups);
    }

    private static Summary summarize(List<Value> rows) {
        List<Value> valid = rows.stream().filter(v -> !v.score().abnormal()).toList();
        BigDecimal normalized = mean(rows.stream().map(Value::normalized).toList());
        BigDecimal processed = valid.isEmpty() ? normalized : mean(valid.stream().map(Value::normalized).toList());
        return new Summary(rows.size(), valid.stream().map(Value::score).toList(),
                mean(rows.stream().map(v -> v.score().raw()).toList()), normalized, processed);
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(values.size()), 6, RoundingMode.HALF_UP);
    }
}
