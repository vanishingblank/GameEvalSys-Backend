package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.models.DTO.Group.GroupAddToProjectDTO;
import com.eval.gameeval.models.DTO.Project.ProjectQueryDTO;
import com.eval.gameeval.models.DTO.Project.ProjectUpdateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordQueryDTO;
import com.eval.gameeval.models.VO.GroupVO;
import com.eval.gameeval.models.VO.ProjectVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.service.IGroupService;
import com.eval.gameeval.service.IProjectService;
import com.eval.gameeval.service.IProjectStatisticsService;
import com.eval.gameeval.service.IScoringRecordService;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 真实 MariaDB + Redis，沿用评分夹具。2 是管理员，3 是 scorer，4 是 normal。 */
@Sql({"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
class PeerScoringIntegrationTest extends BaseIntegrationTest {
    private static final long PROJECT = 9001L;
    private static final long A = 9001L;
    private static final long B = 9002L;

    @Resource JdbcTemplate jdbc;
    @Resource PlatformTransactionManager transactions;
    @Resource IProjectService projects;
    @Resource IGroupService groups;
    @Resource IScoringRecordService scores;
    @Resource IProjectStatisticsService statistics;
    @Resource ProjectCacheUtil projectCache;
    @Resource ScoringRecordCacheUtil recordsCache;
    @Resource ScoringOverviewCacheUtil overviewCache;

    @BeforeEach
    void addSecondGroupAndStudent() {
        clearCaches();
        jdbc.update("INSERT INTO project_group(project_id, group_info_id) VALUES (?, ?)", PROJECT, B);
        jdbc.update("INSERT INTO project_scorer(project_id, user_id) VALUES (?, 4)", PROJECT);
    }

    @AfterEach
    void clearCaches() {
        projectCache.clearProjectGroupsCache(PROJECT);
        projectCache.clearProjectDetailCache(PROJECT);
        for (long user : List.of(2L, 3L, 4L)) {
            projectCache.clearAuthorizedProjectsCache(user);
            recordsCache.clearUserProjectRecordsCache(PROJECT, user);
            overviewCache.clearUserOverviewCache(user);
        }
    }

    private void enablePeers() {
        jdbc.update("INSERT INTO project_peer_roster(project_id, revision) VALUES (?, 1)", PROJECT);
        jdbc.update("""
                INSERT INTO project_peer_member(project_id,user_id,group_info_id)
                VALUES (9001,2,9002),(9001,3,9001),(9001,4,9001)
                """);
    }

    @Test
    void hotLegacyAndAdminCachesDoNotBroadenOrNarrowOtherScorersTargets() {
        assertThat(groupIds(1)).containsExactlyInAnyOrder(A, B);
        assertThat(projects.getProjectDetail(2L, PROJECT).getData().getScorerIds()).containsExactlyInAnyOrder(2L, 3L, 4L);
        assertThat(authorized(4).getGroupIds()).containsExactlyInAnyOrder(A, B);

        enablePeers();
        assertThat(groupIds(4)).containsExactly(B);
        assertThat(groupIds(2)).containsExactly(A);
        assertThat(groupIds(1)).containsExactlyInAnyOrder(A, B);
        assertThat(groupIds(3)).containsExactly(B);
        assertThat(authorized(4).getGroupIds()).containsExactly(B);
        assertThat(authorized(4).getScorerIds()).doesNotContain(2L, 3L);
        assertThat(authorized(2).getGroupIds()).containsExactly(A);
        var detail = projects.getProjectDetail(3L, PROJECT).getData();
        assertThat(detail.getGroupIds()).containsExactly(B);
        assertThat(detail.getScorerIds()).doesNotContain(2L, 4L);
        assertThat(projects.getProjectDetail(2L, PROJECT).getData().getGroupIds()).containsExactlyInAnyOrder(A, B);
    }

    @Test
    void explicitReviewOnlyMemberScoresEveryGroupWithoutSharingTeamTargets() {
        enablePeers();
        jdbc.update("UPDATE project_peer_member SET group_info_id=NULL, review_only=1 WHERE project_id=? AND user_id=4", PROJECT);
        assertThat(groupIds(3)).containsExactly(B);
        assertThat(groupIds(4)).containsExactlyInAnyOrder(A, B);
        assertThat(authorized(4).getGroupIds()).containsExactlyInAnyOrder(A, B);
        assertThat(authorized(4).getScorerIds()).doesNotContain(2L, 3L);
        assertThat(projects.getProjectDetail(4L, PROJECT).getData().getGroupIds()).containsExactlyInAnyOrder(A, B);
        assertThat(scores.submitScore(4L, request(A, 7)).getCode()).isEqualTo(200);
        assertThat(statistics.getScoringOverview(4L).getData().getPendingProjects()).isOne();
        assertThat(scores.submitScore(4L, request(B, 8)).getCode()).isEqualTo(200);
        assertThat(statistics.getScoringOverview(4L).getData().getCompletedProjects()).isOne();
        assertThat(scores.getUserProjectRecords(4L, PROJECT, null).getData().getTotal()).isEqualTo(2);
    }

    @Test
    void selfScoreAndAdminSelfScoreAreRejectedBeforeAnyWrite() {
        enablePeers();
        assertForbidden(3, A);
        assertForbidden(2, B);
        assertForbidden(1, B);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scoring_record WHERE project_id=?", Long.class, PROJECT)).isZero();
    }

    @Test
    void teamMatesSubmitAndReviseIndependentlyAndCompletionExcludesOwnGroup() {
        enablePeers();
        assertThat(statistics.getScoringOverview(4L).getData().getPendingProjects()).isOne();
        var first = scores.submitScore(4L, request(B, 7)).getData();
        assertThat(scores.submitScore(3L, request(B, 5)).getData().getId()).isNotEqualTo(first.getId());
        assertThat(scores.submitScore(4L, request(B, 8)).getData().getId()).isEqualTo(first.getId());
        assertThat(scores.getScoreRecord(4L, query(B)).getData().getTotalScore()).isEqualByComparingTo("20");
        assertThat(scores.getScoreRecord(3L, query(B)).getData().getTotalScore()).isEqualByComparingTo("17");
        var page = scores.getUserProjectRecords(4L, PROJECT, null).getData();
        assertThat(page.getTotal()).isOne();
        assertThat(page.getList()).extracting(ScoringRecordVO::getUserId).containsExactly(4L);
        var overview = statistics.getScoringOverview(4L).getData();
        assertThat(overview.getCompletedProjects()).isOne();
        assertThat(overview.getPendingProjects()).isZero();
    }

    @Test
    void legacyManagementCannotReplaceRosterRelationsOrDeleteScoresOnUnchangedEdit() {
        enablePeers();
        var score = scores.submitScore(4L, request(B, 7)).getData();
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO()
                .setName("不应写入").setScorerIds(List.of(2L, 3L))).getCode()).isEqualTo(400);
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO().setGroupIds(List.of(A))).getCode()).isEqualTo(400);
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO().setGroupIds(List.of(A, A))).getCode()).isEqualTo(400);
        jdbc.update("INSERT INTO project_group_info(id,name) VALUES (9099,'额外小组')");
        assertThat(groups.addGroupToProject(2L,
                new GroupAddToProjectDTO().setGroupId(9099L).setProjectId(PROJECT)).getCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=?", String.class, PROJECT)).isEqualTo("评分测试项目-阈值规则");
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO().setName("保留评分")
                .setGroupIds(List.of(B, A)).setScorerIds(List.of(4L, 2L, 3L))).getCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=?", String.class, PROJECT)).isEqualTo("保留评分");
        assertThat(scores.getScoreRecord(4L, query(B)).getData().getId()).isEqualTo(score.getId());
    }

    @Test
    void ordinaryProjectStillAllowsAllGroupsAndAnUnchangedSelectionPreservesItsScores() {
        assertThat(groupIds(4)).containsExactlyInAnyOrder(A, B);
        var self = scores.submitScore(4L, request(A, 8)).getData();
        assertThat(scores.submitScore(4L, request(B, 7)).getCode()).isEqualTo(200);
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO().setName("原项目")
                .setGroupIds(List.of(B, A)).setScorerIds(List.of(3L, 2L, 4L))).getCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scoring_record WHERE project_id=?", Long.class, PROJECT))
                .isEqualTo(2L);
        assertThat(scores.getScoreRecord(4L, query(A)).getData().getId()).isEqualTo(self.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_roster WHERE project_id=?", Long.class, PROJECT))
                .isZero();
    }

    @Test
    void ordinaryEditAddsAndRemovesUnscoredGroupsWithoutTouchingScores() {
        var score = scores.submitScore(4L, request(A, 8)).getData();
        var details = jdbc.queryForList("SELECT id, indicator_id, score FROM scoring_record_detail WHERE record_id=? ORDER BY id",
                score.getId());
        assertThat(details).hasSize(3);
        jdbc.update("INSERT INTO project_group_info(id,name) VALUES (9099,'普通项目新增小组')");
        assertThat(projects.updateProject(2L, PROJECT,
                new ProjectUpdateDTO().setGroupIds(List.of(A, B, 9099L))).getCode()).isEqualTo(200);
        assertThat(relatedGroups()).containsExactlyInAnyOrder(A, B, 9099L);
        assertThat(jdbc.queryForList("SELECT id FROM scoring_record WHERE project_id=?", Long.class, PROJECT))
                .containsExactly(score.getId());

        assertThat(projects.updateProject(2L, PROJECT,
                new ProjectUpdateDTO().setGroupIds(List.of(A, 9099L))).getCode()).isEqualTo(200);
        assertThat(relatedGroups()).containsExactlyInAnyOrder(A, 9099L);
        assertThat(scores.getScoreRecord(4L, query(A)).getData().getId()).isEqualTo(score.getId());
        assertThat(jdbc.queryForList("SELECT id, indicator_id, score FROM scoring_record_detail WHERE record_id=? ORDER BY id",
                score.getId())).isEqualTo(details);
    }

    @Test
    void ordinaryEditRejectsScoredRemoval() {
        var score = scores.submitScore(4L, request(A, 8)).getData();
        assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO()
                .setName("不应写入").setGroupIds(List.of(B))).getCode()).isEqualTo(400);
        assertThat(relatedGroups()).containsExactlyInAnyOrder(A, B);
        assertThat(scores.getScoreRecord(4L, query(A)).getData().getId()).isEqualTo(score.getId());
        assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=?", String.class, PROJECT))
                .isEqualTo("评分测试项目-阈值规则");
    }

    @Test
    void ordinaryEditRejectsInvalidGroupBeforeWriting() {
        for (var invalid : List.of(List.of(A, -1L), List.of(A, A), java.util.Arrays.asList(A, null))) {
            assertThat(projects.updateProject(2L, PROJECT, new ProjectUpdateDTO()
                    .setName("不应写入").setGroupIds(invalid)).getCode()).isEqualTo(400);
            assertThat(relatedGroups()).containsExactlyInAnyOrder(A, B);
            assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=?", String.class, PROJECT))
                    .isEqualTo("评分测试项目-阈值规则");
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Sql({"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
    @Sql(scripts = "classpath:db/scoring-fixtures-cleanup.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    void ordinaryEditRollsBackEarlierWritesOnScorerForeignKeyFailure() {
        // 无效用户触发真实外键错误，检查此前项目和小组关联写入均已回滚。
        assertThatThrownBy(() -> projects.updateProject(2L, PROJECT, new ProjectUpdateDTO()
                .setName("不应写入").setGroupIds(List.of(A)).setScorerIds(List.of(-1L))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(relatedGroups()).containsExactlyInAnyOrder(A, B);
        assertThat(jdbc.queryForList("SELECT user_id FROM project_scorer WHERE project_id=?", Long.class, PROJECT))
                .containsExactlyInAnyOrder(2L, 3L, 4L);
        assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=?", String.class, PROJECT))
                .isEqualTo("评分测试项目-阈值规则");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Sql({"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
    @Sql(scripts = "classpath:db/scoring-fixtures-cleanup.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    void ordinaryEditRefreshesCachedProgressAfterAddGroupCommit() {
        jdbc.update("DELETE FROM project_group WHERE project_id=? AND group_info_id=?", PROJECT, B);
        jdbc.update("INSERT INTO scoring_record(project_id,group_info_id,user_id,total_score) VALUES (?,?,4,20)", PROJECT, A);
        assertThat(groupIds(4)).containsExactly(A);
        assertThat(projects.getProjectDetail(4L, PROJECT).getData().getGroupIds()).containsExactly(A);
        assertThat(statistics.getScoringOverview(4L).getData().getCompletedProjects()).isOne();
        assertThat(authorized(4).getGroupIds()).containsExactly(A);

        var request = new GroupAddToProjectDTO().setProjectId(PROJECT).setGroupId(B);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(groups.addGroupToProject(2L, request).getCode()).isEqualTo(200);
            tx.setRollbackOnly();
        });
        assertThat(relatedGroups()).containsExactly(A);
        assertThat(groupIds(4)).containsExactly(A);

        assertThat(groups.addGroupToProject(2L, request).getCode()).isEqualTo(200);
        var progress = statistics.getScoringOverview(4L).getData();
        assertThat(progress.getPendingProjects()).isOne();
        assertThat(progress.getCompletedProjects()).isZero();
        assertThat(projects.getProjectDetail(4L, PROJECT).getData().getGroupIds()).containsExactlyInAnyOrder(A, B);
        assertThat(groupIds(4)).containsExactlyInAnyOrder(A, B);
        assertThat(authorized(4).getGroupIds()).containsExactlyInAnyOrder(A, B);
    }

    private List<Long> relatedGroups() {
        return jdbc.queryForList("SELECT group_info_id FROM project_group WHERE project_id=?", Long.class, PROJECT);
    }

    @Test
    void revokedAssignmentCannotUseCachedTasksRecordsOrProgress() {
        assertThat(scores.submitScore(4L, request(A, 8)).getCode()).isEqualTo(200);
        assertThat(authorized(4).getGroupIds()).containsExactlyInAnyOrder(A, B);
        assertThat(scores.getUserProjectRecords(4L, PROJECT, null).getData().getTotal()).isOne();
        assertThat(statistics.getScoringOverview(4L).getData().getTotalProjects()).isOne();

        jdbc.update("DELETE FROM project_scorer WHERE project_id=? AND user_id=4", PROJECT);
        assertThat(groups.getProjectGroups(4L, PROJECT, false).getCode()).isEqualTo(403);
        assertThat(projects.getProjectDetail(4L, PROJECT).getCode()).isEqualTo(403);
        assertThat(projects.getAuthorizedProjects(4L, new ProjectQueryDTO().setKeyWords("阈值规则")).getData()
                .getTotal()).isZero();
        assertThat(scores.getUserProjectRecords(4L, PROJECT, null).getCode()).isEqualTo(403);
        assertThat(scores.getScoreRecord(4L, query(A)).getCode()).isEqualTo(404);
        assertThat(statistics.getScoringOverview(4L).getData().getTotalProjects()).isZero();
        assertForbidden(4, A);
    }

    @Test
    void missingMembershipFailsClosedEvenForAssignedUser() {
        enablePeers();
        jdbc.update("DELETE FROM project_peer_member WHERE project_id=? AND user_id=4", PROJECT);
        assertThat(groups.getProjectGroups(4L, PROJECT, false).getCode()).isEqualTo(403);
        assertThat(projects.getProjectDetail(4L, PROJECT).getCode()).isEqualTo(403);
        assertThat(projects.getAuthorizedProjects(4L, null).getData().getTotal()).isZero();
        assertThat(scores.getUserProjectRecords(4L, PROJECT, null).getCode()).isEqualTo(403);
        assertThat(statistics.getScoringOverview(4L).getData().getTotalProjects()).isZero();
        assertForbidden(4, B);
    }

    @Test
    void recordsAndProgressIgnoreAnExistingSelfScoreEvenWithLegacyPageCached() {
        // 注入脏数据，生产名单写接口会拦截已有评分的项目。
        var self = scores.submitScore(4L, request(A, 7)).getData();
        assertThat(scores.getUserProjectRecords(4L, PROJECT, null).getData().getTotal()).isOne();
        enablePeers();
        assertThat(scores.getScoreRecord(4L, query(A)).getCode()).isEqualTo(403);
        var page = scores.getUserProjectRecords(4L, PROJECT, null).getData();
        assertThat(page.getTotal()).isZero();
        assertThat(page.getList()).isEmpty();
        assertThat(statistics.getScoringOverview(4L).getData().getCompletedProjects()).isZero();
        assertForbidden(4, A);
        assertThat(jdbc.queryForObject("SELECT total_score FROM scoring_record WHERE id=?", BigDecimal.class, self.getId()))
                .isEqualByComparingTo("19");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Sql({"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
    @Sql(statements = {"DELETE FROM project_peer_member WHERE project_id=9001",
            "DELETE FROM project_peer_roster WHERE project_id=9001"}, executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    @Sql(scripts = "classpath:db/scoring-fixtures-cleanup.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    void scoringUsesCommittedRosterEvenWhenOuterTransactionAlreadyHasAnOlderSnapshot() {
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_roster WHERE project_id=?",
                    Long.class, PROJECT)).isZero();
            writer.executeWithoutResult(other -> enablePeers());
            assertForbidden(4, A);
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scoring_record WHERE project_id=?", Long.class, PROJECT)).isZero();
    }

    private void assertForbidden(long user, long group) {
        assertThatThrownBy(() -> scores.submitScore(user, request(group, 8)))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(403));
    }

    private List<Long> groupIds(long user) {
        return groups.getProjectGroups(user, PROJECT, false).getData().stream().map(GroupVO::getId).toList();
    }

    private ProjectVO authorized(long user) {
        var page = projects.getAuthorizedProjects(user, new ProjectQueryDTO().setKeyWords("阈值规则")).getData();
        assertThat(page.getTotal()).isOne();
        return page.getList().get(0);
    }

    private ScoringRecordQueryDTO query(long group) {
        return new ScoringRecordQueryDTO().setProjectId(PROJECT).setGroupId(group);
    }

    private ScoringRecordCreateDTO request(long group, int firstScore) {
        return new ScoringRecordCreateDTO().setProjectId(PROJECT).setGroupId(group).setScores(List.of(
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9001L).setScore(BigDecimal.valueOf(firstScore)),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9002L).setScore(BigDecimal.TEN),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9003L).setScore(BigDecimal.valueOf(2))));
    }
}
