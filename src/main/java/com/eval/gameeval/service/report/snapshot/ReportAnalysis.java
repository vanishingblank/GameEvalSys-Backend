package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Indicator;
import com.eval.gameeval.service.report.snapshot.ReportData.Score;
import com.eval.gameeval.service.report.snapshot.ReportStatistics.Summary;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.eval.gameeval.service.report.snapshot.ReportSignals.percent;
import static com.eval.gameeval.service.report.snapshot.ReportSignals.points;

/** Sentences are assembled from scoped codes, calculated values and fixed templates only. */
final class ReportAnalysis {
    private final List<String> facts = new ArrayList<>();
    private final List<String> clues = new ArrayList<>();
    private final List<String> limitations = new ArrayList<>();
    private final Map<String, String> aliases = new LinkedHashMap<>();
    private final ReportThresholds.Values thresholds;
    private final Map<Long, String> groups;
    private final Map<Long, String> scorers;
    private final Map<Long, String> indicators;

    private ReportAnalysis(ReportData data, ReportThresholds.Values thresholds) {
        this.thresholds = thresholds;
        groups = codes("G", data.groups());
        indicators = codes("I", data.indicators().stream().map(Indicator::id).toList());
        scorers = codes("R", data.totals().stream().map(Score::scorer).distinct().sorted().toList());
    }

    private Map<Long, String> codes(String prefix, List<Long> ids) {
        Map<Long, String> codes = new LinkedHashMap<>();
        for (long id : ids) {
            String code = prefix + (codes.size() + 1);
            codes.put(id, code);
            aliases.put(code, Long.toString(id));
        }
        return codes;
    }

    static ReportSnapshot compute(ReportData data, String asOf, String hash, String rule,
                                  ReportThresholds.Values thresholds) {
        return new ReportAnalysis(data, thresholds).render(data, asOf, hash, rule);
    }

    private ReportSnapshot render(ReportData data, String asOf, String hash, String rule) {
        limitations.add("按当前标准核对。历史评分未记录标准版本，无法证明历次评分采用相同标准。");
        limitations.add("按评委和全体均分标准化后再剔除异常记录，评委不足2条时使用原分。标准化得分率可能超过100%，不截断。");
        List<String> descriptions = thresholds.descriptions();
        limitations.add("复核阈值版本 " + thresholds.version() + "。" + descriptions.get(0));
        limitations.addAll(descriptions.subList(1, descriptions.size()));
        ReportDetails details = new ReportDetails(data);
        if (!details.comparable()) limitations.add(details.limitation());

        ReportStatistics totals = ReportStatistics.compute(data.totals());
        Summary project = totals.project();
        int abnormal = project.count() - project.size();
        String ratio = percent(BigDecimal.valueOf(abnormal), BigDecimal.valueOf(project.count())) + "%";
        facts.add(line("项目总分", project, null) + "，异常占比" + ratio + "。");
        if (abnormal >= thresholds.minAbnormalCount()) {
            clues.add("异常主记录" + abnormal + "/" + project.count() + "，占比" + ratio + "，建议复核。");
        }
        Map<Long, BigDecimal> eligible = new HashMap<>();
        if (details.comparable()) {
            totals.groups().forEach((id, group) -> {
                if (group.size() >= thresholds.minValid()) eligible.put(id, group.processed());
            });
        }
        Map<Long, Integer> ranks = ReportSignals.ranks(eligible);
        // Stable order retains ascending group ID for ties and for groups without a rank.
        var order = Comparator.comparingInt((Long id) -> ranks.getOrDefault(id, Integer.MAX_VALUE));
        groups.keySet().stream().sorted(order).forEach(id -> {
            String rank = ranks.containsKey(id) ? "第" + ranks.get(id) + "名" : "不排名";
            facts.add(line("小组" + groups.get(id) + "总分", totals.groups().get(id), null) + "，" + rank + "。");
        });
        for (Indicator indicator : data.indicators()) {
            indicator(indicator, details.comparableRows(indicator.id()));
        }
        if (clues.isEmpty()) clues.add("按当前阈值未产生需复核线索");
        return new ReportSnapshot(asOf, hash, project.count(), project.size(), abnormal, facts, clues, limitations,
                aliases, rule, "report-d2-v1", thresholds.version(), "report-text-v1");
    }

    private void indicator(Indicator indicator, List<Score> scores) {
        String code = indicators.get(indicator.id());
        if (scores.isEmpty()) {
            limitations.add("指标" + code + "的明细未通过当前标准核对，均分—，不参与比较。");
            return;
        }
        ReportStatistics stats = ReportStatistics.compute(scores);
        facts.add(line("项目指标" + code, stats.project(), indicator.max()) + "。");
        groups.forEach((id, group) -> facts.add(line("小组" + group + "指标" + code,
                stats.groups().get(id), indicator.max()) + "。"));
        clues.addAll(ReportSignals.indicator(code, indicator.max(), stats, groups, scorers, thresholds));
    }

    private String line(String subject, Summary summary, BigDecimal full) {
        int valid = summary == null ? 0 : summary.size();
        if (valid < thresholds.minValid()) {
            limitations.add("SMALL_SAMPLE " + subject + "有效样本不足" + thresholds.minValid() + "条，不参与比较。");
        }
        if (summary == null) return subject + "无数据，均分—";
        String result = subject + "样本" + summary.count() + "条，有效" + valid + "条，异常"
                + (summary.count() - valid) + "条，原始均分" + points(summary.raw()) + "分，标准化均分"
                + points(summary.normalized()) + "分";
        if (valid == 0) {
            limitations.add(subject + "全部异常，回退到标准化均分" + points(summary.normalized()) + "分，不参与比较。");
            return result + "，处理后均分—（全部异常，回退值仅供核对）";
        }
        result += "，处理后均分" + points(summary.processed()) + "分";
        if (full != null) {
            String rate = full.signum() <= 0 ? "—" : percent(summary.processed(), full) + "%";
            result += "，满分" + full.stripTrailingZeros().toPlainString() + "分，得分率" + rate;
        }
        return result;
    }
}
