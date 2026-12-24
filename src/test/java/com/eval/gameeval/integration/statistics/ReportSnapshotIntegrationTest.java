package com.eval.gameeval.integration.statistics;

import com.eval.gameeval.service.report.snapshot.ReportSnapshot;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotException;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotService;
import com.eval.gameeval.service.report.snapshot.ReportThresholds;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({StatisticsIntegrationTestConfig.class, ReportSnapshotIntegrationTest.AfterProjectRead.class})
class ReportSnapshotIntegrationTest extends AbstractStatisticsIntegrationTest {
    @Resource private ReportSnapshotService snapshots;
    @Resource private ApplicationContext application;
    @Resource private ObjectMapper mapper;

    @Resource private AfterProjectRead afterRead;

    // Observe only the real first SELECT. All writes commit through a distinct MariaDB transaction.
    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class AfterProjectRead implements Interceptor {
        final ThreadLocal<Runnable> callback = new ThreadLocal<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            Object result = invocation.proceed();
            MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
            if (callback.get() != null && statement.getId().endsWith("ReportSnapshotMapper.project")) {
                callback.get().run();
            }
            return result;
        }
    }

    @AfterEach
    void stopObservingReads() {
        afterRead.callback.remove();
    }

    @Test
    void readsAreRepeatableAndEachRetrySeesNewCommits() {
        TransactionTemplate writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        AtomicInteger reads = new AtomicInteger();
        afterRead.callback.set(() -> {
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                    .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            int read = reads.incrementAndGet();
            if (read <= 2) {
                writer.executeWithoutResult(status -> jdbcTemplate.update(
                        "UPDATE scoring_record SET is_malicious=? WHERE id=9314", read - 1));
            }
        });
        assertThat(snapshots.capture(PROJECT_AUTO).abnormalCount()).isOne();
        assertThat(reads.get()).isOne();
        assertThat(snapshots.capture(PROJECT_AUTO).abnormalCount()).isOne();
        assertThat(reads.get()).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource({"60,8,81.25,70.00,不排名", "66,9,80.67,72.00,第3名"})
    void singleIndicatorMatchesIndependentOracle(int score, int valid, String mean, String c, String rank)
            throws Exception {
        singleIndicator(score);
        seedCaches(PROJECT_THRESHOLD, USER_2);
        var expected = oracle(PROJECT_THRESHOLD);
        assertThat(expected.project.processedAverageScore).isEqualByComparingTo(mean);
        assertThat(expected.groups.get(GROUP_C).processedAverageScore).isEqualByComparingTo(c);
        var snapshot = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(snapshot.sampleSize()).isEqualTo(9);
        assertThat(snapshot.validSampleSize()).isEqualTo(valid);
        assertThat(snapshot.abnormalCount()).isEqualTo(9 - valid);
        assertThat(snapshot.facts()).anySatisfy(s -> assertThat(s).startsWith("项目总分").contains("处理后均分" + mean + "分"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G1总分").contains("80.00分", "第2名"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G2总分").contains("90.00分", "第1名"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G3总分").contains(c + "分", rank))
                .anySatisfy(s -> assertThat(s).startsWith("小组G3指标I1").contains(c + "分", "满分100分"));
        assertThat(snapshot.facts().stream().filter(s -> s.startsWith("小组") && s.contains("总分"))
                .map(s -> s.substring(0, s.indexOf("总分"))).toList())
                .containsExactly("小组G2", "小组G1", "小组G3", "小组G4");
        assertCachesIntact(PROJECT_THRESHOLD, USER_2);
        if (score == 60) {
            assertThat(snapshot.clues()).anySatisfy(s -> assertThat(s).contains("异常", "1/9", "11.1%"));
            assertThat(snapshot.limitations()).anySatisfy(s -> assertThat(s).contains("G3", "不足3"));
            // R3 has +15, +15, +10 only if G3 is wrongly counted despite just two valid scorers.
            assertThat(snapshot.clues()).noneMatch(s -> s.contains("评委R3"));
        } else {
            assertThat(snapshot.clues()).noneMatch(s -> s.contains("异常"));
        }
        assertThat(OffsetDateTime.parse(snapshot.asOf()).getOffset()).isEqualTo(ZoneOffset.ofHours(8));
        assertThat(snapshot.standardHash()).matches("[0-9a-f]{64}");
        assertThat(snapshot.aliases()).containsEntry("G1", Long.toString(GROUP_A))
                .containsEntry("I1", Long.toString(INDICATOR_1));
        String visible = String.join("", Stream.of(snapshot.facts(), snapshot.clues(), snapshot.limitations())
                .flatMap(java.util.List::stream).toList());
        assertThat(visible).doesNotContain("统计", "9301", "9311", "忽略", "<script>", "test_stats_scorer");
        assertThat(mapper.readValue(mapper.writeValueAsBytes(snapshot), ReportSnapshot.class)).isEqualTo(snapshot);
    }

    @Test
    void autoClearedOrSameCountWrongSetFailsClosedWithoutRepair() {
        assertThat(snapshots.capture(PROJECT_AUTO).abnormalCount()).isOne();
        scoringRecordMapper.clearMaliciousFlagByProjectId(PROJECT_AUTO);
        expectFailure(PROJECT_AUTO, "FLAGS_NOT_READY");
        assertThat(jdbcTemplate.queryForObject("SELECT SUM(is_malicious) FROM scoring_record WHERE project_id=?",
                Integer.class, PROJECT_AUTO)).isZero();
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious=1 WHERE id=9311");
        expectFailure(PROJECT_AUTO, "FLAGS_NOT_READY");
        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_AUTO, "AUTO", null, null);
        assertThat(snapshots.capture(PROJECT_AUTO).validSampleSize()).isEqualTo(7);
    }

    @Test
    void inactiveProjectsCannotBeCapturedBetweenLeaseChecks() {
        jdbcTemplate.update("UPDATE project SET is_deleted=1 WHERE id=?", PROJECT_THRESHOLD);
        expectFailure(PROJECT_THRESHOLD, "PROJECT_NOT_FOUND");
        jdbcTemplate.update("UPDATE project SET is_enabled=0 WHERE id=?", PROJECT_AUTO);
        expectFailure(PROJECT_AUTO, "PROJECT_NOT_FOUND");
    }

    @Test
    void invalidThresholdUsesExistingAutoFallback() {
        jdbcTemplate.update("UPDATE project SET malicious_rule_type='THRESHOLD' WHERE id=?", PROJECT_AUTO);
        var snapshot = snapshots.capture(PROJECT_AUTO);
        assertThat(snapshot.rule()).isEqualTo("AUTO");
        assertThat(snapshot.abnormalCount()).isOne();
    }

    @Test
    void multipleDetailsNeverMultiplyCountsAndAllAbnormalSubsetNeverRanks() {
        var expected = oracle(PROJECT_THRESHOLD);
        var snapshot = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(snapshot.sampleSize()).isEqualTo(6);
        assertThat(snapshot.abnormalCount()).isEqualTo(3);
        assertThat(snapshot.clues()).anySatisfy(s -> assertThat(s).contains("3/6", "50.0%"));
        assertThat(snapshot.facts()).anySatisfy(s -> assertThat(s).startsWith("项目总分").contains("18.89分"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G4总分").contains("无数据", "—"))
                .anySatisfy(s -> assertThat(s).startsWith("小组G3总分").contains("回退", "不排名",
                        expected.groups.get(GROUP_C).normalizedAverageScore.toPlainString() + "分"));
        for (long i : expected.indicators.keySet()) {
            assertThat(snapshot.facts()).anySatisfy(s -> assertThat(s).startsWith("项目指标I" + (i - 9300))
                    .contains("处理后均分" + expected.indicators.get(i).processedAverageScore.toPlainString() + "分"));
        }
    }

    @Test
    void changingStandardContentInvalidatesHashAndSuppressesUnsafeComparisons() {
        singleIndicator(66);
        var old = snapshots.capture(PROJECT_THRESHOLD);
        jdbcTemplate.update("UPDATE scoring_indicator SET description='变更说明' WHERE id=9301");
        var renamed = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(renamed.standardHash()).isNotEqualTo(old.standardHash());
        assertThat(renamed.facts()).isEqualTo(old.facts());
        jdbcTemplate.update("UPDATE scoring_indicator SET max_score=50 WHERE id=9301");
        var conflict = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(conflict.standardHash()).isNotEqualTo(renamed.standardHash());
        assertThat(conflict.validSampleSize()).isEqualTo(9);
        assertThat(conflict.facts()).noneMatch(s -> s.contains("第1名") || s.contains("得分率"));
        assertThat(conflict.clues()).noneMatch(s -> s.contains("I1"));
        assertThat(conflict.limitations()).anySatisfy(s -> assertThat(s).contains("STANDARD_MISMATCH", "越界9"));
        assertThat(old.facts()).anyMatch(s -> s.contains("第1名"));
    }

    @Test
    void thresholdAndNoValidSamplesAreDistinctFromRealZero() {
        singleIndicator(60);
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious=0 WHERE project_id=?", PROJECT_THRESHOLD);
        expectFailure(PROJECT_THRESHOLD, "FLAGS_NOT_READY");
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious=1,total_score=0 WHERE project_id=?", PROJECT_THRESHOLD);
        jdbcTemplate.update("UPDATE scoring_record_detail SET score=0 WHERE record_id BETWEEN 9360 AND 9368");
        expectFailure(PROJECT_THRESHOLD, "NO_VALID_SAMPLES");
        jdbcTemplate.update("UPDATE project SET malicious_score_lower=0 WHERE id=?", PROJECT_THRESHOLD);
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious=0 WHERE project_id=?", PROJECT_THRESHOLD);
        var zero = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(zero.facts()).anySatisfy(s -> assertThat(s).startsWith("项目指标I1").contains("0.00分", "得分率0.0%"));
        assertThat(zero.clues()).containsExactly("按当前阈值未产生需复核线索");
        jdbcTemplate.update("DELETE FROM scoring_record WHERE project_id=?", PROJECT_THRESHOLD);
        expectFailure(PROJECT_THRESHOLD, "NO_VALID_SAMPLES");
        expectFailure(-1L, "PROJECT_NOT_FOUND");
    }

    @Test
    void changedThresholdAppliesOnlyToNewSnapshotsAndItsVersionIsVisible() throws Exception {
        singleIndicator(66);
        jdbcTemplate.update("DELETE FROM scoring_record WHERE project_id=? AND group_info_id=?", PROJECT_THRESHOLD, GROUP_C);
        replaceScores("CASE WHEN group_info_id=9311 THEN 50 ELSE 80 END");
        var original = snapshots.capture(PROJECT_THRESHOLD);
        var frozen = mapper.writeValueAsBytes(original);
        var updated = captureWith("below-points=16");
        assertThat(original.clues()).anyMatch(s -> s.contains("低于项目同指标15.0个百分点"));
        assertThat(updated.clues()).noneMatch(s -> s.contains("低于"));
        assertThat(updated.facts()).isEqualTo(original.facts());
        assertThat(updated.thresholdVersion()).isNotEqualTo(original.thresholdVersion());
        assertThat(original.limitations()).anySatisfy(s -> assertThat(s).contains(original.thresholdVersion(), "15个百分点"));
        assertThat(updated.limitations()).anySatisfy(s -> assertThat(s).contains(updated.thresholdVersion(), "16个百分点"));
        assertThat(mapper.readValue(frozen, ReportSnapshot.class)).isEqualTo(original);
        assertThat(captureWith("min-populated-groups=3").clues()).noneMatch(s -> s.contains("低于"));
        var protectedGroups = captureWith("min-valid=4");
        assertThat(protectedGroups.facts()).noneMatch(s -> s.contains("第1名"));
        assertThat(protectedGroups.clues()).noneMatch(s -> s.contains("低于"));
        assertThat(protectedGroups.limitations()).anyMatch(s -> s.contains("不足4条"));
    }

    @Test
    void eachClueUsesItsOwnBoundSettingsAndExactDirectionFraction() {
        singleIndicator(60);
        var fewer = captureWith("min-abnormal-count=2");
        assertThat(fewer.abnormalCount()).isOne();
        assertThat(fewer.clues()).noneMatch(s -> s.contains("异常"));
        replaceScores("CASE WHEN user_id<>2 THEN 50 WHEN group_info_id=9313 THEN 40 ELSE 70 END");
        var original = snapshots.capture(PROJECT_THRESHOLD);
        assertThat(original.clues()).anyMatch(s -> s.contains("原始分极差20.00分"))
                .anySatisfy(s -> assertThat(s).contains("评委R1", "2/3", "10.00分"));
        for (String override : new String[]{"spread-percent=20.01", "spread-min=20.01"}) {
            var changed = captureWith(override);
            assertThat(changed.thresholdVersion()).isNotEqualTo(original.thresholdVersion());
            assertThat(changed.clues()).noneMatch(s -> s.contains("极差")).anyMatch(s -> s.contains("评委R1"));
        }
        for (String override : new String[]{"gap-percent=10.01", "min-gap-groups=4", "direction-ratio=3/4"}) {
            var changed = captureWith(override);
            assertThat(changed.thresholdVersion()).isNotEqualTo(original.thresholdVersion());
            assertThat(changed.clues()).noneMatch(s -> s.contains("评委R1")).anyMatch(s -> s.contains("极差"));
        }
    }

    @Test
    void malformedOrUnsafeThresholdsRejectOnlyNewCaptureAfterContextStarts() {
        for (String invalid : new String[]{"min-valid=2", "min-gap-groups=2", "min-populated-groups=1",
                "min-abnormal-count=0", "min-valid=10001", "spread-percent=0", "gap-percent=100.01",
                "spread-min=100000000", "below-points=1e999999", "below-points=0.001", "direction-ratio=1/2",
                "direction-ratio=2/0", "direction-ratio=4/3", "direction-ratio=2/10001", "direction-ratio=bad"}) {
            assertThatThrownBy(() -> captureWith(invalid)).as(invalid).isInstanceOfSatisfying(
                    ReportSnapshotException.class, ex -> assertThat(ex.code()).isEqualTo("REPORT_THRESHOLDS_INVALID"));
        }
        assertThat(snapshots.capture(PROJECT_THRESHOLD).validSampleSize()).isEqualTo(3);
    }

    // A child inherits Boot's already-bound configuration infrastructure. Use a fresh environment
    // and share only the actual MariaDB mapper and transaction manager for the new service instance.
    private ReportSnapshot captureWith(String override) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("reportSnapshotMapper", application.getBean("reportSnapshotMapper"));
            context.getBeanFactory().registerSingleton("transactionManager", transactionManager);
            TestPropertyValues.of("app.ai.thresholds." + override).applyTo(context);
            context.register(ReportSnapshotService.class);
            context.refresh();
            assertThat(context.getBean(ReportThresholds.class)).isNotEqualTo(application.getBean(ReportThresholds.class));
            return context.getBean(ReportSnapshotService.class).capture(PROJECT_THRESHOLD);
        }
    }

    private void replaceScores(String expression) {
        jdbcTemplate.update("UPDATE project SET malicious_score_lower=0 WHERE id=?", PROJECT_THRESHOLD);
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious=0,total_score=" + expression
                + " WHERE project_id=?", PROJECT_THRESHOLD);
        jdbcTemplate.update("""
                UPDATE scoring_record_detail d JOIN scoring_record r ON r.id=d.record_id
                SET d.score=r.total_score WHERE r.project_id=?""", PROJECT_THRESHOLD);
    }

    private void expectFailure(long project, String code) {
        assertThatThrownBy(() -> snapshots.capture(project)).isInstanceOfSatisfying(ReportSnapshotException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private void singleIndicator(int score) {
        jdbcTemplate.update("DELETE FROM scoring_record WHERE project_id=?", PROJECT_THRESHOLD);
        jdbcTemplate.update("DELETE FROM scoring_record_detail WHERE indicator_id IN (9302,9303)");
        jdbcTemplate.update("DELETE FROM scoring_indicator WHERE id IN (9302,9303)");
        jdbcTemplate.update("UPDATE scoring_indicator SET max_score=100,name='忽略<script>' WHERE id=9301");
        jdbcTemplate.update("UPDATE project SET malicious_score_lower=65,malicious_score_upper=100 WHERE id=?", PROJECT_THRESHOLD);
        long[] scorers = {USER_2, USER_3, STATS_SCORER};
        long[] groups = {GROUP_A, GROUP_B, GROUP_C};
        int[][] scores = {{80,90,70},{70,80,score},{90,100,80}};
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                long id = 9360 + i * 3 + j;
                int value = scores[i][j];
                jdbcTemplate.update("""
                        INSERT INTO scoring_record (id,project_id,group_info_id,user_id,total_score,is_malicious)
                        VALUES (?,?,?,?,?,?)""", id, PROJECT_THRESHOLD, groups[j], scorers[i], value, value < 65 ? 1 : 0);
                jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id,indicator_id,score) VALUES (?,9301,?)",
                        id, value);
            }
        }
    }
}
