package com.eval.gameeval.service.report.snapshot;

import java.math.BigDecimal;
import java.util.List;

/** Transient inputs from one consistent read. No names, descriptions or rubric text. */
record ReportData(List<Long> groups, List<Indicator> indicators, List<Score> totals, List<Detail> details) {
    record Indicator(long id, BigDecimal min, BigDecimal max) {}
    record Score(long id, long group, long scorer, BigDecimal raw, boolean abnormal) {}
    record Detail(long recordId, long indicatorId, BigDecimal value) {}
}
