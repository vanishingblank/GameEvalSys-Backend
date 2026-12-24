package com.eval.gameeval.integration.ai;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.service.review.PeerReviewFacts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql({"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
class PeerReviewFactsIntegrationTest extends BaseIntegrationTest {
    private static final long GROUP = 9007199254740992L;
    private static final long OTHER_GROUP = 9007199254740993L;

    @Autowired
    private PeerReviewFacts facts;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void readsOnlyCurrentEligibleSubmittedScoresAndInvalidatesChangedSources() {
        jdbc.update("""
                INSERT INTO project_group_info (id, name)
                VALUES (?, 'synthetic target group'), (?, 'synthetic other group')
                """, GROUP, OTHER_GROUP);
        jdbc.update("""
                INSERT INTO project_group (project_id, group_info_id)
                VALUES (9001, ?), (9001, ?), (9002, ?)
                """, GROUP, OTHER_GROUP, GROUP);
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> facts.read(2, 9001, GROUP))
                .matches(error -> error.getCode() == 404);

        jdbc.update("INSERT INTO project_peer_roster (project_id, revision) VALUES (9001, 1), (9002, 1)");
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> facts.read(3, 9001, GROUP))
                .matches(error -> error.getCode() == 403);
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> facts.read(2, 9002, OTHER_GROUP))
                .matches(error -> error.getCode() == 404);
        assertThat(facts.read(1, 9001, GROUP).count()).isEqualTo(0);
        assertThat(facts.read(1, 9001, GROUP).facts()).isEmpty();

        jdbc.update("""
                INSERT INTO sys_user (id, username, password, name, role, is_enabled)
                VALUES (5101, 'peer_review_active', 'synthetic', 'synthetic reviewer', 'normal', 1),
                       (5102, 'peer_review_disabled', 'synthetic', 'synthetic disabled reviewer', 'normal', 0)
                """);
        jdbc.update("""
                INSERT INTO project_scorer (project_id, user_id)
                VALUES (9001, 4), (9001, 5101), (9001, 5102)
                """);
        jdbc.update("""
                INSERT INTO project_peer_member (project_id, user_id, group_info_id, review_only)
                VALUES (9001, 3, ?, 0), (9001, 4, ?, 0), (9001, 5101, NULL, 1),
                       (9001, 5102, ?, 0), (9002, 3, NULL, 1)
                """, GROUP, OTHER_GROUP, OTHER_GROUP);
        jdbc.update("""
                INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score)
                VALUES (5101, 9001, ?, 4, 0), (5102, 9001, ?, 5101, 7.25),
                       (5103, 9001, ?, 3, 444), (5104, 9001, ?, 5102, 555), (5105, 9001, ?, 2, 666),
                       (5106, 9001, ?, 3, 777), (5107, 9002, ?, 3, 888)
                """, GROUP, GROUP, GROUP, GROUP, GROUP, OTHER_GROUP, GROUP);
        jdbc.update("""
                INSERT INTO scoring_record_detail (record_id, indicator_id, score)
                VALUES (5101, 9001, 0), (5101, 9002, 0), (5102, 9001, 3.25), (5102, 9002, 4)
                """);

        var pending = facts.read(2, 9001, GROUP);
        assertThat(pending.closed()).isFalse();
        assertThat(pending.facts()).isEmpty();
        assertThat(pending.version()).isNull();
        assertThat(pending.count()).isZero();
        jdbc.update("UPDATE project SET end_date='2021-01-01 00:00:00' WHERE id IN (9001,9002)");
        var original = facts.read(2, 9001, GROUP);
        assertThat(original.closed()).isTrue();
        assertThat(original.count()).isEqualTo(2);
        assertThat(original.version()).matches("[0-9a-f]{64}");
        assertThat(facts.read(2, 9001, GROUP).version()).isEqualTo(original.version());
        assertThat(original.facts()).extracting(PeerReviewFacts.Fact::key)
                .containsExactly("sample-size", "total-score-range", "distinct-total-scores", "standard-limitation");
        assertThat(original.facts().toString())
                .contains("7.25", "极差", "2 个不同的总分值")
                .doesNotContain("444", "555", "666", "777", "888", "5101", "synthetic");
        assertThat(facts.read(2, 9001, OTHER_GROUP).count()).isEqualTo(1);
        assertThat(facts.read(2, 9002, GROUP).count()).isEqualTo(1);

        jdbc.update("UPDATE scoring_record SET total_score=8.50 WHERE id=5102");
        jdbc.update("UPDATE scoring_record_detail SET score=5.25 WHERE record_id=5102 AND indicator_id=9001");
        var resubmitted = facts.read(2, 9001, GROUP);
        assertThat(resubmitted.count()).isEqualTo(2);
        assertThat(resubmitted.version()).isNotEqualTo(original.version());
        assertThat(resubmitted.facts().toString()).contains("8.5");

        jdbc.update("UPDATE scoring_record_detail SET score=5 WHERE record_id=5102 AND indicator_id=9001");
        var revisedDetail = facts.read(2, 9001, GROUP);
        assertThat(revisedDetail.version()).isNotEqualTo(resubmitted.version());

        jdbc.update("UPDATE scoring_indicator SET description='synthetic revised rubric' WHERE id=9001");
        var revisedStandard = facts.read(2, 9001, GROUP);
        assertThat(revisedStandard.version()).isNotEqualTo(revisedDetail.version());
        assertThat(revisedStandard.facts().toString()).doesNotContain("synthetic revised rubric");

        jdbc.update("UPDATE sys_user SET is_enabled=0 WHERE id=5101");
        var revokedScorer = facts.read(2, 9001, GROUP);
        assertThat(revokedScorer.count()).isEqualTo(1);
        assertThat(revokedScorer.version()).isNotEqualTo(revisedStandard.version());

        jdbc.update("UPDATE project SET end_date='2020-01-01 00:00:00' WHERE id=9001");
        var closed = facts.read(2, 9001, GROUP);
        assertThat(closed.closed()).isEqualTo(true);
        assertThat(closed.version()).isNotEqualTo(revokedScorer.version());

        jdbc.update("UPDATE sys_user SET role='normal' WHERE id=2");
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> facts.read(2, 9001, GROUP))
                .matches(error -> error.getCode() == 403);
    }
}
