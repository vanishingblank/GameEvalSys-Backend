package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Detail;
import com.eval.gameeval.service.report.snapshot.ReportData.Indicator;
import com.eval.gameeval.service.report.snapshot.ReportData.Score;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.stream.Collectors.groupingBy;

/** Validate current-standard membership, multiplicity and ranges before normalizing any detail. */
final class ReportDetails {
    private final Map<Long, List<Score>> rows = new HashMap<>();
    private final Set<Long> unsafe = new HashSet<>();
    private int affected;
    private int missing;
    private int foreign;
    private int duplicate;
    private int outside;

    ReportDetails(ReportData data) {
        Map<Long, Indicator> current = new HashMap<>();
        data.indicators().forEach(i -> current.put(i.id(), i));
        Map<Long, List<Detail>> details = data.details().stream().collect(groupingBy(Detail::recordId));
        for (Score total : data.totals()) {
            validate(total, current, details.getOrDefault(total.id(), List.of()));
        }
    }

    private void validate(Score total, Map<Long, Indicator> current, List<Detail> details) {
        Map<Long, List<Detail>> byId = details.stream().collect(groupingBy(Detail::indicatorId));
        boolean hasForeign = false;
        boolean hasDuplicate = false;
        boolean outOfRange = false;
        int present = 0;
        for (var entry : byId.entrySet()) {
            long id = entry.getKey();
            List<Detail> matches = entry.getValue();
            boolean repeated = matches.size() != 1;
            hasDuplicate |= repeated;
            Indicator indicator = current.get(id);
            if (indicator == null) {
                hasForeign = true;
                continue;
            }
            present++;
            boolean invalid = matches.stream().anyMatch(d ->
                    d.value().compareTo(indicator.min()) < 0 || d.value().compareTo(indicator.max()) > 0);
            outOfRange |= invalid;
            if (repeated || invalid) {
                unsafe.add(id);
                continue;
            }
            rows.computeIfAbsent(id, ignored -> new ArrayList<>()).add(new Score(
                    total.id(), total.group(), total.scorer(), matches.get(0).value(), total.abnormal()));
        }
        boolean incomplete = present < current.size() || current.isEmpty();
        if (incomplete) {
            missing++;
            current.keySet().stream().filter(id -> !byId.containsKey(id)).forEach(unsafe::add);
        }
        if (hasDuplicate) duplicate++;
        if (hasForeign) foreign++;
        if (outOfRange) outside++;
        if (incomplete || hasDuplicate || hasForeign || outOfRange) affected++;
    }

    boolean comparable() {
        return affected == 0;
    }

    List<Score> comparableRows(long indicator) {
        return unsafe.contains(indicator) ? List.of() : rows.getOrDefault(indicator, List.of());
    }

    String limitation() {
        return "STANDARD_MISMATCH 共" + affected + "条主记录与当前标准不符，缺项" + missing + "条、异标" + foreign
                + "条、重复" + duplicate + "条、越界" + outside + "条，各项可重叠。已排除冲突明细，暂停总分排名和受影响指标比较。";
    }
}
