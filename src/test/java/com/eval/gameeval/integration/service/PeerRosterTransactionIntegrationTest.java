package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.util.RedisKeyUtil;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PeerRosterTransactionIntegrationTest extends BaseAuthWebIntegrationTest {
    // 方法级夹具覆盖基类的事务内认证夹具。这里需要真实提交和独立清理。
    @Retention(RetentionPolicy.RUNTIME)
    @Test
    @Sql(scripts = {"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"},
            statements = "INSERT INTO project_group(project_id,group_info_id) VALUES(9001,9002)")
    @Sql(statements = "DELETE FROM project_peer_roster WHERE project_id=9001",
            executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    @Sql(scripts = "classpath:db/scoring-fixtures-cleanup.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    private @interface RosterTransactionTest {}

    private static final String URL = "/projects/9001/peer-roster";
    private static final Map<String, Object> ENABLE = Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(
            Map.of("userId", "2", "groupId", "9001"), Map.of("userId", "3", "groupId", "9002")));

    @Resource
    private PlatformTransactionManager transactionManager;
    @Resource
    private JdbcTemplate jdbc;

    @RosterTransactionTest
    void commitInvalidatesEveryAffectedUserAndRollbackPreservesRowsAndCaches() throws Exception {
        String token = login(ADMIN).token();
        var keys = List.of(RedisKeyUtil.buildProjectDetailKey(9001L), RedisKeyUtil.buildProjectGroupsKey(9001L),
                RedisKeyUtil.buildAuthorizedProjectsKey(2L, 1, 10), RedisKeyUtil.buildAuthorizedProjectsKey(3L, 1, 10),
                RedisKeyUtil.buildScoringOverviewKey(2L), RedisKeyUtil.buildScoringOverviewKey(3L),
                RedisKeyUtil.buildScoringRecordPageKey(9001L, 2L, null, 1, 10),
                RedisKeyUtil.buildScoringRecordPageKey(9001L, 3L, null, 1, 10));
        keys.forEach(key -> redisTemplate.opsForValue().set(key, "before"));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            try {
                assertHttpStatusAndBodyCode(performPutJson(URL, token, ENABLE), 200, 200);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            assertThat(rowCount()).isEqualTo(2);
            keys.forEach(key -> assertThat(redisTemplate.hasKey(key)).as(key).isTrue());
            status.setRollbackOnly();
        });
        assertThat(rowCount()).isZero();
        keys.forEach(key -> assertThat(redisTemplate.hasKey(key)).as(key).isTrue());

        assertHttpStatusAndBodyCode(performPutJson(URL, token, ENABLE), 200, 200);
        assertThat(rowCount()).isEqualTo(2);
        keys.forEach(key -> assertThat(redisTemplate.hasKey(key)).as(key).isFalse());
    }

    @RosterTransactionTest
    void scoreCommittedAfterAnEarlierReadViewStillPreventsEnabling() throws Exception {
        String token = login(ADMIN).token();
        var writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            // 先建立旧快照，再用独立连接提交首条评分。普通快照读仍然看不到该评分。
            String scores = "SELECT COUNT(*) FROM scoring_record WHERE project_id=9001";
            assertThat(jdbc.queryForObject(scores, Integer.class)).isZero();
            writer.executeWithoutResult(tx -> jdbc.update("""
                    INSERT INTO scoring_record(project_id,group_info_id,user_id,total_score) VALUES(9001,9001,2,20)
                    """));
            assertThat(jdbc.queryForObject(scores, Integer.class)).isZero();
            try {
                assertHttpStatusAndBodyCode(performPutJson(URL, token, ENABLE), 200, 409);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            status.setRollbackOnly();
        });
        assertThat(rowCount()).isZero();
    }

    @RosterTransactionTest
    void rosterRelatedEditsExposeRetryableProjectLockConflicts() throws Exception {
        String admin = login(ADMIN).token();
        try (var holder = jdbc.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (var statement = holder.createStatement()) {
                try (var locked = statement.executeQuery("SELECT id FROM project WHERE id=9001 FOR UPDATE")) {
                    assertThat(locked.next()).isTrue();
                }
                for (boolean editProject : List.of(true, false)) {
                    new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                        Integer original = jdbc.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
                        jdbc.execute("SET SESSION innodb_lock_wait_timeout=1");
                        try {
                            var result = editProject
                                    ? performPutJson("/projects/9001", admin, Map.of("name", "不应生效"))
                                    : performPostJson("/groups/9002/add-to-project", admin,
                                            Map.of("groupId", "9002", "projectId", "9001"));
                            assertHttpStatusAndBodyCode(result, 200, 409);
                            assertThat(readJson(result).required("retryable").booleanValue()).isTrue();
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        } finally {
                            jdbc.execute("SET SESSION innodb_lock_wait_timeout=" + original);
                            tx.setRollbackOnly();
                        }
                    });
                }
            } finally {
                holder.rollback();
            }
        }
    }

    @RosterTransactionTest
    void invalidScorerForeignKeyIsNotRetryable() throws Exception {
        var response = performPutJson("/projects/9001", login(ADMIN).token(),
                Map.of("name", "不应生效", "scorerIds", List.of("9000000000000")));
        assertHttpStatusAndBodyCode(response, 500, 500);
        assertThat(readJson(response).required("retryable").booleanValue()).isFalse();
        assertThat(jdbc.queryForObject("SELECT name FROM project WHERE id=9001", String.class))
                .isEqualTo("评分测试项目-阈值规则");
    }

    @RosterTransactionTest
    void competingFirstScoreAndEnableCannotCommitAnOwnTeamScoreInPeerMode() throws Exception {
        String admin = login(ADMIN).token();
        String scorer = login(SCORER).token();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var body = Map.of("projectId", "9001", "groupId", "9002", "scores", List.of(
                Map.of("indicatorId", "9001", "score", 5), Map.of("indicatorId", "9002", "score", 10),
                Map.of("indicatorId", "9003", "score", 4)));
        try {
            var roster = pool.submit(() -> saveAfter(start, admin));
            var score = pool.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return performPostJson("/scoring/records", scorer, body);
            });
            start.countDown();
            var saved = roster.get(15, TimeUnit.SECONDS);
            var scored = score.get(15, TimeUnit.SECONDS);
            boolean enabled = rowCount() == 2;
            assertHttpStatusAndBodyCode(saved, 200, enabled ? 200 : 409);
            assertHttpStatusAndBodyCode(scored, 200, enabled ? 403 : 200);
            assertThat(rowCount()).isEqualTo(enabled ? 2 : 0);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scoring_record WHERE project_id=9001", Integer.class))
                    .isEqualTo(enabled ? 0 : 1);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM scoring_record_detail d JOIN scoring_record sr ON sr.id=d.record_id
                    WHERE sr.project_id=9001 AND sr.user_id=3 AND sr.group_info_id=9002
                    """, Integer.class)).isEqualTo(enabled ? 0 : 3);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @RosterTransactionTest
    void twoAdminsSavingTheSameRevisionProduceOneCommittedRoster() throws Exception {
        String admin = login(ADMIN).token();
        String superAdmin = login(SUPER_ADMIN).token();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> saveAfter(start, admin));
            var second = pool.submit(() -> saveAfter(start, superAdmin));
            start.countDown();
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertThat(a.getResponse().getStatus()).isEqualTo(200);
            assertThat(b.getResponse().getStatus()).isEqualTo(200);
            assertThat(List.of(readJson(a).required("code").intValue(), readJson(b).required("code").intValue()))
                    .containsExactlyInAnyOrder(200, 409);
            assertThat(rowCount()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT revision FROM project_peer_roster WHERE project_id=9001", Long.class))
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private MvcResult saveAfter(CountDownLatch start, String token) throws Exception {
        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
        return performPutJson(URL, token, ENABLE);
    }

    private int rowCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_member WHERE project_id=9001", Integer.class);
    }
}
