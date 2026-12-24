package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest.PeerRosterAssignment;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordQueryDTO;
import com.eval.gameeval.models.VO.GroupVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.service.IGroupService;
import com.eval.gameeval.service.IProjectStatisticsService;
import com.eval.gameeval.service.IScoringRecordService;
import com.eval.gameeval.service.PeerRosterService;
import jakarta.annotation.Resource;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class PeerScoringThreeGroupsIntegrationTest extends BaseIntegrationTest {
    private static final long PROJECT = 9640L;
    private static final long INDICATOR = 9640L;
    private static final long A = 9641L;
    private static final long B = 9642L;
    private static final long C = 9643L;
    private static final long STUDENT = 9641L;
    private static final long TEAMMATE = 9642L;
    private static final long REVIEWER = 9643L;
    private static final long UNASSIGNED = 9644L;

    @Resource JdbcTemplate jdbc;
    @Resource PeerRosterService rosters;
    @Resource IGroupService groups;
    @Resource IScoringRecordService scores;
    @Resource IProjectStatisticsService statistics;

    @Test
    void zeroScoresCompleteThreeGroupTasksAndRevisingPreservesIndependentReviews() {
        createProjectAndEnablePeers();

        assertThat(groups.getProjectGroups(STUDENT, PROJECT, false).getData()).extracting(GroupVO::getId)
                .containsExactlyInAnyOrder(B, C);
        assertThat(groups.getProjectGroups(REVIEWER, PROJECT, false).getData()).extracting(GroupVO::getId)
                .containsExactlyInAnyOrder(A, B, C);
        assertProgress(STUDENT, false);
        assertProgress(REVIEWER, false);

        var original = submit(STUDENT, B, 0);
        assertThat(original.getTotalScore()).isZero();
        assertProgress(STUDENT, false);
        submit(STUDENT, C, 0);
        assertHistory(STUDENT, B, C);
        assertProgress(STUDENT, true);

        var teammateScore = submit(TEAMMATE, B, 5);
        assertThat(teammateScore.getId()).isNotEqualTo(original.getId());
        assertHistory(TEAMMATE, B);
        assertProgress(TEAMMATE, false);

        submit(REVIEWER, A, 6);
        submit(REVIEWER, B, 7);
        assertProgress(REVIEWER, false);
        submit(REVIEWER, C, 0);
        assertHistory(REVIEWER, A, B, C);
        assertProgress(REVIEWER, true);

        assertThat(bReviewers()).isEqualTo(3L);
        var revised = submit(STUDENT, B, 8);
        assertThat(revised.getId()).isEqualTo(original.getId());
        assertThat(bReviewers()).isEqualTo(3L);
        assertHistory(STUDENT, B, C);
        assertProgress(STUDENT, true);
        assertThat(scores.getScoreRecord(TEAMMATE, query(B)).getData().getId()).isEqualTo(teammateScore.getId());

        assertForbidden(STUDENT, A);
        assertForbidden(UNASSIGNED, B);
        assertThat(scores.getScoreRecord(STUDENT, query(A)).getCode()).isEqualTo(403);
        assertThat(scores.getUserProjectRecords(UNASSIGNED, PROJECT, null).getCode()).isEqualTo(403);

        var persisted = jdbc.query("""
                SELECT s.user_id, s.group_info_id, s.total_score, d.indicator_id, d.score
                FROM scoring_record s LEFT JOIN scoring_record_detail d ON d.record_id = s.id
                WHERE s.project_id = ?
                """, (rs, row) -> tuple(rs.getLong("user_id"), rs.getLong("group_info_id"),
                rs.getBigDecimal("total_score"), rs.getLong("indicator_id"), rs.getBigDecimal("score")), PROJECT);
        assertThat(persisted).containsExactlyInAnyOrder(
                persistedScore(STUDENT, B, "8.00"), persistedScore(STUDENT, C, "0.00"),
                persistedScore(TEAMMATE, B, "5.00"),
                persistedScore(REVIEWER, A, "6.00"), persistedScore(REVIEWER, B, "7.00"),
                persistedScore(REVIEWER, C, "0.00"));
    }

    private void createProjectAndEnablePeers() {
        jdbc.update("""
                INSERT INTO sys_user(id, username, password, name, role) VALUES
                    (9641, 'peer_three_a1', 'unused', '合成一班学生一', 'scorer'),
                    (9642, 'peer_three_a2', 'unused', '合成一班学生二', 'scorer'),
                    (9643, 'peer_three_reviewer', 'unused', '合成二班评审', 'scorer'),
                    (9644, 'peer_three_unassigned', 'unused', '合成未授权用户', 'scorer')
                """);
        jdbc.update("INSERT INTO scoring_standard(id, creator_id, name) VALUES (9640, 2, '三组互评标准')");
        jdbc.update("""
                INSERT INTO scoring_indicator(id, standard_id, name, min_score, max_score)
                VALUES (9640, 9640, '允许零分', 0, 10)
                """);
        jdbc.update("""
                INSERT INTO project(id, name, start_date, end_date, status, standard_id, creator_id,
                                    malicious_rule_type, malicious_score_lower, malicious_score_upper)
                VALUES (9640, '三组互评验收', NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY,
                        'ongoing', 9640, 2, 'THRESHOLD', 0, 10)
                """);
        jdbc.update("INSERT INTO project_group_info(id, name) VALUES (9641, 'A'), (9642, 'B'), (9643, 'C')");
        jdbc.update("INSERT INTO project_group(project_id, group_info_id) VALUES (9640, 9641), (9640, 9642), (9640, 9643)");
        jdbc.update("INSERT INTO project_scorer(project_id, user_id) VALUES (9640, 9641), (9640, 9642), (9640, 9643)");

        var original = SecurityContextHolder.getContext();
        var admin = SecurityContextHolder.createEmptyContext();
        admin.setAuthentication(new UsernamePasswordAuthenticationToken(2L, null, List.of()));
        SecurityContextHolder.setContext(admin);
        try {
            var roster = rosters.save(PROJECT, new PeerRosterRequest("0", List.of("9641", "9642", "9643"), List.of(
                    new PeerRosterAssignment(Long.toString(STUDENT), Long.toString(A), false),
                    new PeerRosterAssignment(Long.toString(TEAMMATE), Long.toString(A), false),
                    new PeerRosterAssignment(Long.toString(REVIEWER), null, true))));
            assertThat(roster.enabled()).isTrue();
        } finally {
            SecurityContextHolder.setContext(original);
        }
    }

    private ScoringRecordVO submit(long user, long group, int score) {
        var result = scores.submitScore(user, request(group, score));
        assertThat(result.getCode()).isEqualTo(200);
        return result.getData();
    }

    private Long bReviewers() {
        return jdbc.queryForObject("""
                SELECT COUNT(DISTINCT user_id) FROM scoring_record WHERE project_id = ? AND group_info_id = ?
                """, Long.class, PROJECT, B);
    }

    private void assertHistory(long user, Long... ratedGroups) {
        var response = scores.getUserProjectRecords(user, PROJECT, null);
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotal()).isEqualTo((long) ratedGroups.length);
        assertThat(response.getData().getList()).extracting(ScoringRecordVO::getGroupId)
                .containsExactlyInAnyOrder(ratedGroups);
    }

    private void assertProgress(long user, boolean complete) {
        var response = statistics.getScoringOverview(user);
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalProjects()).isOne();
        assertThat(response.getData().getCompletedProjects()).isEqualTo(complete ? 1L : 0L);
        assertThat(response.getData().getPendingProjects()).isEqualTo(complete ? 0L : 1L);
    }

    private void assertForbidden(long user, long group) {
        assertThatThrownBy(() -> scores.submitScore(user, request(group, 9)))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(403));
    }

    private ScoringRecordQueryDTO query(long group) {
        return new ScoringRecordQueryDTO().setProjectId(PROJECT).setGroupId(group);
    }

    private ScoringRecordCreateDTO request(long group, int score) {
        return new ScoringRecordCreateDTO().setProjectId(PROJECT).setGroupId(group).setScores(List.of(
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR).setScore(BigDecimal.valueOf(score))));
    }

    private Tuple persistedScore(long user, long group, String value) {
        var score = new BigDecimal(value);
        return tuple(user, group, score, INDICATOR, score);
    }
}
