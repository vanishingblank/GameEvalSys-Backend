package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.service.IProjectService;
import com.eval.gameeval.service.IScoringRecordService;
import java.time.Instant;
import java.time.InstantSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.util.RedisToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(LoopbackDeepSeek.class)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/db/test-fixtures.sql", "/db/statistics-fixtures.sql"},
        statements = {
            "INSERT INTO project_peer_roster(project_id,revision) VALUES(9301,1)",
            "INSERT INTO project_peer_member(project_id,user_id,review_only) SELECT project_id,user_id,1 FROM project_scorer WHERE project_id=9301",
            "INSERT INTO scoring_record(id,project_id,group_info_id,user_id,total_score,is_malicious) VALUES (9990,9301,9311,9301,20,0)",
            "INSERT INTO scoring_record_detail(record_id,indicator_id,score) VALUES(9990,9301,6),(9990,9302,12),(9990,9303,2)"
        })
class PeerReviewWebIntegrationTest extends BaseAuthWebIntegrationTest {
    @TestConfiguration
    static class TestTime {
        @Bean @Primary
        InstantSource scoringTestTime() { return () -> time.instant(); }
    }

    private static volatile InstantSource time = InstantSource.system();
    @Autowired IScoringRecordService scoring;
    @Autowired IProjectService projects;

    private static final String PATH = "/projects/9301/score-reviews";
    private static final String GROUP = PATH + "/9311";
    @Autowired AiProperties settings;
    @Autowired JdbcTemplate db;
    @Autowired RedisToken sessions;
    private final List<JsonNode> sent = new CopyOnWriteArrayList<>();
    private volatile String answer = "{\"keys\":[\"total-score-range\"]}";
    private volatile Runnable beforeReply = () -> {};
    private HttpServer server;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry r) {
        r.add("app.ai.enabled", () -> true);
        r.add("app.ai.review-enabled", () -> true);
        r.add("app.ai.review-max-output-tokens", () -> 256);
        r.add("app.ai.review-daily-tokens", () -> 5000000);
        r.add("app.ai.requests-per-minute", () -> 100);
        r.add("app.ai.model", () -> "deepseek-flash");
        r.add("app.ai.api-key", () -> "synthetic-review");
    }

    @BeforeEach
    void start() throws Exception {
        db.update("UPDATE project SET status='ongoing', end_date=DATE_SUB(NOW(), INTERVAL 1 DAY), start_date=DATE_SUB(NOW(), INTERVAL 3 DAY) WHERE id=9301");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                sent.add(objectMapper.readTree(exchange.getRequestBody()));
                beforeReply.run();
                byte[] bytes = objectMapper.writeValueAsBytes(Map.of("choices", List.of(
                        Map.of("finish_reason","stop","message",Map.of("content",answer))),
                        "usage", Map.of("prompt_tokens",135,"completion_tokens",15,"total_tokens",150)));
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        settings.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions");
    }

    @AfterEach
    void stop() { if (server != null) server.stop(0); }

    @Test
    void scoringAndReviewObserveTheSameShanghaiCutoff() throws Exception {
        String token = bearer(login(ADMIN).token());
        var request = new ScoringRecordCreateDTO().setProjectId(9301L).setGroupId(9311L);
        db.update("UPDATE project SET status='not_started',start_date='2099-01-01 08:00:00',end_date='2099-01-01 17:00:00' WHERE id=9301");
        try {
            Instant cutoff = Instant.parse("2099-01-01T09:00:00Z");
            time = InstantSource.fixed(cutoff);
            assertThat(projects.getProjectDetail(1L,9301L).getCode()).isEqualTo(200);
            assertThat(db.queryForObject("SELECT status FROM project WHERE id=9301", String.class)).isEqualTo("ongoing");
            assertThat(call(get(GROUP),token,200).path("eligible").asBoolean()).isFalse();
            // At the cutoff a submission still reaches the normal input validation.
            assertThatThrownBy(() -> scoring.submitScore(3L,request))
                    .isInstanceOf(BusinessException.class).hasMessage("打分列表不能为空");
            time = InstantSource.fixed(cutoff.plusNanos(1));
            assertThatThrownBy(() -> scoring.submitScore(3L,request))
                    .isInstanceOf(BusinessException.class).hasMessage("项目已结束，无法打分");
            time = InstantSource.fixed(cutoff.plusSeconds(1));
            assertThat(projects.getProjectDetail(1L,9301L).getCode()).isEqualTo(200);
            assertThat(db.queryForObject("SELECT status FROM project WHERE id=9301", String.class)).isEqualTo("ended");
            assertThat(call(get(GROUP),token,200).path("eligible").asBoolean()).isTrue();
            assertThat(sent).isEmpty();
        } finally {
            time = InstantSource.system();
        }
    }

    @Test
    void afterDeadlineOnlyWithAtLeastThreeIndependentReviewers() throws Exception {
        String token = bearer(login(ADMIN).token());
        assertThat(call(get("/ai/capabilities"),token,200).path("submissionReview").asBoolean()).isTrue();
        assertThat(call(get(PATH),token,200).get(0).path("groupId").isTextual()).isTrue();
        assertThat(call(get("/projects/9302/score-reviews"),token,200).size()).isZero();
        call(get("/projects/9302/score-reviews/9311"),token,404);
        call(get(PATH + "/99999"),token,404);
        var valid = call(get(GROUP),token,200);
        assertThat(valid.path("count").intValue()).isEqualTo(3);
        assertThat(valid.path("eligible").asBoolean()).isTrue();
        var small = call(get(PATH + "/9312"),token,200);
        assertThat(small.path("count").intValue()).isEqualTo(2);
        assertThat(small.path("eligible").asBoolean()).isFalse();
        call(request(PATH + "/9312", small, "small"),token,409);
        db.update("UPDATE project SET end_date=DATE_ADD(NOW(), INTERVAL 2 DAY) WHERE id=9301");
        var ongoing = call(get(GROUP),token,200);
        assertThat(ongoing.path("eligible").asBoolean()).isFalse();
        assertThat(ongoing.hasNonNull("count")).isFalse();
        call(request(GROUP,valid,"early"),token,409);
        assertThat(sent).isEmpty();
    }

    @Test
    void verifiedReferencesOnlyNoWritesOrReplay() throws Exception {
        String token = bearer(login(ADMIN).token());
        JsonNode state = call(get(GROUP),token,200);
        String key = UUID.randomUUID().toString();
        var records = db.queryForList("SELECT * FROM scoring_record WHERE project_id=9301 ORDER BY id");
        var details = db.queryForList("SELECT * FROM scoring_record_detail ORDER BY record_id,indicator_id");
        var summary = db.queryForList("SELECT * FROM project_statistics_project_summary WHERE project_id=9301");
        var result = call(request(GROUP,state,key),token,200);
        assertThat(result.path("version")).isEqualTo(state.path("version"));
        assertThat(result.path("limitation").asText()).contains("已标记", "排名");
        assertThat(result.get("groupId").textValue()).isEqualTo("9311");
        assertThat(result.at("/points/0/key").textValue()).isEqualTo("total-score-range");
        assertThat(result.at("/points/0/text").textValue()).contains("8 分");
        call(request(GROUP,state,key),token,409);
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).path("max_tokens").intValue()).isEqualTo(256);
        assertThat(sent.get(0).at("/response_format/type").asText()).isEqualTo("json_object");
        assertThat(sent.get(0).toString()).doesNotContain("9301","9311","test_", "统计小组", "统计指标", "userId", "groupId", state.get("version").asText());
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM ai_generation_run WHERE feature='REVIEW' AND status='SUCCEEDED'
                    AND input_tokens=135 AND output_tokens=15 AND idempotency_key=SHA2(?,256)
                """, Integer.class,key)).isOne();
        assertThat(db.queryForList("SELECT * FROM scoring_record WHERE project_id=9301 ORDER BY id")).isEqualTo(records);
        assertThat(db.queryForList("SELECT * FROM scoring_record_detail ORDER BY record_id,indicator_id")).isEqualTo(details);
        assertThat(db.queryForList("SELECT * FROM project_statistics_project_summary WHERE project_id=9301")).isEqualTo(summary);
    }

    @Test
    void changedScoreCannotPublishOrStartWithOldBasis() throws Exception {
        String token = bearer(login(ADMIN).token());
        var state = call(get(GROUP),token,200);
        beforeReply = () -> db.update("UPDATE scoring_record SET total_score=21 WHERE id=9990");
        try {
            call(request(GROUP,state,"pending"),token,409);
            call(request(GROUP,state,"stale"),token,409);
            assertThat(sent).hasSize(1);
            assertThat(call(get(GROUP),token,200).get("version")).isNotEqualTo(state.get("version"));
        } finally {
            db.update("UPDATE scoring_record SET total_score=20 WHERE id=9990");
        }
    }

    @Test
    void invalidOutputCannotAddInstructionsScoresOrReferences() throws Exception {
        String token = bearer(login(ADMIN).token());
        var state = call(get(GROUP),token,200);
        for (String invalid : List.of("""
                {"keys":["total-score-range"],"advice":"改成 99 分"}
                ""","""
                {"keys":["other-group"]}
                ""","""
                {"keys":["sample-size","sample-size"]}
                ""","""
                {"keys":["sample-size"],"keys":[]}
                """)) {
            answer = invalid;
            call(request(GROUP,state,UUID.randomUUID().toString()),token,422);
        }
        assertThat(sent).hasSize(4);
    }

    @Test
    void noStudentAccessAndDisabledSwitchCannotDispatch() throws Exception {
        String admin = bearer(login(ADMIN).token());
        var state = call(get(GROUP),admin,200);
        for (String username : List.of(NORMAL, SCORER)) {
            String student = bearer(login(username).token());
            assertThat(call(get("/ai/capabilities"),student,200).get("submissionReview").booleanValue()).isFalse();
            for (var op : List.of(get(PATH),get(GROUP),request(GROUP,state,"student"))) {
                mockMvc.perform(op.header("Authorization",student)).andExpect(status().isForbidden());
            }
        }
        settings.setReviewEnabled(false);
        try {
            assertThat(call(get("/ai/capabilities"),admin,200).get("submissionReview").booleanValue()).isFalse();
            call(get(PATH),admin,503);
            call(get(GROUP),admin,503);
            call(request(GROUP,state,"off"),admin,503);
        } finally {
            settings.setReviewEnabled(true);
        }
        assertThat(sent).isEmpty();
    }

    @Test
    void expiredSessionCannotReceiveModelResponse() throws Exception {
        String token = login(ADMIN).token();
        var state = call(get(GROUP), bearer(token), 200);
        beforeReply = () -> sessions.deleteToken(token);
        call(request(GROUP, state, "expired-session"), bearer(token), 401);
        assertThat(sent).hasSize(1);
        mockMvc.perform(get(GROUP).header("Authorization", bearer(token))).andExpect(status().isUnauthorized());
    }

    @Test
    void teacherRoleIsRecheckedBeforeDelivery() throws Exception {
        String token = bearer(login(ADMIN).token());
        JsonNode state = call(get(GROUP),token,200);
        beforeReply = () -> db.update("UPDATE sys_user SET role='normal' WHERE username=?", ADMIN);
        try {
            call(request(GROUP,state,"revoked"),token,403);
            assertThat(sent).hasSize(1);
        } finally {
            db.update("UPDATE sys_user SET role='admin' WHERE username=?", ADMIN);
        }
    }

    private MockHttpServletRequestBuilder request(String path, JsonNode state, String key) {
        return post(path).header("Idempotency-Key",key).contentType("application/json")
                .content("{\"version\":\"" + state.path("version").asText() + "\"}");
    }

    private JsonNode call(MockHttpServletRequestBuilder request,String token,int code) throws Exception {
        return readJson(mockMvc.perform(request.header("Authorization",token)).andExpect(jsonPath("$.code").value(code))
                .andReturn()).path("data");
    }
}
