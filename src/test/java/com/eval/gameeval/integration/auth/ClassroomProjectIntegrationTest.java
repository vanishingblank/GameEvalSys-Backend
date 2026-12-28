package com.eval.gameeval.integration.auth;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ClassroomProjectIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private PlatformTransactionManager transactionManager;

    @Test
    void rejectsInvalidProjectIdentifiersBeforeAccessingProjectRoutes() throws Exception {
        String teacher = login(ADMIN).token();
        for (String invalidId : List.of("0", "-1", "invalid", "9223372036854775808")) {
            MvcResult response = performGet("/projects/" + invalidId + "/statistics", teacher);
            assertHttpStatusAndBodyCode(response, 200, 400);
            assertThat(body(response).required("data").isNull()).isTrue();
        }
    }

    @Test
    void invitedTeacherGetsOnlyThePersonalScoringViewEvenWithManagerDetailsCached() throws Exception {
        String teacher = login(ADMIN).token();
        String guestUsername = "test_classroom_teacher_guest";
        jdbc.update("""
                INSERT INTO sys_user (username, password, name, role)
                SELECT ?, password, '课堂嘉宾教师', 'admin' FROM sys_user WHERE id=2
                """, guestUsername);
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "有嘉宾教师的班级", "usernames", List.of(NORMAL, NORMAL2)))).required("id").asText();
        JsonNode publication = success(performPostJson("/projects/classroom", teacher, Map.of(
                "publicationKey", "classroom-guest-teacher-view", "project", settings("有嘉宾教师的项目"),
                "classroomIds", List.of(classroom), "scoringMode", "BOTH", "guestUsernames", List.of(guestUsername),
                "teams", List.of(Map.of("name", "组甲", "memberIds", List.of("4")),
                        Map.of("name", "组乙", "memberIds", List.of("9006"))))));
        String detailUrl = "/projects/" + publication.required("id").asText();
        JsonNode ownerDetail = success(performGet(detailUrl, teacher));
        assertThat(ownerDetail.required("scorerIds")).hasSize(3);
        assertThat(ownerDetail.required("groupIds")).hasSize(2);

        String guest = login(guestUsername).token();
        JsonNode guestDetail = success(performGet(detailUrl, guest));
        assertThat(guestDetail.required("scorerIds")).isEmpty();
        assertThat(guestDetail.required("groupIds")).isEqualTo(ownerDetail.required("groupIds"));
        assertThat(success(performGet(detailUrl, teacher))).isEqualTo(ownerDetail);
    }

    @Test
    void publishesStudentAndGuestTasksWithIndependentSubmissionAccess() throws Exception {
        String teacher = login(ADMIN).token();
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "课堂一班", "usernames", List.of(NORMAL, NORMAL2)))).required("id").textValue();
        assertThat(classroom).isNotBlank();
        JsonNode publication = success(performPostJson("/projects/classroom", teacher, Map.of(
                "publicationKey", "classroom-student-guest-tasks",
                "project", settings("课堂互动评分"),
                "classroomIds", List.of(classroom),
                "scoringMode", "BOTH",
                "guestUsernames", List.of(SCORER),
                "teams", List.of(Map.of("name", "甲组", "memberIds", List.of("4")),
                        Map.of("name", "乙组", "memberIds", List.of("9006"))))));
        String project = publication.required("id").textValue();
        assertThat(project).isNotBlank();

        String student = login(NORMAL).token();
        String guest = login(SCORER).token();
        String outsider = login(SCORER2).token();
        assertThat(success(performGet("/projects/" + project + "/groups", student)).findValuesAsText("name"))
                .containsExactly("乙组");
        assertThat(success(performGet("/projects/" + project + "/groups", guest)).findValuesAsText("name"))
                .containsExactlyInAnyOrder("甲组", "乙组");
        assertHttpStatusAndBodyCode(performGet("/projects/" + project + "/groups", outsider), 200, 403);

        String ownGroup = publication.required("groupIds").required(0).asText();
        String otherGroup = publication.required("groupIds").required(1).asText();
        var scores = List.of(Map.of("indicatorId", "9001", "score", 85));
        assertHttpStatusAndBodyCode(performPostJson("/scoring/records", student,
                Map.of("projectId", project, "groupId", ownGroup, "scores", scores)), 200, 403);
        assertHttpStatusAndBodyCode(performPostJson("/scoring/records", student,
                Map.of("projectId", project, "groupId", otherGroup, "scores", scores)), 200, 200);
        assertThat(jdbc.queryForList("SELECT group_info_id FROM scoring_record WHERE project_id=? AND user_id=4",
                Long.class, Long.valueOf(project))).containsExactly(Long.valueOf(otherGroup));

        assertThat(success(performGet("/submissions/my/projects", student)).findValuesAsText("id")).contains(project);
        assertThat(success(performGet("/submissions/my/projects", guest)).findValuesAsText("id")).doesNotContain(project);
        assertThat(success(performGet("/submissions/my/projects", outsider)).findValuesAsText("id")).doesNotContain(project);
        assertThat(body(performPostJson("/submissions", guest, Map.of("projectId", project,
                "fileReceipt", "synthetic", "filePath", "test.zip", "fileHash", "test",
                "fileSize", 1, "fileOriginalName", "test.zip"))).required("code").asInt()).isEqualTo(403);
        assertThat(body(performGet("/submissions/grading-stats?projectId=" + project, guest)).required("code").asInt())
                .isEqualTo(403);
        assertThat(success(performGet("/submissions/grading-stats?projectId=" + project, teacher)).has("total")).isTrue();

        assertThat(jdbc.queryForList("SELECT user_id FROM project_scorer WHERE project_id=? ORDER BY user_id",
                Long.class, Long.valueOf(project))).containsExactly(3L, 4L, 9006L);
        assertThat(success(performGet("/auth/me", student)).required("role").textValue()).isEqualTo("normal");
        assertThat(success(performGet("/auth/routes", student)).findValuesAsText("routeName"))
                .contains("classroomPeerScoring");

        jdbc.update("""
                INSERT INTO sys_user (username, password, name, role)
                SELECT 'test_second_teacher', password, '另一位教师', 'admin' FROM sys_user WHERE id=2
                """);
        String otherTeacher = login("test_second_teacher").token();
        assertThat(success(performGet("/projects?keyWords=课堂互动评分", otherTeacher)).required("list")).isEmpty();
        assertThat(body(performGet("/projects/" + project + "/statistics", otherTeacher)).required("code").asInt())
                .isEqualTo(403);
        assertThat(body(performPutJson("/projects/" + project, otherTeacher, Map.of("name", "不得改名")))
                .required("code").asInt()).isEqualTo(403);
    }

    @Test
    void rejectsAnIncompleteTeamAssignmentWithoutCreatingAProject() throws Exception {
        String teacher = login(ADMIN).token();
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "课堂整班", "usernames", List.of(NORMAL, NORMAL2)))).required("id").textValue();
        assertThat(body(performPostJson("/projects/classroom", teacher, Map.of(
                "publicationKey", "classroom-incomplete-assignment",
                "project", settings("不能发布的班级项目"), "classroomIds", List.of(classroom),
                "scoringMode", "TEACHER", "teams", List.of(Map.of("name", "甲组", "memberIds", List.of("4"))))))
                .required("code").asInt()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project WHERE name=?", Long.class, "不能发布的班级项目")).isZero();
    }

    @Test
    void returnsTheOriginalProjectWhenAClassroomPublicationIsRetried() throws Exception {
        String teacher = login(ADMIN).token();
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "重试发布班级", "usernames", List.of(NORMAL, NORMAL2)))).required("id").textValue();
        var request = Map.of("publicationKey", "classroom-retry-001", "project", settings("重试只发布一次"),
                "classroomIds", List.of(classroom), "scoringMode", "BOTH", "teams", List.of(
                        Map.of("name", "重试作品甲", "memberIds", List.of("4")),
                        Map.of("name", "重试作品乙", "memberIds", List.of("9006"))));

        JsonNode first = success(performPostJson("/projects/classroom", teacher, request));
        JsonNode replay = success(performPostJson("/projects/classroom", teacher, request));
        assertThat(replay).isEqualTo(first);

        var editedRequest = new HashMap<>(request);
        editedRequest.put("project", settings("重试时改了项目名"));
        var editedReplay = performPostJson("/projects/classroom", teacher, editedRequest);
        assertThat(success(editedReplay)).isEqualTo(first);
        assertThat(body(editedReplay).required("message").asText()).contains("首次发布结果");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project WHERE name=?", Long.class, "重试只发布一次"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project WHERE name=?", Long.class, "重试时改了项目名"))
                .isZero();

        String otherTeacher = login(SUPER_ADMIN).token();
        assertThat(success(performPostJson("/projects/classroom", otherTeacher, request)).required("id"))
                .isNotEqualTo(first.required("id"));
        editedRequest.put("publicationKey", "Classroom-retry-001");
        assertThat(success(performPostJson("/projects/classroom", teacher, editedRequest)).required("id"))
                .isNotEqualTo(first.required("id"));
    }

    @Test
    void publicationKeyRequiresAnAsciiStringOfEightToSixtyFourCharacters() throws Exception {
        String teacher = login(ADMIN).token();
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "检查发布编号", "usernames", List.of(NORMAL)))).required("id").textValue();
        Map<String, Object> request = new HashMap<>(Map.of("project", settings("检查发布编号"),
                "classroomIds", List.of(classroom), "scoringMode", "TEACHER",
                "teams", List.of(Map.of("name", "单组", "memberIds", List.of("4")))));

        assertHttpStatusAndBodyCode(performPostJson("/projects/classroom", teacher, request), 400, 400);
        for (Object invalidKey : List.of("seven-7", "n".repeat(65), "classroom/invalid", "课堂-retry-001", 12345678)) {
            request.put("publicationKey", invalidKey);
            assertHttpStatusAndBodyCode(performPostJson("/projects/classroom", teacher, request), 400, 400);
        }
        request.put("publicationKey", "ABC-._09");
        assertThat(success(performPostJson("/projects/classroom", teacher, request)).required("id").isTextual()).isTrue();
        request.put("publicationKey", "n".repeat(64));
        assertThat(success(performPostJson("/projects/classroom", teacher, request)).required("id").isTextual()).isTrue();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Sql(scripts = "classpath:db/test-fixtures.sql", statements = {
            "INSERT INTO scoring_standard (id, creator_id, name) VALUES (920001, 1, '并发课堂测试标准')",
            "INSERT INTO sys_user (id, username, password, name, role, is_enabled, is_deleted, delete_token) "
                    + "SELECT 920002, 'test_classroom_concurrent_student', password, '并发课堂测试学生', 'normal', 1, 0, 0 "
                    + "FROM sys_user WHERE id=4"
    })
    @Sql(executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD, statements = {
            "DELETE FROM project WHERE standard_id=920001",
            "DELETE FROM project_group_info WHERE name IN ('并发课堂作品甲','并发课堂作品乙')",
            "DELETE FROM classroom WHERE owner_id=2 AND name='并发发布课堂'",
            "DELETE FROM sys_user WHERE id=920002",
            "DELETE FROM scoring_standard WHERE id=920001"
    })
    void waitsForTheFirstPublicationAndOnlyCommitsOneCompleteProject() throws Exception {
        String teacher = login(ADMIN).token();
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "并发发布课堂", "usernames", List.of(NORMAL, "test_classroom_concurrent_student"))))
                .required("id").textValue();
        var settings = new HashMap<>(settings("并发发布课堂项目"));
        settings.put("standardId", "920001");
        var firstTeam = Map.of("name", "并发课堂作品甲", "memberIds", List.of("4"));
        Map<String, Object> request = Map.of("publicationKey", "classroom-concurrent", "project", settings,
                "classroomIds", List.of(classroom), "scoringMode", "BOTH", "teams", List.of(firstTeam,
                        Map.of("name", "并发课堂作品乙", "memberIds", List.of("920002"))));
        var invalid = new HashMap<>(request);
        invalid.put("teams", List.of(firstTeam, Map.of("name", "并发课堂作品乙", "memberIds", List.of("4"))));
        assertHttpStatusAndBodyCode(performPostJson("/projects/classroom", teacher, invalid), 200, 400);
        String registration = "SELECT COUNT(*) FROM classroom_project_publication WHERE teacher_id=2 AND publication_key=?";
        assertThat(jdbc.queryForObject(registration, Integer.class, request.get("publicationKey"))).isZero();

        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            publishInTransaction(teacher, request);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject(registration, Integer.class, request.get("publicationKey"))).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_group_info WHERE name LIKE '并发课堂作品%'", Integer.class))
                .isZero();

        var writerHasResult = new CountDownLatch(1);
        var contenderHasSnapshot = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        String projects = "SELECT COUNT(*) FROM project WHERE standard_id=920001";
        try {
            var writer = pool.submit(() -> transaction.execute(status -> {
                JsonNode result = publishInTransaction(teacher, request);
                writerHasResult.countDown();
                await(contenderHasSnapshot);
                return result;
            }));
            var contender = pool.submit(() -> transaction.execute(status -> {
                await(writerHasResult);
                assertThat(jdbc.queryForObject(projects, Integer.class)).isZero();
                contenderHasSnapshot.countDown();
                return publishInTransaction(teacher, request);
            }));

            JsonNode first = writer.get(15, TimeUnit.SECONDS);
            assertThat(contender.get(15, TimeUnit.SECONDS)).isEqualTo(first);
            assertThat(jdbc.queryForObject(projects, Integer.class)).isEqualTo(1);
            Long projectId = Long.valueOf(first.required("id").asText());
            for (String table : List.of("project_group", "classroom_project_student", "project_scorer", "project_peer_member")) {
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE project_id=?", Integer.class, projectId))
                        .as(table).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private JsonNode publishInTransaction(String token, Map<String, Object> request) {
        try {
            return success(performPostJson("/projects/classroom", token, request));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static Map<String, Object> settings(String name) {
        LocalDateTime now = LocalDateTime.now();
        return Map.of("name", name, "standardId", "9001",
                "startDate", now.minusDays(1).format(DATE), "endDate", now.plusDays(1).format(DATE),
                "allowSubmission", true);
    }

    private JsonNode body(MvcResult response) throws Exception {
        return objectMapper.readTree(response.getResponse().getContentAsByteArray());
    }

    private JsonNode success(MvcResult response) throws Exception {
        assertHttpStatusAndBodyCode(response, 200, 200);
        return body(response).required("data");
    }
}
