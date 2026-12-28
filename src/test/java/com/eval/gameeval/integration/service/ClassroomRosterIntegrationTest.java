package com.eval.gameeval.integration.service;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.service.ClassroomService;
import com.eval.gameeval.service.ISubmissionService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClassroomRosterIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String URL = "/classrooms";
    private static final String OTHER_TEACHER = "classroom_other_teacher";

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ClassroomService classroomService;

    @Resource
    private ISubmissionService submissions;

    @Test
    void publicationKeepsTheExactStudentAndRetainsTheSnapshotAfterRosterChanges() throws Exception {
        String teacher = login(ADMIN).token();
        String spacedStudent = " " + NORMAL;
        String spacedId = createAccountWithLeadingSpace(NORMAL).toString();
        JsonNode classroom = success(performPostJson(URL, teacher, roster("原样名单", spacedStudent)));
        assertThat(classroom.at("/members/0/username").textValue()).isEqualTo(spacedStudent);
        assertThat(classroom.at("/members/0/id").textValue()).isEqualTo(spacedId);
        String projectId = publishTeacherProject(teacher, classroom, List.of());

        success(performPutJson(URL + "/" + classroom.required("id").textValue(), teacher, roster("更新后的名单", NORMAL)));
        assertThat(submissions.getMySubmissionProjects(Long.valueOf(spacedId)).getData())
                .anySatisfy(project -> assertThat(project.getId().toString()).isEqualTo(projectId));
        assertThat(success(performGet("/submissions/my/projects", login(NORMAL).token())).findValuesAsText("id"))
                .doesNotContain(projectId);
    }

    @Test
    void invitationGrantsScoringToTheExactExistingAccount() throws Exception {
        String teacher = login(ADMIN).token();
        Long spacedGuest = createAccountWithLeadingSpace(SCORER);
        JsonNode classroom = success(performPostJson(URL, teacher, roster("邀请评审的班级", NORMAL)));
        String projectId = publishTeacherProject(teacher, classroom, List.of(" " + SCORER));

        assertThat(jdbc.queryForList("SELECT user_id FROM project_scorer WHERE project_id=?", Long.class, projectId))
                .containsExactlyInAnyOrder(2L, spacedGuest);
        assertThat(success(performGet("/projects/authorized?keyWords=核对课堂账号", teacher)).required("list"))
                .singleElement().satisfies(project -> assertThat(project.required("scorerIds")).isEmpty());
    }

    private Long createAccountWithLeadingSpace(String original) {
        String copied = " " + original;
        jdbc.update("""
                INSERT INTO sys_user(username, password, name, role, is_enabled)
                SELECT ?, password, name, role, 1 FROM sys_user WHERE username=? AND is_deleted=0
                """, copied, original);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, copied);
    }

    private String publishTeacherProject(String teacher, JsonNode classroom, List<String> guests) throws Exception {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        DateTimeFormatter dates = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        return success(performPostJson("/projects/classroom", teacher, Map.of(
                "publicationKey", "exact-classroom-accounts",
                "project", Map.of("name", "核对课堂账号", "standardId", "9001", "allowSubmission", true,
                        "startDate", now.minusDays(1).format(dates), "endDate", now.plusDays(1).format(dates)),
                "classroomIds", List.of(classroom.required("id").textValue()),
                "scoringMode", "TEACHER", "guestUsernames", guests,
                "teams", List.of(Map.of("name", "甲组", "memberIds", List.of(classroom.at("/members/0/id").textValue()))))))
                .required("id").textValue();
    }

    @Test
    void ownerCanCreateAndReplaceRosterUsingExistingStudentAccounts() throws Exception {
        String teacher = login(ADMIN).token();
        JsonNode created = success(performPostJson(URL, teacher, roster("游戏一班", NORMAL, NORMAL2)));
        String id = created.required("id").textValue();
        assertThat(id).matches("[1-9][0-9]*");
        assertThat(created.required("name").asText()).isEqualTo("游戏一班");
        assertThat(created.required("members")).hasSize(2);
        assertThat(created.at("/members/0/id").textValue()).matches("[1-9][0-9]*");
        assertThat(created.at("/members/0/username").asText()).isEqualTo(NORMAL);

        JsonNode updated = success(performPutJson(URL + "/" + id, teacher, roster("游戏一班春季", NORMAL2)));
        assertThat(updated.required("id").textValue()).isEqualTo(id);
        assertThat(updated.required("name").asText()).isEqualTo("游戏一班春季");
        assertThat(updated.required("members")).hasSize(1);
        assertThat(updated.at("/members/0/username").asText()).isEqualTo(NORMAL2);
        assertThat(success(performGet(URL + "/" + id, teacher))).isEqualTo(updated);
        assertThat(success(performGet(URL, teacher))).anySatisfy(room -> assertThat(room).isEqualTo(updated));
    }

    @Test
    void nonOwnerCannotReadOrReplaceRosterAndStudentsCannotManageClasses() throws Exception {
        jdbc.update("""
                INSERT INTO sys_user(username, password, name, role, is_enabled)
                SELECT ?, password, '另一教师', role, 1 FROM sys_user WHERE username = ? AND is_deleted = 0
                """, OTHER_TEACHER, ADMIN);
        String owner = login(ADMIN).token();
        String otherTeacher = login(OTHER_TEACHER).token();
        String id = success(performPostJson(URL, owner, roster("游戏一班", NORMAL))).required("id").textValue();
        String ownClass = URL + "/" + id;

        assertThat(success(performGet(URL, otherTeacher))).noneSatisfy(room ->
                assertThat(room.required("id").textValue()).isEqualTo(id));
        assertHttpStatusAndBodyCode(performGet(ownClass, otherTeacher), 200, 404);
        assertHttpStatusAndBodyCode(performPutJson(ownClass, otherTeacher, roster("改名", NORMAL2)), 200, 404);
        assertThat(success(performGet(ownClass, login(SUPER_ADMIN).token())).required("name").asText())
                .isEqualTo("游戏一班");

        String student = login(NORMAL).token();
        assertHttpStatusAndBodyCode(performGet(URL, student), 403, 403);
        assertHttpStatusAndBodyCode(performPostJson(URL, student, roster("学生的班", NORMAL)), 403, 403);
    }

    @Test
    void rejectedImportKeepsExistingRosterAndDoesNotMatchByPrefixOrCase() throws Exception {
        String teacher = login(ADMIN).token();
        JsonNode initial = success(performPostJson(URL, teacher, roster("原名单", NORMAL)));
        String url = URL + "/" + initial.required("id").textValue();

        assertHttpStatusAndBodyCode(performPutJson(url, teacher, roster("改名", NORMAL2, NORMAL2)), 200, 400);
        assertHttpStatusAndBodyCode(performPutJson(url, teacher, roster("改名", NORMAL2, "test_no_such_student")), 200, 400);
        assertHttpStatusAndBodyCode(performPutJson(url, teacher, roster("改名", NORMAL2, "TEST_NORMAL")), 200, 400);
        assertHttpStatusAndBodyCode(performPutJson(url, teacher, roster("改名", NORMAL2, SCORER)), 200, 400);
        assertHttpStatusAndBodyCode(performPutJson(url, teacher, roster("改名", NORMAL + "\n" + NORMAL2)), 400, 400);
        assertThat(success(performGet(url, teacher))).isEqualTo(initial);
    }

    @Test
    void publicationDeduplicatesStudentsAndRejectsInactiveOrUnownedRosters() throws Exception {
        String teacher = login(ADMIN).token();
        long teacherId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username=? AND is_deleted=0",
                Long.class, ADMIN);
        JsonNode first = success(performPostJson(URL, teacher, roster("游戏一班", NORMAL)));
        JsonNode second = success(performPostJson(URL, teacher, roster("游戏二班", NORMAL, NORMAL2)));
        List<Long> classroomIds = List.of(classroomId(first), classroomId(second));
        Long firstMember = Long.valueOf(first.at("/members/0/id").textValue());
        Long secondMember = Long.valueOf(second.at("/members/1/id").textValue());

        assertThat(classroomService.resolvePublicationStudentIds(teacherId, classroomIds))
                .containsExactlyInAnyOrder(firstMember, secondMember);
        assertThatThrownBy(() -> classroomService.resolvePublicationStudentIds(teacherId,
                List.of(classroomId(first), classroomId(first))))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(400));

        String globalAdmin = login(SUPER_ADMIN).token();
        JsonNode unavailableClassroom = success(performPostJson(URL, globalAdmin, roster("其他班", NORMAL)));
        assertThatThrownBy(() -> classroomService.resolvePublicationStudentIds(teacherId,
                List.of(classroomId(first), classroomId(unavailableClassroom))))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(403));

        jdbc.update("UPDATE sys_user SET is_enabled=0 WHERE id=?", secondMember);
        assertThat(success(performGet(URL + "/" + classroomId(second), teacher))
                .at("/members/1/available").booleanValue()).isFalse();
        assertThatThrownBy(() -> classroomService.resolvePublicationStudentIds(teacherId, classroomIds))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(400));
    }

    @Test
    void migrationSeedsHiddenScoringRouteOnlyForNormalAccounts() {
        assertThat(jdbc.queryForList("SELECT role_code FROM sys_role_menu WHERE menu_code=?",
                String.class, "classroom-peer-scoring")).containsExactly("normal");
        assertThat(jdbc.queryForObject("SELECT hidden FROM sys_menu WHERE menu_code=?",
                Integer.class, "classroom-peer-scoring")).isEqualTo(1);
    }

    private static long classroomId(JsonNode classroom) {
        return Long.parseLong(classroom.required("id").textValue());
    }

    private static Map<String, Object> roster(String name, String... usernames) {
        return Map.of("name", name, "usernames", List.of(usernames));
    }

    private JsonNode success(MvcResult result) throws Exception {
        assertHttpStatusAndBodyCode(result, 200, 200);
        return readJson(result).required("data");
    }
}
