package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Score;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotMapper.Project;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Collectors;

@Service
@EnableConfigurationProperties(ReportThresholds.class)
public class ReportSnapshotService {
    private static final int MAX_READS = 3;
    private final ReportSnapshotMapper mapper;
    private final ReportThresholds thresholds;
    private final TransactionTemplate read;

    public ReportSnapshotService(ReportSnapshotMapper mapper, PlatformTransactionManager transactions,
                                 ReportThresholds thresholds) {
        this.thresholds = thresholds;
        this.mapper = mapper;
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setTimeout(15);
    }

    private record Input(Project project, String standardHash, ReportData data) {}

    public ReportSnapshot capture(long projectId) {
        var settings = thresholds.validated();
        for (int attempt = 1; attempt <= MAX_READS; attempt++) {
            Input input = read.execute(status -> load(projectId));
            if (input != null) {
                return ReportAnalysis.compute(input.data(), input.project().asOf(),
                        input.standardHash(), input.project().effectiveRule(), settings);
            }
            if (attempt < MAX_READS) {
                try {
                    // Release the read view and connection before giving the async writer time to finish.
                    Thread.sleep(25L * attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new ReportSnapshotException("FLAGS_NOT_READY");
    }

    private Input load(long projectId) {
        Project project = mapper.project(projectId);
        if (project == null) throw new ReportSnapshotException("PROJECT_NOT_FOUND");
        List<Score> scores = mapper.totals(projectId);
        if (!flagsMatch(project, scores)) return null;
        if (scores.stream().allMatch(Score::abnormal)) throw new ReportSnapshotException("NO_VALID_SAMPLES");
        return new Input(project, standardHash(project), new ReportData(mapper.groups(projectId),
                mapper.indicators(project.standard()), scores, mapper.details(projectId)));
    }

    private String standardHash(Project project) {
        String content = project.nameHash() + ":" + String.join("", mapper.categoryHashes(project.standard()))
                + ":" + String.join("", mapper.indicatorHashes(project.standard()));
        return ReportSnapshot.digest(content);
    }

    // Mirror ProjectMaliciousRebuildTaskService, including its invalid-threshold fallback.
    // Comparing each record, not just the count, detects an incomplete clear / re-mark cycle.
    private static boolean flagsMatch(Project project, List<Score> scores) {
        if (project.threshold()) {
            return scores.stream().allMatch(s -> s.abnormal() ==
                    (s.raw().compareTo(project.lower()) < 0 || s.raw().compareTo(project.upper()) > 0));
        }
        for (List<Score> group : scores.stream().collect(Collectors.groupingBy(Score::group)).values()) {
            if (group.size() < 4) {
                if (group.stream().anyMatch(Score::abnormal)) return false;
                continue;
            }
            BigDecimal center = median(group.stream().map(Score::raw).sorted().toList());
            BigDecimal mad = median(group.stream().map(s -> s.raw().subtract(center).abs()).sorted().toList());
            BigDecimal limit = mad.multiply(new BigDecimal("4.4478")) // 1.4826 × 3
                    .max(center.abs().multiply(new BigDecimal("0.05"))).max(new BigDecimal("0.50"));
            BigDecimal floor = center.subtract(limit);
            if (group.stream().anyMatch(s -> s.abnormal() != (s.raw().compareTo(floor) < 0))) return false;
        }
        return true;
    }

    private static BigDecimal median(List<BigDecimal> sorted) {
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid)
                : sorted.get(mid - 1).add(sorted.get(mid)).divide(BigDecimal.valueOf(2), 6, RoundingMode.HALF_UP);
    }
}
