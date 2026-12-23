package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B04（Issue #29）评分并发与幂等集成测试（真实 MariaDB，多线程真实事务，非测试事务）。
 *
 * <p>并发规则：</p>
 * <ul>
 *   <li>同一用户并发首次提交：由 {@code project_group} 行锁串行化 + 唯一键
 *       {@code uk_project_group_user} 兜底，最终仅 1 条主记录，主记录与明细来自同一次提交。</li>
 *   <li>同一用户并发修改：同一把行锁串行化，最后提交者生效（last-write-wins），
 *       不产生部分写入，主记录总分恒等于明细之和。</li>
 *   <li>不同用户并发提交：互不覆盖，各自 1 条记录。</li>
 *   <li>重复网络请求/重试：同一请求幂等 upsert，不产生重复记录或明细异常。</li>
 * </ul>
 */
@DisplayName("B04 评分并发与幂等集成测试")
class ScoringRecordConcurrencyIntegrationTest extends AbstractScoringIntegrationTest {

    private static final int THREADS = 4;
    private static final int ROUNDS = 3;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    @Test
    @DisplayName("B04-IT-01: 同一用户并发首次提交（3 轮 × 4 线程）→ 仅 1 条记录，主记录与明细来自同一次提交")
    void concurrentFirstSubmitShouldProduceSingleConsistentRecord() throws Exception {
        List<Map<Long, BigDecimal>> payloads = distinctPayloads();

        for (int round = 0; round < ROUNDS; round++) {
            deleteRecord(PROJECT_THRESHOLD, SCORER_USER_ID);

            List<ResponseVO<ScoringRecordVO>> responses = runConcurrently(THREADS, index ->
                    scoringRecordService.submitScore(SCORER_USER_ID,
                            requestFromPayload(PROJECT_THRESHOLD, payloads.get(index))));

            verifySingleConsistentRecord(PROJECT_THRESHOLD, SCORER_USER_ID, responses, payloads);
        }
    }

    @Test
    @DisplayName("B04-IT-02: 同一用户并发修改已有评分（3 轮 × 4 线程）→ 仅 1 条记录，无部分写入")
    void concurrentUpdateShouldProduceSingleConsistentRecord() throws Exception {
        List<Map<Long, BigDecimal>> payloads = distinctPayloads();

        ResponseVO<ScoringRecordVO> initial = scoringRecordService.submitScore(
                SCORER_USER_ID, requestFromPayload(PROJECT_THRESHOLD, payloads.get(0)));
        assertThat(initial.getCode()).isEqualTo(200);
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);

        for (int round = 0; round < ROUNDS; round++) {
            List<ResponseVO<ScoringRecordVO>> responses = runConcurrently(THREADS, index ->
                    scoringRecordService.submitScore(SCORER_USER_ID,
                            requestFromPayload(PROJECT_THRESHOLD, payloads.get(index))));

            verifySingleConsistentRecord(PROJECT_THRESHOLD, SCORER_USER_ID, responses, payloads);
        }
    }

    @Test
    @DisplayName("B04-IT-03: 不同评分用户并发首次提交 → 各自 1 条记录，互不覆盖")
    void concurrentFirstSubmitByDifferentUsersShouldNotOverwriteEachOther() throws Exception {
        List<Map<Long, BigDecimal>> payloads = distinctPayloads();
        // 线程 0、2 用评分用户 3；线程 1、3 用评分用户 2
        List<ResponseVO<ScoringRecordVO>> responses = runConcurrently(THREADS, index -> {
            long userId = index % 2 == 0 ? SCORER_USER_ID : OTHER_SCORER_USER_ID;
            return scoringRecordService.submitScore(userId,
                    requestFromPayload(PROJECT_THRESHOLD, payloads.get(index)));
        });

        for (int i = 0; i < responses.size(); i++) {
            assertResponseMatchesPayload(responses.get(i), payloads.get(i));
        }

        // 两个用户各 1 条主记录，共 2 条
        assertThat(countRecordsByProject(PROJECT_THRESHOLD)).isEqualTo(2);
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countRecords(PROJECT_THRESHOLD, OTHER_SCORER_USER_ID)).isEqualTo(1);

        Map<Long, BigDecimal> user3Details = findDetails(PROJECT_THRESHOLD, SCORER_USER_ID);
        Map<Long, BigDecimal> user2Details = findDetails(PROJECT_THRESHOLD, OTHER_SCORER_USER_ID);
        assertThat(user3Details).hasSize(3);
        assertThat(user2Details).hasSize(3);
        // 用户 3 的最终明细来自其两次提交之一，用户 2 同理（互不覆盖）
        assertThat(List.of(payloads.get(0), payloads.get(2))).contains(user3Details);
        assertThat(List.of(payloads.get(1), payloads.get(3))).contains(user2Details);

        assertThat((BigDecimal) findRecord(PROJECT_THRESHOLD, SCORER_USER_ID).get("total_score"))
                .isEqualByComparingTo(sum(user3Details));
        assertThat((BigDecimal) findRecord(PROJECT_THRESHOLD, OTHER_SCORER_USER_ID).get("total_score"))
                .isEqualByComparingTo(sum(user2Details));
    }

    @Test
    @DisplayName("B04-IT-04: 重复网络请求/重试同一评分 → 幂等成功，不产生重复主记录或明细异常")
    void repeatedIdenticalSubmissionShouldBeIdempotent() {
        Map<Long, BigDecimal> payload = distinctPayloads().get(2);

        ResponseVO<ScoringRecordVO> first = scoringRecordService.submitScore(
                SCORER_USER_ID, requestFromPayload(PROJECT_THRESHOLD, payload));
        ResponseVO<ScoringRecordVO> retry = scoringRecordService.submitScore(
                SCORER_USER_ID, requestFromPayload(PROJECT_THRESHOLD, payload));

        assertResponseMatchesPayload(first, payload);
        assertResponseMatchesPayload(retry, payload);
        assertThat(retry.getData().getId()).isEqualTo(first.getData().getId());
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        assertThat(findDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(payload);
        assertThat((BigDecimal) findRecord(PROJECT_THRESHOLD, SCORER_USER_ID).get("total_score"))
                .isEqualByComparingTo(sum(payload));
    }

    @Test
    @DisplayName("B04-IT-05: AUTO 规则项目并发首次提交（含锁定读同组评分）→ 无死锁、数据一致")
    void concurrentFirstSubmitOnAutoRuleProjectShouldStayConsistent() throws Exception {
        List<Map<Long, BigDecimal>> payloads = distinctPayloads();

        List<ResponseVO<ScoringRecordVO>> responses = runConcurrently(THREADS, index ->
                scoringRecordService.submitScore(SCORER_USER_ID,
                        requestFromPayload(PROJECT_AUTO, payloads.get(index))));

        verifySingleConsistentRecord(PROJECT_AUTO, SCORER_USER_ID, responses, payloads);
        assertThat(intValue(findRecord(PROJECT_AUTO, SCORER_USER_ID).get("is_malicious"))).isIn(0, 1);
    }

    // ===================== 并发执行与断言辅助 =====================

    /**
     * 用固定线程池 + CountDownLatch 让所有线程同时起跑，返回每个线程的响应（按提交顺序）。
     * 任何线程抛出异常（如死锁/唯一约束未兜底）都会通过 Future.get 直接使测试失败。
     */
    private List<ResponseVO<ScoringRecordVO>> runConcurrently(
            int threads, IntFunction<ResponseVO<ScoringRecordVO>> taskFactory) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("scoring-concurrency-" + THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseVO<ScoringRecordVO>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("并发测试启动超时");
                    }
                    return taskFactory.apply(index);
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).as("所有并发线程应在超时前就绪").isTrue();
            start.countDown();

            List<ResponseVO<ScoringRecordVO>> responses = new ArrayList<>();
            for (Future<ResponseVO<ScoringRecordVO>> future : futures) {
                responses.add(future.get(60, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).as("并发线程池应正常退出").isTrue();
        }
    }

    /**
     * 断言：所有并发请求均成功且各自响应与本线程提交一致；库中仅 1 条主记录；
     * 最终明细完整来自某一次提交；主记录总分等于明细之和；所有响应共享同一主记录 ID。
     */
    private void verifySingleConsistentRecord(long projectId, long userId,
                                               List<ResponseVO<ScoringRecordVO>> responses,
                                               List<Map<Long, BigDecimal>> payloads) {
        assertThat(responses).hasSize(payloads.size());
        for (int i = 0; i < responses.size(); i++) {
            assertResponseMatchesPayload(responses.get(i), payloads.get(i));
        }

        // 同一用户仅 1 条主记录，且整个项目下也只有这 1 条（测试内无其他用户提交）
        assertThat(countRecords(projectId, userId)).as("同一用户仅应存在 1 条逻辑评分记录").isEqualTo(1);
        assertThat(countRecordsByProject(projectId)).as("项目下不应出现重复逻辑记录").isEqualTo(1);
        Map<String, Object> record = findRecord(projectId, userId);
        assertThat(record).isNotNull();
        long recordId = ((Number) record.get("id")).longValue();
        for (ResponseVO<ScoringRecordVO> response : responses) {
            assertThat(response.getData().getId())
                    .as("所有并发请求应落库到同一条主记录（不产生重复逻辑记录）")
                    .isEqualTo(recordId);
        }

        // 明细数量完整（无部分写入），且完整来自某一次提交
        assertThat(countDetails(projectId, userId)).isEqualTo(3);
        Map<Long, BigDecimal> dbDetails = findDetails(projectId, userId);
        assertThat(dbDetails.keySet()).containsExactlyInAnyOrder(INDICATOR_1, INDICATOR_2, INDICATOR_3);
        assertThat(payloads).as("最终明细应完整来自某一次提交（主记录与明细同一次提交）").contains(dbDetails);

        // 主记录总分 = 明细之和（服务端 BigDecimal 汇总，无 partial 状态）
        BigDecimal dbTotal = (BigDecimal) record.get("total_score");
        assertThat(dbTotal).as("主记录总分应等于明细之和").isEqualByComparingTo(sum(dbDetails));
    }

    private void assertResponseMatchesPayload(ResponseVO<ScoringRecordVO> response, Map<Long, BigDecimal> payload) {
        assertThat(response.getCode()).as("并发提交响应码应为 200").isEqualTo(200);
        ScoringRecordVO data = response.getData();
        assertThat(data).isNotNull();
        assertThat(scoreMap(data)).as("响应明细应来自本次提交").isEqualTo(payload);
        assertThat(data.getTotalScore()).as("响应总分应为本次提交明细之和").isEqualByComparingTo(sum(payload));
    }

    /**
     * 4 组互不相同的合法完整评分（指标 9001: 0~10、9002: 0~20、9003: 1~5）。
     */
    private List<Map<Long, BigDecimal>> distinctPayloads() {
        List<Map<Long, BigDecimal>> payloads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Map<Long, BigDecimal> payload = new LinkedHashMap<>();
            payload.put(INDICATOR_1, new BigDecimal(i + ".00"));
            payload.put(INDICATOR_2, new BigDecimal((i * 5) + ".00"));
            payload.put(INDICATOR_3, new BigDecimal((i + 1) + ".00"));
            payloads.add(payload);
        }
        return payloads;
    }

    private ScoringRecordCreateDTO requestFromPayload(long projectId, Map<Long, BigDecimal> payload) {
        List<ScoringRecordCreateDTO.ScoreDTO> scores = new ArrayList<>();
        payload.forEach((indicatorId, score) -> scores.add(
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(indicatorId).setScore(score)));
        ScoringRecordCreateDTO request = new ScoringRecordCreateDTO();
        request.setProjectId(projectId);
        request.setGroupId(GROUP_IN_PROJECT);
        request.setScores(scores);
        return request;
    }

    private BigDecimal sum(Map<Long, BigDecimal> scores) {
        return scores.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void deleteRecord(long projectId, long userId) {
        jdbcTemplate.update("DELETE FROM scoring_record WHERE project_id = ? AND user_id = ?", projectId, userId);
    }
}
