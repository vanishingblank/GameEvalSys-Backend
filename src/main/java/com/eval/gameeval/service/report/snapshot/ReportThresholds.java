package com.eval.gameeval.service.report.snapshot;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;
import java.util.List;

/** Bind as text so invalid report configuration cannot take unrelated services offline. */
@ConfigurationProperties("app.ai.thresholds")
public record ReportThresholds(@DefaultValue("3") String minValid,
                               @DefaultValue("2") String minPopulatedGroups,
                               @DefaultValue("15") String belowPoints,
                               @DefaultValue("20") String spreadPercent,
                               @DefaultValue("2") String spreadMin,
                               @DefaultValue("3") String minGapGroups,
                               @DefaultValue("2/3") String directionRatio,
                               @DefaultValue("10") String gapPercent,
                               @DefaultValue("1") String minAbnormalCount) {
    Values validated() {
        if (directionRatio == null || !directionRatio.matches("[1-9][0-9]{0,4}/[1-9][0-9]{0,4}")) throw invalid();
        String[] ratio = directionRatio.split("/");
        int numerator = count(ratio[0], 1);
        int denominator = count(ratio[1], 1);
        if (numerator > denominator || numerator * 3 < denominator * 2) throw invalid();
        return new Values(count(minValid, 3), count(minPopulatedGroups, 2), decimal(belowPoints, "100"),
                decimal(spreadPercent, "100"), decimal(spreadMin, "99999999.99"), count(minGapGroups, 3),
                numerator, denominator, decimal(gapPercent, "100"), count(minAbnormalCount, 1));
    }

    private static int count(String value, int minimum) {
        if (value == null || !value.matches("[1-9][0-9]{0,4}")) throw invalid();
        int parsed = Integer.parseInt(value);
        if (parsed < minimum || parsed > 10_000) throw invalid();
        return parsed;
    }

    private static BigDecimal decimal(String value, String maximum) {
        if (value == null || !value.matches("(0|[1-9][0-9]{0,7})([.][0-9]{1,2})?")) throw invalid();
        BigDecimal parsed = new BigDecimal(value).stripTrailingZeros();
        if (parsed.signum() <= 0 || parsed.compareTo(new BigDecimal(maximum)) > 0) {
            throw invalid();
        }
        return parsed;
    }

    private static ReportSnapshotException invalid() {
        return new ReportSnapshotException("REPORT_THRESHOLDS_INVALID");
    }

    record Values(int minValid, int minPopulatedGroups, BigDecimal belowPoints, BigDecimal spreadPercent,
                  BigDecimal spreadMin, int minGapGroups, int directionNumerator, int directionDenominator,
                  BigDecimal gapPercent, int minAbnormalCount) {
        String version() {
            return "report-d3-v2-" + ReportSnapshot.digest(String.join("\n", descriptions())).substring(0, 16);
        }

        List<String> descriptions() {
            return List.of(
                    "小组排名和指标比较至少需" + minValid + "条有效样本。至少" + minPopulatedGroups
                            + "组有有效值且小组得分率低于项目同指标至少" + belowPoints.toPlainString() + "个百分点时提示复核。",
                    "异常主记录至少" + minAbnormalCount + "条时提示复核。同组同指标的有效原始分极差须同时达到满分的"
                            + spreadPercent.toPlainString() + "%和" + spreadMin.toPlainString() + "分。",
                    "同一评委同一指标至少需" + minGapGroups + "个可比组，每组至少" + minValid
                            + "位有效评委。本人减去同组其他有效评委均分，同向差占全部可比组至少"
                            + directionNumerator + "/" + directionDenominator + "，零差只计入分母，有符号均差的绝对值至少为满分的"
                            + gapPercent.toPlainString() + "%。");
        }
    }
}
