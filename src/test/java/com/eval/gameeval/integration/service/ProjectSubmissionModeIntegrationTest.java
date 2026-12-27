package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectSubmissionModeIntegrationTest extends BaseAuthWebIntegrationTest {
    private Map<String, Object> createRequest() {
        var request = new LinkedHashMap<String, Object>();
        request.put("name", "答辩配置验证");
        request.put("startDate", "2026-01-01 00:00");
        request.put("endDate", "2035-01-01 00:00");
        request.put("allowSubmission", true);
        request.put("submissionRequired", true);
        request.put("standardId", "9001");
        request.put("groupIds", List.of("9002"));
        request.put("reviewerGroupId", "9001");
        return request;
    }

    private JsonNode success(MvcResult result) throws Exception {
        assertHttpStatusAndBodyCode(result, 200, 200);
        return readJson(result).path("data");
    }

    @Test
    void omittedModeDefaultsToRequiredAndUnknownModesAreRejected() throws Exception {
        String admin = login(ADMIN).token();
        var request = createRequest();
        var created = success(performPostJson("/projects", admin, request));
        assertThat(created.path("submissionPptMode").textValue()).isEqualTo("REQUIRED");
        String path = "/projects/" + created.required("id").textValue();
        request.put("submissionPptMode", "MAYBE");
        assertHttpStatusAndBodyCode(performPostJson("/projects", admin, request), 400, 400);
        assertHttpStatusAndBodyCode(performPutJson(path, admin, Map.of("submissionPptMode", "")), 400, 400);
        var explicitNull = objectMapper.createObjectNode().putNull("submissionPptMode");
        assertHttpStatusAndBodyCode(performPutJson(path, admin, explicitNull), 400, 400);
        assertThat(success(performGet(path, admin)).path("submissionPptMode").textValue()).isEqualTo("REQUIRED");
    }

    @Test
    void optionalAndDisabledModesSurvivePartialUpdatesAndAppearOnStudentProjects() throws Exception {
        String admin = login(ADMIN).token();
        String student = login(NORMAL).token();
        var request = createRequest();
        request.put("submissionPptMode", "OPTIONAL");
        var created = success(performPostJson("/projects", admin, request));
        String id = created.required("id").textValue();
        String path = "/projects/" + id;
        assertThat(created.path("submissionPptMode").textValue()).isEqualTo("OPTIONAL");
        assertStudentMode(student, id, "OPTIONAL");
        success(performPutJson(path, admin, Map.of("submissionPptMode", "DISABLED")));
        success(performPutJson(path, admin, Map.of("description", "调整说明")));
        var detail = success(performGet(path, admin));
        assertThat(detail.path("submissionPptMode").textValue()).isEqualTo("DISABLED");
        assertThat(detail.path("submissionRequired").booleanValue()).isTrue();
        var projects = success(performGet("/projects?keyWords=答辩配置验证", admin)).required("list");
        assertThat(projects).anySatisfy(project -> {
            assertThat(project.path("id").textValue()).isEqualTo(id);
            assertThat(project.path("submissionPptMode").textValue()).isEqualTo("DISABLED");
        });
        assertStudentMode(student, id, "DISABLED");
    }

    private void assertStudentMode(String student, String id, String mode) throws Exception {
        var studentProjects = success(performGet("/submissions/my/projects", student));
        assertThat(studentProjects).anySatisfy(project -> {
            assertThat(project.path("id").textValue()).isEqualTo(id);
            assertThat(project.path("submissionPptMode").textValue()).isEqualTo(mode);
            assertThat(project.path("submissionRequired").booleanValue()).isTrue();
        });
    }
}
