package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.mapper.ProjectGroupInfoMapper;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClassroomGroupIsolationIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private ProjectGroupInfoMapper groupInfoMapper;

    @Test
    void publishedTeamsAppearOnProjectButDoNotChangeSharedGroupLibrary() throws Exception {
        String teacher = login(ADMIN).token();
        var before = groupInfoMapper.selectGroupOverview();
        String project = publishTeacherProject(teacher);
        JsonNode groups = success(performGet("/projects/" + project + "/groups?management=true", teacher));
        assertThat(groups.findValuesAsText("name")).containsExactlyInAnyOrder("课堂队伍甲", "课堂队伍乙");

        JsonNode library = success(performGet("/groups?keyWords=课堂队伍", teacher));
        assertThat(library.required("total").asLong()).isZero();
        assertThat(library.required("list")).isEmpty();
        assertThat(groupInfoMapper.selectAll()).noneSatisfy(row -> assertThat(row.getName()).startsWith("课堂队伍"));
        assertThat(groupInfoMapper.searchByName("课堂队伍", 0, 10)).isEmpty();
        assertThat(groupInfoMapper.selectGroupOverview()).isEqualTo(before);
    }

    @Test
    void sharedGroupMutationsStayOutsidePublishedClassroomTeams() throws Exception {
        String teacher = login(ADMIN).token();
        String project = publishTeacherProject(teacher);
        JsonNode groups = success(performGet("/projects/" + project + "/groups?management=true", teacher));
        String team = groups.at("/0/id").textValue();
        String shared = success(performPostJson("/groups", teacher, Map.of("name", "可反复使用的小组")))
                .required("id").textValue();

        assertError(performPutJson("/groups/" + team, teacher, Map.of("id", team, "name", "跨项目改名")),
                404, "小组不存在");
        assertError(performPostJson("/groups/" + team + "/add-to-project", teacher,
                Map.of("projectId", "9001", "groupId", team)), 400, "小组不存在");
        assertError(performPostJson("/groups/" + shared + "/add-to-project", teacher,
                Map.of("projectId", project, "groupId", shared)), 400, "已发布的课堂项目不能直接新增作品组");
        assertThat(groupInfoMapper.disable(Long.valueOf(team), LocalDateTime.now())).isZero();

        assertThat(success(performGet("/projects/" + project + "/groups?management=true", teacher)))
                .isEqualTo(groups);
        assertThat(success(performPutJson("/groups/" + shared, teacher, Map.of("id", shared, "name", "共享小组已更新")))
                .required("name").asText()).isEqualTo("共享小组已更新");
    }

    private String publishTeacherProject(String teacher) throws Exception {
        String classroom = success(performPostJson("/classrooms", teacher, Map.of(
                "name", "课堂小组隔离", "usernames", List.of(NORMAL, NORMAL2)))).required("id").textValue();
        LocalDateTime now = LocalDateTime.now();
        return success(performPostJson("/projects/classroom", teacher, Map.of(
                "publicationKey", "classroom-group-isolation",
                "project", Map.of("name", "课堂小组隔离测试", "standardId", "9001",
                        "startDate", now.minusDays(1).format(DATE), "endDate", now.plusDays(1).format(DATE)),
                "classroomIds", List.of(classroom), "scoringMode", "TEACHER",
                "teams", List.of(Map.of("name", "课堂队伍甲", "memberIds", List.of("4")),
                        Map.of("name", "课堂队伍乙", "memberIds", List.of("9006")))))).required("id").textValue();
    }

    private JsonNode success(MvcResult result) throws Exception {
        assertHttpStatusAndBodyCode(result, 200, 200);
        return readJson(result).required("data");
    }

    private void assertError(MvcResult result, int code, String message) throws Exception {
        assertHttpStatusAndBodyCode(result, 200, code);
        assertThat(readJson(result).required("message").textValue()).isEqualTo(message);
    }
}
