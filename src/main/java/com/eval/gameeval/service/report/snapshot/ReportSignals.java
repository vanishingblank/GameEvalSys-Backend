package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Score;
import com.eval.gameeval.service.report.snapshot.ReportStatistics.Summary;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ReportSignals {
    private ReportSignals() {}

    static Map<Long, Integer> ranks(Map<Long, BigDecimal> eligible) {
        Map<Long, Integer> result = new HashMap<>();
        BigDecimal last = null;
        int rank = 0;
        int position = 0;
        var ordered = eligible.entrySet().stream()
                .map(e -> Map.entry(e.getKey(), e.getValue().setScale(2, RoundingMode.HALF_UP)))
                .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder())).toList();
        for (var entry : ordered) {
            position++;
            if (!entry.getValue().equals(last)) rank = position;
            result.put(entry.getKey(), rank);
            last = entry.getValue();
        }
        return result;
    }

    static List<String> indicator(String code, BigDecimal full, ReportStatistics stats,
                                  Map<Long, String> groups, Map<Long, String> scorers,
                                  ReportThresholds.Values thresholds) {
        List<String> clues = new ArrayList<>();
        if (full.signum() <= 0) return clues;
        long populated = stats.groups().values().stream().filter(g -> g.size() > 0).count();
        Map<Long, Gap> gaps = new TreeMap<>();
        for (var entry : groups.entrySet()) {
            Summary group = stats.groups().get(entry.getKey());
            if (group == null || group.size() < thresholds.minValid()) continue;
            String subject = "小组" + entry.getValue() + "指标" + code;
            BigDecimal diff = stats.project().processed().subtract(group.processed());
            if (populated >= thresholds.minPopulatedGroups()
                    && diff.movePointRight(2).compareTo(full.multiply(thresholds.belowPoints())) >= 0) {
                clues.add(subject + "得分率低于项目同指标" + percent(diff, full) + "个百分点，有效样本" + group.size() + "条。");
            }
            List<BigDecimal> raw = group.valid().stream().map(Score::raw).sorted().toList();
            BigDecimal spread = raw.get(raw.size() - 1).subtract(raw.get(0));
            BigDecimal threshold = thresholds.spreadMin().max(full.multiply(thresholds.spreadPercent()).movePointLeft(2));
            if (spread.compareTo(threshold) >= 0) {
                clues.add(subject + "有" + group.size() + "位有效评委，原始分极差" + points(spread) + "分，复核阈值"
                        + points(threshold) + "分。");
            }
            BigDecimal sum = raw.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            for (Score score : group.valid()) {
                gaps.computeIfAbsent(score.scorer(), ignored -> new Gap()).add(score.raw(), sum, group.size());
            }
        }
        gaps.forEach((id, gap) -> gap.appendIfEligible(code, full, scorers.get(id), clues, thresholds));
        return clues;
    }

    /** One scorer and one indicator only. Keep exact signed sums per peer count until the threshold test. */
    private static final class Gap {
        private int groups;
        private int positive;
        private int negative;
        private final Map<Integer, BigDecimal> sums = new HashMap<>();

        void add(BigDecimal own, BigDecimal groupSum, int size) {
            // own - (groupSum - own)/(size - 1) = (own × size - groupSum)/(size - 1).
            BigDecimal numerator = own.multiply(BigDecimal.valueOf(size)).subtract(groupSum);
            sums.merge(size - 1, numerator, BigDecimal::add);
            groups++;
            if (numerator.signum() > 0) positive++;
            if (numerator.signum() < 0) negative++;
        }

        void appendIfEligible(String code, BigDecimal full, String scorer, List<String> clues,
                              ReportThresholds.Values thresholds) {
            int directed = Math.max(positive, negative);
            if (groups < thresholds.minGapGroups()
                    || (long) directed * thresholds.directionDenominator() < (long) groups * thresholds.directionNumerator()) return;
            BigDecimal numerator = BigDecimal.ZERO;
            BigDecimal denominator = BigDecimal.ONE;
            for (var sum : sums.entrySet()) {
                BigDecimal peers = BigDecimal.valueOf(sum.getKey());
                numerator = numerator.multiply(peers).add(denominator.multiply(sum.getValue()));
                denominator = denominator.multiply(peers);
            }
            denominator = denominator.multiply(BigDecimal.valueOf(groups));
            BigDecimal cutoff = full.multiply(thresholds.gapPercent()).movePointLeft(2);
            if (numerator.abs().compareTo(cutoff.multiply(denominator)) < 0) return;
            String direction = positive > negative ? "正差" : "负差";
            clues.add("评委" + scorer + "在指标" + code + "的原始分减去同组其他评委有效原始均分，" + direction + "组数"
                    + directed + "/" + groups + "，有符号均差" + numerator.divide(denominator, 2, RoundingMode.HALF_UP)
                    .toPlainString() + "分，仅供复核。");
        }
    }

    static String points(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static String percent(BigDecimal value, BigDecimal full) {
        return value.movePointRight(2).divide(full, 1, RoundingMode.HALF_UP).toPlainString();
    }
}
