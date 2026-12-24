package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Detail;
import com.eval.gameeval.service.report.snapshot.ReportData.Indicator;
import com.eval.gameeval.service.report.snapshot.ReportData.Score;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReportSignalsTest {
    private static final ReportThresholds.Values DEFAULTS = new Binder(new MapConfigurationPropertySource())
            .bindOrCreate("app.ai.thresholds", ReportThresholds.class).validated();

    @Test
    void competitionRanksUseDisplayedScoresAndSkipAfterTies() {
        assertThat(ReportSignals.ranks(Map.of(3L, new BigDecimal("87.99"), 1L, new BigDecimal("88.004"),
                2L, new BigDecimal("88.003")))).containsExactlyInAnyOrderEntriesOf(Map.of(1L, 1, 2L, 1, 3L, 3));
    }

    @ParameterizedTest
    @CsvSource({"79.98,false", "80.00,true"})
    void compareBeforeRoundingRates(String other, boolean trigger) {
        var report = report(100, "50 50 50", String.join(" ", other, other, other));
        if (!trigger) assertThat(report.clues()).noneMatch(s -> s.contains("低于"));
        assertThat(report.clues().stream().anyMatch(s -> s.contains("G1") && s.contains("低于")
                && s.contains("15.0个百分点"))).isEqualTo(trigger);
    }

    @ParameterizedTest
    @CsvSource({"5,1 1 2,false", "5,1 1 3,true", "100,10 10 29.99,false", "100,10 10 30,true",
            "100,0 100,false"})
    void spreadRequiresBothThresholdsAndThreeValidScorers(int full, String values, boolean trigger) {
        var report = report(full, values);
        assertThat(report.clues().stream().anyMatch(s -> s.contains("极差"))).isEqualTo(trigger);
        if (values.equals("0 100")) {
            assertThat(report.facts()).noneMatch(s -> s.contains("第1名"));
            assertThat(report.limitations()).anyMatch(s -> s.contains("SMALL_SAMPLE"));
        }
    }

    @ParameterizedTest
    @CsvSource({"30 50 50,false", "40 50 50,true", "70 50,false"})
    void scorerComparedWithOthersAcrossEligibleGroupsOnly(String third, boolean trigger) {
        var report = report(100, "70 50 50", "70 50 50", third);
        if (!trigger) assertThat(report.clues()).noneMatch(s -> s.contains("评委R1"));
        assertThat(report.clues().stream().anyMatch(s -> s.contains("评委R1") && s.contains("其他评委")
                && s.contains("10.00分"))).isEqualTo(trigger);
    }

    @Test
    void unqualifiedHighGroupCannotRankAndMissingPeersNeverContributeGaps() {
        var report = report(100, "20 20 20", "100", "30 30 30");
        assertThat(report.facts()).anySatisfy(s -> assertThat(s).startsWith("小组G2总分").contains("不排名"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G3总分").contains("第1名"));
        assertThat(report.clues()).noneMatch(s -> s.contains("G2") || s.contains("评委R1"));
    }

    @Test
    void zeroGapsCountInDenominatorAndNegativeDirectionAlsoQualifies() {
        var zero = report(100, "70 50 50", "70 50 50", "50 50 50", "50 50 50");
        assertThat(zero.clues()).noneMatch(s -> s.contains("评委R1"));
        var negative = report(100, "30 50 50", "30 50 50", "60 50 50");
        assertThat(negative.clues()).anySatisfy(s -> assertThat(s).contains("评委R1", "-10.00分", "2/3"));
    }

    @Test
    void nonpositiveMaximumAndOutOfRangeNormalizationRemainVisible() {
        assertThat(report(0, "0 0 0").facts()).anyMatch(s -> s.contains("得分率—"));
        var data = new ReportData(List.of(1L, 2L, 3L), List.of(indicator(1, 100)), List.of(
                score(1, 1, 1, "100"), score(2, 2, 1, "0"), score(3, 2, 2, "100"), score(4, 3, 2, "100")),
                List.of(detail(1, 1, "100"), detail(2, 1, "0"), detail(3, 1, "100"), detail(4, 1, "100")));
        var report = analyze(data);
        assertThat(report.facts()).anySatisfy(s -> assertThat(s).contains("G1", "I1", "125.0%"));
        assertThat(report.limitations()).anyMatch(s -> s.contains("100%"));
    }

    @Test
    void differentMaximaAndOppositeScorerDifferencesAreNeverPooled() {
        var totals = new ArrayList<Score>();
        var details = new ArrayList<Detail>();
        for (long group = 1; group <= 3; group++) {
            int offset = group == 1 ? 0 : 2;
            for (long scorer = 1; scorer <= 3; scorer++) {
                long id = totals.size() + 1;
                totals.add(score(id, group, scorer, Integer.toString(4 + 2 * offset)));
                details.add(detail(id, 1, Integer.toString(offset + (scorer == 1 ? 1 : 3))));
                details.add(detail(id, 2, Integer.toString(offset + (scorer == 1 ? 3 : 1))));
            }
        }
        var report = analyze(new ReportData(List.of(1L, 2L, 3L),
                List.of(indicator(1, 100), indicator(2, 5)), totals, details));
        assertThat(report.facts()).anySatisfy(s -> assertThat(s).startsWith("项目指标I1").contains("满分100分"))
                .anySatisfy(s -> assertThat(s).startsWith("项目指标I2").contains("满分5分"));
        assertThat(report.clues()).noneMatch(s -> s.contains("I1"))
                .anySatisfy(s -> assertThat(s).contains("G1指标I2", "低于项目同指标26.7个百分点"))
                .anySatisfy(s -> assertThat(s).contains("G1指标I2", "极差2.00分"))
                .anySatisfy(s -> assertThat(s).contains("评委R1", "指标I2", "3/3", "有符号均差2.00分"));
    }

    @Test
    void conflictsCountAffectedRecordsAndSuppressOnlyAffectedIndicator() {
        var data = new ReportData(List.of(1L), List.of(indicator(1, 100), indicator(2, 5)), List.of(
                score(1, 1, 1, "60"), score(2, 1, 2, "61"), score(3, 1, 3, "62")), List.of(
                detail(1, 1, "60"), detail(1, 2, "1"), detail(1, 2, "2"),
                detail(2, 1, "61"), detail(2, 9, "5"),
                detail(3, 1, "62"), detail(3, 2, "8")));
        var report = analyze(data);
        assertThat(report.sampleSize()).isEqualTo(3);
        assertThat(report.limitations()).anySatisfy(s -> assertThat(s).contains(
                "STANDARD_MISMATCH", "3条", "缺项1", "异标1", "重复1", "越界1"));
        assertThat(report.facts()).noneMatch(s -> s.contains("第1名") || s.contains("I2") && s.contains("得分率"))
                .anySatisfy(s -> assertThat(s).contains("I1", "61.0%"));
        assertThat(report.clues()).noneMatch(s -> s.contains("I2"));
    }

    private ReportSnapshot report(int full, String... rows) {
        var groups = new ArrayList<Long>();
        var scores = new ArrayList<Score>();
        var details = new ArrayList<Detail>();
        for (String row : rows) {
            long group = groups.size() + 1;
            groups.add(group);
            long scorer = 0;
            for (String value : row.split(" ")) {
                long id = scores.size() + 1;
                scores.add(score(id, group, ++scorer, value));
                details.add(detail(id, 1, value));
            }
        }
        return analyze(new ReportData(groups, List.of(indicator(1, full)), scores, details));
    }

    private ReportSnapshot analyze(ReportData data) {
        return ReportAnalysis.compute(data, "2026-12-24T12:00:00+08:00", "0".repeat(64), "AUTO", DEFAULTS);
    }

    private Indicator indicator(long id, int full) {
        return new Indicator(id, BigDecimal.ZERO, BigDecimal.valueOf(full));
    }

    private Score score(long id, long group, long scorer, String value) {
        return new Score(id, group, scorer, new BigDecimal(value), false);
    }

    private Detail detail(long id, long indicator, String value) {
        return new Detail(id, indicator, new BigDecimal(value));
    }
}
