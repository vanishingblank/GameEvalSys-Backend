package com.eval.gameeval.integration.statistics;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 测试侧独立统计口径（oracle）：直接读取 {@code scoring_record} / {@code scoring_record_detail} 原始数据，
 * 按文档化口径重新计算项目/小组/指标/评委分布汇总，用于与摘要表及统计接口结果比对。
 *
 * <p>口径（与 {@code ProjectStatisticsSummaryRebuildService} / {@code ProjectStatisticsServiceImpl} 一致）：</p>
 * <ul>
 *   <li>均分：{@code sum / count}，中间计算保留 6 位小数（HALF_UP），最终展示/存储保留 2 位（HALF_UP）；</li>
 *   <li>标准化分：评委样本数 ≥ 2 时 {@code raw - 评委均分 + 总体均分}，否则取原始分；</li>
 *   <li>处理后均分：仅统计非恶意（{@code is_malicious = 0}）样本的标准化均分；全部为恶意时退回标准化均分；</li>
 *   <li>异常样本数：{@code is_malicious = 1} 的样本数；有效样本数 = 总样本数 - 异常样本数；</li>
 *   <li>指标维度：按指标内评委样本计算标准化（评委样本数不足 2 时取原始分），均分按指标内全部样本；</li>
 *   <li>评委分布：每位评委的原始总分最小值/最大值/样本数，区间文本 {@code min-max分} 或 {@code x分}。</li>
 * </ul>
 */
public final class StatisticsOracle {

    private StatisticsOracle() {
    }

    public static ExpectedSummary compute(JdbcTemplate jdbc, long projectId) {
        List<Map<String, Object>> recordRows = jdbc.queryForList(
                "SELECT sr.id AS recordId, sr.group_info_id AS groupId, pgi.name AS groupName, " +
                        "sr.user_id AS userId, u.name AS userName, sr.total_score AS totalScore, " +
                        "sr.is_malicious AS isMalicious " +
                        "FROM scoring_record sr " +
                        "JOIN project_group_info pgi ON sr.group_info_id = pgi.id " +
                        "JOIN sys_user u ON sr.user_id = u.id " +
                        "WHERE sr.project_id = ? ORDER BY pgi.id ASC, sr.user_id ASC", projectId);

        ExpectedSummary result = new ExpectedSummary();
        if (recordRows.isEmpty()) {
            return result;
        }

        BigDecimal projectMean = mean(recordRows.stream().map(r -> decimal(r.get("totalScore"))).toList());
        Map<Long, ScorerStat> projectScorerStats = scorerStats(recordRows, "userId", "totalScore");

        List<Score> projectScores = new ArrayList<>();
        Map<Long, List<Score>> groupScores = new LinkedHashMap<>();
        for (Map<String, Object> row : recordRows) {
            long groupId = longValue(row.get("groupId"));
            String groupName = String.valueOf(row.get("groupName"));
            long userId = longValue(row.get("userId"));
            BigDecimal raw = decimal(row.get("totalScore"));
            BigDecimal normalized = normalize(raw, projectScorerStats.get(userId), projectMean);
            boolean abnormal = intValue(row.get("isMalicious")) == 1;
            Score score = new Score(groupId, groupName, userId, raw, normalized, abnormal);
            projectScores.add(score);
            groupScores.computeIfAbsent(groupId, k -> new ArrayList<>()).add(score);
        }
        result.project = aggregate(projectScores);
        for (List<Score> scores : groupScores.values()) {
            Score first = scores.get(0);
            result.groups.put(first.groupId, aggregate(scores));
            result.groupNames.put(first.groupId, first.groupName);
        }

        List<Map<String, Object>> detailRows = jdbc.queryForList(
                "SELECT srd.record_id AS recordId, srd.indicator_id AS indicatorId, si.name AS indicatorName, " +
                        "srd.score AS score, sr.user_id AS userId, sr.is_malicious AS isMalicious, " +
                        "sr.group_info_id AS groupId " +
                        "FROM scoring_record_detail srd " +
                        "JOIN scoring_record sr ON srd.record_id = sr.id " +
                        "JOIN scoring_indicator si ON srd.indicator_id = si.id " +
                        "WHERE sr.project_id = ? ORDER BY si.id ASC, sr.user_id ASC, sr.group_info_id ASC", projectId);
        Map<Long, List<Map<String, Object>>> indicatorRows = new LinkedHashMap<>();
        for (Map<String, Object> row : detailRows) {
            indicatorRows.computeIfAbsent(longValue(row.get("indicatorId")), k -> new ArrayList<>()).add(row);
        }
        for (Map.Entry<Long, List<Map<String, Object>>> entry : indicatorRows.entrySet()) {
            List<Map<String, Object>> rows = entry.getValue();
            BigDecimal indicatorMean = mean(rows.stream().map(r -> decimal(r.get("score"))).toList());
            Map<Long, ScorerStat> indicatorScorerStats = scorerStats(rows, "userId", "score");
            List<Score> scores = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                long userId = longValue(row.get("userId"));
                BigDecimal raw = decimal(row.get("score"));
                BigDecimal normalized = normalize(raw, indicatorScorerStats.get(userId), indicatorMean);
                scores.add(new Score(entry.getKey(), String.valueOf(row.get("indicatorName")), userId,
                        raw, normalized, intValue(row.get("isMalicious")) == 1));
            }
            result.indicators.put(entry.getKey(), aggregate(scores));
            result.indicatorNames.put(entry.getKey(), String.valueOf(rows.get(0).get("indicatorName")));
        }

        List<Map<String, Object>> scorerRows = jdbc.queryForList(
                "SELECT sr.user_id AS userId, u.name AS userName, MIN(sr.total_score) AS minScore, " +
                        "MAX(sr.total_score) AS maxScore, COUNT(*) AS cnt " +
                        "FROM scoring_record sr JOIN sys_user u ON sr.user_id = u.id " +
                        "WHERE sr.project_id = ? GROUP BY sr.user_id, u.name ORDER BY sr.user_id", projectId);
        for (Map<String, Object> row : scorerRows) {
            long userId = longValue(row.get("userId"));
            ExpectedScorer scorer = new ExpectedScorer();
            scorer.userId = userId;
            scorer.userName = String.valueOf(row.get("userName"));
            scorer.scoreRange = scoreRange(decimal(row.get("minScore")), decimal(row.get("maxScore")));
            scorer.count = intValue(row.get("cnt"));
            result.scorers.put(userId, scorer);
        }
        return result;
    }

    private static ExpectedSubject aggregate(List<Score> scores) {
        List<BigDecimal> raw = scores.stream().map(s -> s.raw).toList();
        List<BigDecimal> normalized = scores.stream().map(s -> s.normalized).toList();
        List<BigDecimal> validNormalized = scores.stream().filter(s -> !s.abnormal).map(s -> s.normalized).toList();
        int abnormal = (int) scores.stream().filter(s -> s.abnormal).count();
        BigDecimal rawAvg6 = mean(raw);
        BigDecimal normalizedAvg6 = mean(normalized);
        BigDecimal processedAvg6 = validNormalized.isEmpty() ? normalizedAvg6 : mean(validNormalized);
        ExpectedSubject subject = new ExpectedSubject();
        subject.rawAverageScore = scale(rawAvg6);
        subject.normalizedAverageScore = scale(normalizedAvg6);
        subject.processedAverageScore = scale(processedAvg6);
        subject.abnormalCount = abnormal;
        subject.sampleSize = scores.size();
        subject.validSampleSize = validNormalized.size();
        return subject;
    }

    private static Map<Long, ScorerStat> scorerStats(List<Map<String, Object>> rows, String userKey, String scoreKey) {
        Map<Long, List<BigDecimal>> map = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            map.computeIfAbsent(longValue(row.get(userKey)), k -> new ArrayList<>()).add(decimal(row.get(scoreKey)));
        }
        Map<Long, ScorerStat> stats = new LinkedHashMap<>();
        for (Map.Entry<Long, List<BigDecimal>> entry : map.entrySet()) {
            stats.put(entry.getKey(), new ScorerStat(mean(entry.getValue()), entry.getValue().size()));
        }
        return stats;
    }

    private static BigDecimal normalize(BigDecimal raw, ScorerStat stat, BigDecimal mean) {
        if (raw == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        if (stat == null || stat.sampleSize < 2 || stat.mean == null || mean == null) {
            return scale(raw);
        }
        return scale(raw.subtract(stat.mean).add(mean));
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        if (values == null || values.isEmpty()) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(values.size()), 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : value.setScale(2, RoundingMode.HALF_UP);
    }

    private static String scoreRange(BigDecimal min, BigDecimal max) {
        if (min.compareTo(max) == 0) {
            return format(min) + "分";
        }
        return format(min) + "-" + format(max) + "分";
    }

    private static String format(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return new BigDecimal(value.toString());
    }

    private static int intValue(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(value.toString());
    }

    private static long longValue(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(value.toString());
    }

    private record Score(long groupId, String groupName, long userId,
                         BigDecimal raw, BigDecimal normalized, boolean abnormal) {
    }

    private record ScorerStat(BigDecimal mean, int sampleSize) {
    }

    public static final class ExpectedSubject {
        public BigDecimal rawAverageScore;
        public BigDecimal normalizedAverageScore;
        public BigDecimal processedAverageScore;
        public int abnormalCount;
        public int sampleSize;
        public int validSampleSize;
    }

    public static final class ExpectedScorer {
        public long userId;
        public String userName;
        public String scoreRange;
        public int count;
    }

    public static final class ExpectedSummary {
        public ExpectedSubject project;
        public final Map<Long, ExpectedSubject> groups = new LinkedHashMap<>();
        public final Map<Long, String> groupNames = new LinkedHashMap<>();
        public final Map<Long, ExpectedSubject> indicators = new LinkedHashMap<>();
        public final Map<Long, String> indicatorNames = new LinkedHashMap<>();
        public final Map<Long, ExpectedScorer> scorers = new LinkedHashMap<>();

        public List<Long> groupIds() {
            return groups.isEmpty() ? Collections.emptyList() : new ArrayList<>(groups.keySet());
        }
    }
}
