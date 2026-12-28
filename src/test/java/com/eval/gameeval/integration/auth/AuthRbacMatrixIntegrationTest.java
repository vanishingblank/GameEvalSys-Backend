package com.eval.gameeval.integration.auth;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 四角色（super_admin/admin/scorer/normal）核心读写权限矩阵集成测试。
 * <p>
 * 覆盖认证层 401/403/404、管理端接口收紧、项目归属（project_scorer）、
 * 统计/导出、用户管理、打分记录、提交记录越权与 admin 创建 super_admin 提权修复。
 */
@DisplayName("RBAC 四角色权限矩阵集成测试")
class AuthRbacMatrixIntegrationTest extends BaseAuthWebIntegrationTest {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    // ---------------------------------------------------------------- 认证层状态码

    @Test
    @DisplayName("未认证请求返回 401，未知路由返回 404")
    void unauthenticatedRequestsReturn401AndUnknownRoutesReturn404() throws Exception {
        for (String url : List.of(
                "/auth/me", "/auth/routes", "/auth/sessions/me",
                "/users", "/projects", "/projects/" + PROJECT_A,
                "/admin/monitor/overview", "/admin/monitor/stream",
                "/statistics/platform", "/scoring/overview")) {
            MvcResult result = performGet(url, null);
            assertHttpStatusAndBodyCode(result, 401, 401);
        }

        // 未知路由：未认证时也应是 404，而不是 401
        assertHttpStatusAndBodyCode(performGet("/definitely-not-found-xyz", null), 404, 404);

        // 伪造/损坏的 Bearer Token 视为未认证
        MvcResult invalid = mockMvc.perform(get("/auth/me")
                .header("Authorization", "Bearer invalid.token.value")).andReturn();
        assertHttpStatusAndBodyCode(invalid, 401, 401);
    }

    @Test
    @DisplayName("已认证用户访问未知路由返回 404")
    void authenticatedUnknownRouteReturns404() throws Exception {
        AuthSession normal = login(NORMAL);
        assertHttpStatusAndBodyCode(performGet("/definitely-not-found-xyz", normal.token()), 404, 404);
    }

    @Test
    @DisplayName("accessToken 查询参数回退仅对 SSE 生效，普通接口忽略")
    void queryParamTokenFallbackOnlyForSse() throws Exception {
        AuthSession normal = login(NORMAL);
        AuthSession superAdmin = login(SUPER_ADMIN);
        assertHttpStatusAndBodyCode(performGet("/auth/me?accessToken=" + normal.token(), null), 401, 401);
        assertHttpStatusAndBodyCode(
                performGet("/admin/monitor/overview?accessToken=" + superAdmin.token(), null), 401, 401);
    }

    // ---------------------------------------------------------------- Auth 自有接口

    @Test
    @DisplayName("四角色均可访问 /auth/me、/auth/routes、/auth/sessions/me，且不泄露敏感字段")
    void allRolesCanAccessOwnAuthEndpoints() throws Exception {
        Map<String, ExpectedProfile> expectations = new LinkedHashMap<>();
        expectations.put(SUPER_ADMIN, new ExpectedProfile(1L, "super_admin", "menu:super-monitor-server:view", "super-monitor-server"));
        expectations.put(ADMIN, new ExpectedProfile(2L, "admin", "menu:admin-project:view", "admin-project"));
        expectations.put(SCORER, new ExpectedProfile(3L, "scorer", "menu:scoring-list:view", "scoring-list"));
        expectations.put(NORMAL, new ExpectedProfile(4L, "normal", "menu:home:view", "home"));

        for (Map.Entry<String, ExpectedProfile> entry : expectations.entrySet()) {
            AuthSession session = login(entry.getKey());
            ExpectedProfile expected = entry.getValue();

            MvcResult meResult = performGet("/auth/me", session.token());
            assertThat(meResult.getResponse().getStatus()).isEqualTo(200);
            String meRaw = meResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
            JsonNode me = objectMapper.readTree(meRaw);
            assertThat(me.path("code").asInt()).isEqualTo(200);
            assertThat(me.path("data").path("id").asLong()).isEqualTo(expected.id());
            assertThat(me.path("data").path("role").asText()).isEqualTo(expected.role());
            assertThat(me.path("data").path("roles").toString()).contains(expected.role());
            assertThat(me.path("data").path("permissions").toString()).contains(expected.permission());
            assertThat(meRaw).doesNotContain("password").doesNotContain(session.token());

            MvcResult routesResult = performGet("/auth/routes", session.token());
            assertThat(routesResult.getResponse().getStatus()).isEqualTo(200);
            JsonNode routesBody = readJson(routesResult);
            assertThat(routesBody.path("code").asInt()).isEqualTo(200);
            Set<String> menuCodes = collectMenuCodes(routesBody.path("data"));
            assertThat(menuCodes).contains(expected.menuCode());
            if ("normal".equals(expected.role())) {
                assertThat(menuCodes).containsExactlyInAnyOrder("home", "normal-submission", "classroom-peer-scoring");
            } else if ("scorer".equals(expected.role())) {
                assertThat(menuCodes).contains("home", "scoring-list", "scoring-project", "scoring-submissions");
                assertThat(menuCodes).doesNotContain("admin-project", "super-monitor-server");
            } else if ("admin".equals(expected.role())) {
                assertThat(menuCodes).contains("admin-project", "admin-user", "scoring-submissions",
                        "scoring-list", "scoring-project");
                assertThat(routesBody.path("data").findValuesAsText("routeName")).contains("scoringRoot", "projectScoring");
                assertThat(menuCodes).doesNotContain("super-monitor-server", "super-admin-menu-management",
                        "super-ai-settings");
            } else {
                assertThat(menuCodes).contains("super-monitor-server", "super-admin-menu-management",
                        "scoring-submissions", "super-ai-settings");
            }

            MvcResult sessionsResult = performGet("/auth/sessions/me", session.token());
            assertThat(sessionsResult.getResponse().getStatus()).isEqualTo(200);
            String sessionsRaw = sessionsResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
            JsonNode sessionsBody = objectMapper.readTree(sessionsRaw);
            assertThat(sessionsBody.path("code").asInt()).isEqualTo(200);
            assertThat(sessionsBody.path("data").isArray()).isTrue();
            assertThat(sessionsBody.path("data").size()).isGreaterThanOrEqualTo(1);
            assertThat(sessionsRaw)
                    .doesNotContain("password")
                    .doesNotContain(session.token())
                    .doesNotContain(String.valueOf(session.refreshToken()));
        }
    }

    // ---------------------------------------------------------------- 用户管理

    @Test
    @DisplayName("用户管理接口仅管理员可访问，自助改密对所有已认证角色开放")
    void userManagementIsAdminOnlyAndSelfPasswordIsOpenToAllRoles() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        Map<String, Object> batchQuery = Map.of("ids", List.of(3, 4), "includeDisabled", false);

        for (AuthSession privileged : List.of(superAdmin, admin)) {
            assertHttpStatusAndBodyCode(performGet("/users", privileged.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/users/overview", privileged.token()), 200, 200);
            MvcResult batch = performPostJson("/users/batch-query", privileged.token(), batchQuery);
            assertHttpStatusAndBodyCode(batch, 200, 200);
            String raw = batch.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(raw).doesNotContain("password");
        }

        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/users", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/users/overview", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/users/batch-query", nonAdmin.token(), batchQuery), 403, 403);
            assertHttpStatusAndBodyCode(performPutJson("/users/4", nonAdmin.token(), Map.of("name", "x")), 403, 403);
            assertHttpStatusAndBodyCode(mockMvc.perform(delete("/users/4")
                    .header("Authorization", bearer(nonAdmin.token()))).andReturn(), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/users", nonAdmin.token(), Map.of(
                    "users", List.of(Map.of(
                            "username", "rbac_forbidden", "password", "Secret123!",
                            "name", "越权", "role", "scorer")))), 403, 403);
        }

        // /users/me/password 对所有角色开放：旧密码错误进入业务校验（400）而非 401/403
        Map<String, Object> wrongOldPassword = Map.of("oldPassword", "wrong-old-pass", "newPassword", "new-pass-123");
        for (AuthSession anyRole : List.of(superAdmin, admin, scorer, normal)) {
            MvcResult selfPassword = performPutJson("/users/me/password", anyRole.token(), wrongOldPassword);
            assertHttpStatusAndBodyCode(selfPassword, 200, 400);
            assertThat(readJson(selfPassword).path("message").asText()).contains("旧密码");
        }

        // 既有防越权规则：admin 不能删除 super_admin，批量禁用 super_admin 被跳过
        assertHttpStatusAndBodyCode(mockMvc.perform(delete("/users/1")
                .header("Authorization", bearer(admin.token()))).andReturn(), 200, 403);
        MvcResult batchDisableSuper = performPutJson("/users/batch-status", admin.token(),
                Map.of("userIds", List.of(1), "isEnabled", false));
        assertHttpStatusAndBodyCode(batchDisableSuper, 200, 200);
        assertThat(readJson(batchDisableSuper).path("data").path("successCount").asInt()).isZero();
        assertThat(readJson(batchDisableSuper).path("data").path("failedIds").toString()).contains("1");

        // admin 批量禁用普通用户成功，被禁用用户无法登录
        MvcResult batchDisableScorer2 = performPutJson("/users/batch-status", admin.token(),
                Map.of("userIds", List.of(9005), "isEnabled", false));
        assertHttpStatusAndBodyCode(batchDisableScorer2, 200, 200);
        assertThat(readJson(batchDisableScorer2).path("data").path("successCount").asInt()).isEqualTo(1);
        MvcResult disabledScorer2Login = mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", SCORER2, "password", PASSWORD)))).andReturn();
        assertHttpStatusAndBodyCode(disabledScorer2Login, 200, 401);

        // admin 删除普通用户成功，被删除用户无法登录
        assertHttpStatusAndBodyCode(mockMvc.perform(delete("/users/4")
                .header("Authorization", bearer(admin.token()))).andReturn(), 200, 200);
        MvcResult deletedNormalLogin = mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", NORMAL, "password", PASSWORD)))).andReturn();
        assertHttpStatusAndBodyCode(deletedNormalLogin, 200, 401);
    }

    @Test
    @DisplayName("admin 不能创建 super_admin（提权修复）；super_admin 可创建 super_admin")
    void adminCannotCreateSuperAdminButSuperAdminCan() throws Exception {
        AuthSession admin = login(ADMIN);
        AuthSession superAdmin = login(SUPER_ADMIN);

        // admin 尝试创建 super_admin：被拒绝且账号未被创建
        Map<String, Object> evilPayload = Map.of("users", List.of(Map.of(
                "username", "rbac_evil_super", "password", "Secret123!",
                "name", "越权超管", "role", "super_admin")));
        MvcResult denied = performPostJson("/users", admin.token(), evilPayload);
        assertHttpStatusAndBodyCode(denied, 200, 400);
        assertThat(readJson(denied).path("message").asText()).contains("无权创建超级管理员");

        // 被拒绝的账号不可登录
        MvcResult evilLogin = mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", "rbac_evil_super", "password", "Secret123!")))).andReturn();
        assertHttpStatusAndBodyCode(evilLogin, 200, 401);

        // 非法角色在参数校验阶段被拒绝
        Map<String, Object> invalidRolePayload = Map.of("users", List.of(Map.of(
                "username", "rbac_bad_role", "password", "Secret123!",
                "name", "非法角色", "role", "root")));
        assertHttpStatusAndBodyCode(performPostJson("/users", admin.token(), invalidRolePayload), 400, 400);

        // admin 可创建合法角色用户，且新用户可登录
        Map<String, Object> scorerPayload = Map.of("users", List.of(Map.of(
                "username", "rbac_new_scorer", "password", "Secret123!",
                "name", "新评审", "role", "scorer", "isEnabled", true)));
        MvcResult created = performPostJson("/users", admin.token(), scorerPayload);
        assertHttpStatusAndBodyCode(created, 200, 200);
        assertThat(readJson(created).path("data").get(0).path("username").asText()).isEqualTo("rbac_new_scorer");
        MvcResult newLogin = mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", "rbac_new_scorer", "password", "Secret123!")))).andReturn();
        assertHttpStatusAndBodyCode(newLogin, 200, 200);

        // super_admin 仍可创建 super_admin
        Map<String, Object> superPayload = Map.of("users", List.of(Map.of(
                "username", "rbac_super_new", "password", "Secret123!",
                "name", "新超管", "role", "super_admin", "isEnabled", true)));
        assertHttpStatusAndBodyCode(performPostJson("/users", superAdmin.token(), superPayload), 200, 200);
        AuthSession newSuper = login("rbac_super_new", "Secret123!");
        assertHttpStatusAndBodyCode(performGet("/admin/menus", newSuper.token()), 200, 200);

        // 既有规则保持：admin 不能把其他用户提升为 super_admin
        assertHttpStatusAndBodyCode(performPutJson("/users/4", admin.token(),
                Map.of("role", "super_admin")), 200, 403);
        assertHttpStatusAndBodyCode(performPutJson("/users/4", admin.token(),
                Map.of("role", "not_a_role")), 400, 400);
    }

    // ---------------------------------------------------------------- 项目权限与归属

    @Test
    @DisplayName("项目管理接口仅管理员可访问（列表/概览/创建/更新/结束）")
    void projectManagementEndpointsAreAdminOnly() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        for (AuthSession privileged : List.of(superAdmin, admin)) {
            assertHttpStatusAndBodyCode(performGet("/projects", privileged.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/projects/overview", privileged.token()), 200, 200);
        }

        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/projects", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/projects/overview", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/projects", nonAdmin.token(), Map.of()), 403, 403);
            assertHttpStatusAndBodyCode(performPutJson("/projects/" + PROJECT_A, nonAdmin.token(),
                    Map.of("name", "越权")), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/projects/" + PROJECT_A + "/end", nonAdmin.token(),
                    Map.of()), 403, 403);
        }
        // 尾斜杠路径不能绕过管理端限制（MVC 默认不匹配尾斜杠时应为 404；若匹配则必须仍为 403）
        for (String trailingSlashPath : List.of("/projects/", "/projects/overview/", "/users/", "/groups/")) {
            MvcResult trailing = performGet(trailingSlashPath, normal.token());
            assertThat(trailing.getResponse().getStatus())
                    .as("trailing slash path %s", trailingSlashPath)
                    .isIn(403, 404);
        }

        // admin 创建项目成功（使用夹具中的评审组 9001 -> scorer 3）
        Map<String, Object> createPayload = new LinkedHashMap<>();
        createPayload.put("name", "RBAC创建项目");
        createPayload.put("description", "RBAC 集成测试创建");
        createPayload.put("startDate", LocalDateTime.now().minusDays(1).format(DATE_TIME_FORMATTER));
        createPayload.put("endDate", LocalDateTime.now().plusDays(1).format(DATE_TIME_FORMATTER));
        createPayload.put("standardId", STANDARD_ID);
        createPayload.put("groupIds", List.of(GROUP_B));
        createPayload.put("reviewerGroupId", REVIEWER_GROUP_A);
        createPayload.put("isEnabled", true);
        createPayload.put("maliciousRuleType", "AUTO");
        MvcResult created = performPostJson("/projects", admin.token(), createPayload);
        assertHttpStatusAndBodyCode(created, 200, 200);
        JsonNode createdData = readJson(created).path("data");
        assertThat(createdData.path("id").asLong()).isPositive();
        assertThat(createdData.path("scorerIds").toString()).contains("3");

        // admin 更新与结束项目成功
        assertHttpStatusAndBodyCode(performPutJson("/projects/" + PROJECT_B, admin.token(),
                Map.of("name", "认证测试项目B-更新")), 200, 200);
        assertHttpStatusAndBodyCode(performPostJson("/projects/" + PROJECT_B + "/end", admin.token(), Map.of()),
                200, 200);
    }

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("项目标准 ID 在创建、改名、评分列表与标准详情中保留相邻大整数")
    void projectStandardIdsRoundTripWithoutLosingPrecision() throws Exception {
        long firstStandardId = 9007199254740992L;
        long secondStandardId = 9007199254740993L;
        long firstIndicatorId = 9101L;
        long secondIndicatorId = 9102L;
        jdbcTemplate.update("INSERT INTO scoring_standard (id, creator_id, name) VALUES (?, 1, ?), (?, 1, ?)",
                firstStandardId, "相邻标准 A", secondStandardId, "相邻标准 B");
        jdbcTemplate.update("""
                INSERT INTO scoring_indicator_category (id, standard_id, name, sort)
                VALUES (9101, ?, '类别 A', 0), (9102, ?, '类别 B', 0)
                """, firstStandardId, secondStandardId);
        jdbcTemplate.update("""
                INSERT INTO scoring_indicator (id, standard_id, category_id, name, min_score, max_score, sort)
                VALUES (?, ?, 9101, '指标 A', 0, 100, 0), (?, ?, 9102, '指标 B', 0, 100, 0)
                """, firstIndicatorId, firstStandardId, secondIndicatorId, secondStandardId);

        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        var startDate = LocalDateTime.now().minusDays(1).format(DATE_TIME_FORMATTER);
        var endDate = LocalDateTime.now().plusDays(1).format(DATE_TIME_FORMATTER);
        for (long standardId : List.of(firstStandardId, secondStandardId)) {
            String expectedId = Long.toString(standardId);
            MvcResult created = performPostJson("/projects", admin.token(), Map.of(
                    "name", "相邻标准项目 " + expectedId,
                    "startDate", startDate, "endDate", endDate,
                    "standardId", expectedId, "groupIds", List.of(GROUP_B),
                    "reviewerGroupId", REVIEWER_GROUP_A));
            assertHttpStatusAndBodyCode(created, 200, 200);
            JsonNode createdData = readJson(created).path("data");
            assertThat(createdData.path("standardId").textValue()).isEqualTo(expectedId);
            long projectId = createdData.path("id").asLong();
            assertThat(projectId).isPositive();
            String projectPath = "/projects/" + projectId;
            String renamed = "已改名 " + expectedId;
            assertHttpStatusAndBodyCode(performPutJson(projectPath, admin.token(), Map.of("name", renamed)), 200, 200);

            MvcResult detail = performGet(projectPath, scorer.token());
            assertHttpStatusAndBodyCode(detail, 200, 200);
            JsonNode detailData = readJson(detail).path("data");
            assertThat(detailData.path("name").asText()).isEqualTo(renamed);
            assertThat(detailData.path("standardId").textValue()).isEqualTo(expectedId);

            MvcResult projects = performGet("/projects/authorized?page=1&size=50", scorer.token());
            assertHttpStatusAndBodyCode(projects, 200, 200);
            assertThat(readJson(projects).path("data").path("list"))
                    .anySatisfy(project -> {
                        assertThat(project.path("id").asLong()).isEqualTo(projectId);
                        assertThat(project.path("standardId").textValue()).isEqualTo(expectedId);
                    });

            MvcResult standard = performGet("/scoring-standards/" + expectedId, scorer.token());
            assertHttpStatusAndBodyCode(standard, 200, 200);
            JsonNode standardData = readJson(standard).path("data");
            assertThat(standardData.path("id").textValue()).isEqualTo(expectedId);
            String expectedIndicatorId = Long.toString(standardId == firstStandardId ? firstIndicatorId : secondIndicatorId);
            assertThat(standardData.path("indicators").path(0).path("id").textValue()).isEqualTo(expectedIndicatorId);
            MvcResult scored = performPostJson("/scoring/records", scorer.token(), Map.of(
                    "projectId", projectId, "groupId", GROUP_B,
                    "scores", List.of(Map.of("indicatorId", expectedIndicatorId, "score", 85))));
            assertHttpStatusAndBodyCode(scored, 200, 200);
        }
    }

    @Test
    @DisplayName("项目详情归属：管理员或已分配 scorer 可读，其他角色 403 且不泄露项目是否存在")
    void projectDetailOwnershipIsScopedToAssignedScorerOrAdmin() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession scorer2 = login(SCORER2);
        AuthSession normal = login(NORMAL);

        // 管理员：任意项目
        for (AuthSession privileged : List.of(superAdmin, admin)) {
            assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A, privileged.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_B, privileged.token()), 200, 200);
            // 存在的路径但项目不存在 -> 404
            assertHttpStatusAndBodyCode(performGet("/projects/999999", privileged.token()), 200, 404);
        }

        // 已分配 scorer：只能看自己项目
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A, scorer.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_B, scorer.token()), 200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_B, scorer2.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A, scorer2.token()), 200, 403);

        // 普通用户与未分配项目：403；不存在的项目同样返回 403，避免存在性探测
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A, normal.token()), 200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/999999", scorer.token()), 200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/999999", normal.token()), 200, 403);
    }

    @Test
    @DisplayName("授权项目列表、项目小组与个人打分记录遵循 project_scorer 归属")
    void projectScopedEndpointsRespectAssignment() throws Exception {
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession scorer2 = login(SCORER2);
        AuthSession normal = login(NORMAL);

        // /projects/authorized 只返回当前用户被分配的项目
        assertThat(projectIds(performGet("/projects/authorized?page=1&size=50", scorer.token())))
                .containsExactly(PROJECT_A);
        assertThat(projectIds(performGet("/projects/authorized?page=1&size=50", scorer2.token())))
                .containsExactly(PROJECT_B);
        assertThat(projectIds(performGet("/projects/authorized?page=1&size=50", normal.token()))).isEmpty();
        assertThat(projectIds(performGet("/projects/authorized?page=1&size=50", admin.token()))).isEmpty();

        // /projects/{id}/groups：已分配 scorer 或管理员
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/groups", scorer.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_B + "/groups", scorer.token()), 200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_B + "/groups", scorer2.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/groups", normal.token()), 200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/groups", admin.token()), 200, 200);

        // /projects/{id}/records：当前用户在该项目的打分记录，仅已分配 scorer
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/records?page=1&size=10", scorer.token()),
                200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/records?page=1&size=10", scorer2.token()),
                200, 403);
        assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/records?page=1&size=10", normal.token()),
                200, 403);
    }

    // ---------------------------------------------------------------- 统计与导出

    @Test
    @DisplayName("项目统计、分组指标统计与导出仅管理员可访问")
    void projectStatisticsAndExportsAreAdminOnly() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession scorer2 = login(SCORER2);
        AuthSession normal = login(NORMAL);

        List<String> protectedUrls = List.of(
                "/projects/" + PROJECT_A + "/statistics",
                "/projects/" + PROJECT_A + "/statistics/groups/" + GROUP_A,
                "/projects/" + PROJECT_A + "/export",
                "/projects/" + PROJECT_A + "/export/group-indicator-items",
                "/projects/" + PROJECT_A + "/export/abnormal-scores",
                "/statistics/platform"
        );

        for (AuthSession nonAdmin : List.of(scorer, scorer2, normal)) {
            for (String url : protectedUrls) {
                assertHttpStatusAndBodyCode(performGet(url, nonAdmin.token()), 403, 403);
            }
        }

        for (AuthSession privileged : List.of(superAdmin, admin)) {
            assertHttpStatusAndBodyCode(performGet("/projects/" + PROJECT_A + "/statistics", privileged.token()),
                    200, 200);
            assertHttpStatusAndBodyCode(
                    performGet("/projects/" + PROJECT_A + "/statistics/groups/" + GROUP_A, privileged.token()),
                    200, 200);
            assertHttpStatusAndBodyCode(performGet("/statistics/platform", privileged.token()), 200, 200);
        }

        // 导出：管理员可获取实际 Excel 流
        MvcResult export = performGet("/projects/" + PROJECT_A + "/export", admin.token());
        assertThat(export.getResponse().getStatus()).isEqualTo(200);
        assertThat(export.getResponse().getContentType()).contains("spreadsheetml");
        assertThat(export.getResponse().getContentAsByteArray().length).isPositive();

        MvcResult groupExport = performGet(
                "/projects/" + PROJECT_A + "/export/group-indicator-items", admin.token());
        assertThat(groupExport.getResponse().getStatus()).isEqualTo(200);
        assertThat(groupExport.getResponse().getContentType()).contains("spreadsheetml");
        assertThat(groupExport.getResponse().getContentAsByteArray().length).isPositive();

        // 仅管理员可访问的统计/导出接口不存在项目时由 service 返回 404，而不是先暴露 403/数据
        MvcResult notFoundExport = performGet("/projects/999999/export", admin.token());
        assertThat(notFoundExport.getResponse().getStatus()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- 小组 / 评审组 / 标准 / 打分

    @Test
    @DisplayName("小组、评审组、打分标准管理接口：管理员写、scorer 仅读标准")
    void groupReviewerGroupAndStandardPermissions() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        // 小组管理
        assertHttpStatusAndBodyCode(performGet("/groups", admin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/groups/overview", superAdmin.token()), 200, 200);
        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/groups", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/groups/overview", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/groups", nonAdmin.token(),
                    Map.of("name", "越权小组")), 403, 403);
        }
        assertHttpStatusAndBodyCode(performPostJson("/groups", admin.token(),
                Map.of("name", "RBAC小组", "description", "x", "isEnabled", 1)), 200, 200);

        // 评审组管理
        assertHttpStatusAndBodyCode(performGet("/reviewer-groups", admin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/reviewer-groups/" + REVIEWER_GROUP_A, superAdmin.token()), 200, 200);
        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/reviewer-groups", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/reviewer-groups/" + REVIEWER_GROUP_A, nonAdmin.token()),
                    403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/reviewer-groups", nonAdmin.token(),
                    Map.of("name", "越权评审组", "memberIds", List.of(3))), 403, 403);
        }
        assertHttpStatusAndBodyCode(performPostJson("/reviewer-groups", admin.token(),
                Map.of("name", "RBAC评审组", "memberIds", List.of(3))), 200, 200);

        // 打分标准：读（列表/详情）对 scorer 开放；写与概览仅管理员
        for (AuthSession anyRole : List.of(superAdmin, admin, scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/scoring-standards?page=1&size=10", anyRole.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/scoring-standards/" + STANDARD_ID, anyRole.token()), 200, 200);
        }
        Map<String, Object> standardPayload = Map.of(
                "name", "RBAC标准-" + System.nanoTime(),
                "categories", List.of(Map.of(
                        "name", "分类",
                        "description", "desc",
                        "indicators", List.of(Map.of(
                                "name", "指标", "description", "desc", "minScore", 0, "maxScore", 10)))));
        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/scoring-standards/overview", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/scoring-standards", nonAdmin.token(), standardPayload),
                    403, 403);
            assertHttpStatusAndBodyCode(performPutJson("/scoring-standards/" + STANDARD_ID, nonAdmin.token(),
                    Map.of("name", "越权标准")), 403, 403);
        }
        assertHttpStatusAndBodyCode(performGet("/scoring-standards/overview", admin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performPostJson("/scoring-standards", admin.token(), standardPayload), 200, 200);
        assertHttpStatusAndBodyCode(performPutJson("/scoring-standards/" + STANDARD_ID, admin.token(),
                Map.of("name", "认证测试打分标准-更新")), 200, 200);
    }

    @Test
    @DisplayName("打分记录：已分配 scorer 可提交/查询自己的记录，其他角色越权被拒")
    void scoringRecordPermissionsAndOwnership() throws Exception {
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession scorer2 = login(SCORER2);
        AuthSession normal = login(NORMAL);

        // 查询自己的打分记录
        MvcResult own = performGet("/scoring/records?projectId=" + PROJECT_A + "&groupId=" + GROUP_A, scorer.token());
        assertHttpStatusAndBodyCode(own, 200, 200);
        assertThat(readJson(own).path("data").path("totalScore").decimalValue()).isEqualByComparingTo("80.00");

        // 其他角色查不到别人的记录（不泄露）
        assertHttpStatusAndBodyCode(performGet(
                "/scoring/records?projectId=" + PROJECT_A + "&groupId=" + GROUP_A, scorer2.token()), 200, 404);
        assertHttpStatusAndBodyCode(performGet(
                "/scoring/records?projectId=" + PROJECT_A + "&groupId=" + GROUP_A, normal.token()), 200, 404);
        assertHttpStatusAndBodyCode(performGet(
                "/scoring/records?projectId=" + PROJECT_A + "&groupId=" + GROUP_A, admin.token()), 200, 404);

        // 提交打分：已分配 scorer 成功
        Map<String, Object> scorePayload = Map.of(
                "projectId", PROJECT_A,
                "groupId", GROUP_A,
                "scores", List.of(Map.of("indicatorId", 9001, "score", 85)));
        assertHttpStatusAndBodyCode(performPostJson("/scoring/records", scorer.token(), scorePayload), 200, 200);

        // 未分配 scorer / normal / admin 均不可提交
        for (AuthSession forbidden : List.of(scorer2, normal, admin)) {
            assertHttpStatusAndBodyCode(performPostJson("/scoring/records", forbidden.token(), scorePayload), 200, 403);
        }
        // 未认证
        MvcResult unauth = mockMvc.perform(post("/scoring/records")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(scorePayload))).andReturn();
        assertHttpStatusAndBodyCode(unauth, 401, 401);
    }

    @Test
    @DisplayName("平台统计与打分概览：平台统计仅管理员，个人打分概览对所有角色开放")
    void platformStatisticsAndScoringOverview() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        assertHttpStatusAndBodyCode(performGet("/statistics/platform", superAdmin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/statistics/platform", admin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/statistics/platform", scorer.token()), 403, 403);
        assertHttpStatusAndBodyCode(performGet("/statistics/platform", normal.token()), 403, 403);

        for (AuthSession anyRole : List.of(superAdmin, admin, scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/scoring/overview", anyRole.token()), 200, 200);
        }
    }

    // ---------------------------------------------------------------- 提交数据隔离

    @Test
    @DisplayName("提交记录接口仅返回当前用户数据，跨用户读取返回 404")
    void submissionEndpointsAreScopedToCurrentUser() throws Exception {
        AuthSession normal = login(NORMAL);
        AuthSession normal2 = login(NORMAL2);
        AuthSession scorer = login(SCORER);

        // 自己的评分结果
        MvcResult ownScore = performGet("/submissions/my/score?submissionId=" + SUBMISSION_USER4, normal.token());
        assertHttpStatusAndBodyCode(ownScore, 200, 200);
        assertThat(readJson(ownScore).path("data").path("totalScore").decimalValue()).isEqualByComparingTo("88.50");

        // 他人的提交记录不可读
        assertHttpStatusAndBodyCode(performGet(
                "/submissions/my/score?submissionId=" + SUBMISSION_USER9006, normal.token()), 200, 404);
        assertHttpStatusAndBodyCode(performGet(
                "/submissions/my/score?submissionId=" + SUBMISSION_USER4, normal2.token()), 200, 404);
        assertHttpStatusAndBodyCode(performGet(
                "/submissions/my/score?submissionId=" + SUBMISSION_USER4, scorer.token()), 200, 404);

        // 我的提交记录/历史只返回本人
        MvcResult my = performGet("/submissions/my?projectId=" + PROJECT_A, normal.token());
        assertHttpStatusAndBodyCode(my, 200, 200);
        assertThat(readJson(my).path("data").path("id").asLong()).isEqualTo(SUBMISSION_USER4);
        MvcResult my2 = performGet("/submissions/my?projectId=" + PROJECT_A, normal2.token());
        assertHttpStatusAndBodyCode(my2, 200, 200);
        assertThat(readJson(my2).path("data").path("id").asLong()).isEqualTo(SUBMISSION_USER9006);

        MvcResult history = performGet("/submissions/my/history?page=1&size=10", normal.token());
        assertHttpStatusAndBodyCode(history, 200, 200);
        assertThat(readJson(history).path("data").path("list").size()).isEqualTo(1);
        assertThat(readJson(history).path("data").path("list").get(0).path("id").asLong())
                .isEqualTo(SUBMISSION_USER4);

        // 可提交项目列表：该项目 allow_submission=1
        MvcResult projects = performGet("/submissions/my/projects", normal.token());
        assertHttpStatusAndBodyCode(projects, 200, 200);
        assertThat(readJson(projects).path("data").toString()).contains(String.valueOf(PROJECT_A));
    }

    // ---------------------------------------------------------------- 管理端会话 / 监控 / 菜单

    @Test
    @DisplayName("在线用户与会话管理为 admin+；监控、菜单、Actuator 为 super_admin 专属")
    void adminSessionMonitorMenuAndActuatorPermissions() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        // admin + super_admin
        for (AuthSession privileged : List.of(superAdmin, admin)) {
            assertHttpStatusAndBodyCode(performGet("/admin/online-users?page=1&size=10", privileged.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/admin/online-users/overview", privileged.token()), 200, 200);
            assertHttpStatusAndBodyCode(performGet("/admin/sessions?userId=3", privileged.token()), 200, 200);
        }
        for (AuthSession nonAdmin : List.of(scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/admin/online-users?page=1&size=10", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/admin/online-users/overview", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/admin/sessions?userId=3", nonAdmin.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/admin/sessions/any-sid/kick", nonAdmin.token(), Map.of()),
                    403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/admin/users/3/kick-all", nonAdmin.token(), Map.of()),
                    403, 403);
        }

        // super_admin 专属
        assertHttpStatusAndBodyCode(performGet("/admin/menus", superAdmin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/admin/monitor/overview", superAdmin.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/admin/monitor/health", superAdmin.token()), 200, 200);
        // Actuator 使用标准健康检查响应（非 ResponseVO 包装）
        MvcResult actuatorHealth = performGet("/actuator/health", superAdmin.token());
        assertThat(actuatorHealth.getResponse().getStatus()).isEqualTo(200);
        assertThat(actuatorHealth.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("UP");

        for (AuthSession notSuper : List.of(admin, scorer, normal)) {
            assertHttpStatusAndBodyCode(performGet("/admin/menus", notSuper.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPostJson("/admin/menus", notSuper.token(), Map.of()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/admin/monitor/overview", notSuper.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/admin/monitor/stream", notSuper.token()), 403, 403);
            assertHttpStatusAndBodyCode(performGet("/actuator/health", notSuper.token()), 403, 403);
        }

        // 未认证访问 Actuator / 监控
        assertHttpStatusAndBodyCode(performGet("/actuator/health", null), 401, 401);
        assertHttpStatusAndBodyCode(performGet("/admin/menus", null), 401, 401);
    }

    // ---------------------------------------------------------------- helpers

    private List<Long> projectIds(MvcResult result) throws Exception {
        assertHttpStatusAndBodyCode(result, 200, 200);
        JsonNode list = readJson(result).path("data").path("list");
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : list) {
            ids.add(item.path("id").asLong());
        }
        return ids;
    }

    private Set<String> collectMenuCodes(JsonNode nodes) {
        Set<String> codes = new HashSet<>();
        if (nodes == null || !nodes.isArray()) {
            return codes;
        }
        for (JsonNode node : nodes) {
            String code = node.path("menuCode").asText(null);
            if (code != null && !code.isEmpty()) {
                codes.add(code);
            }
            codes.addAll(collectMenuCodes(node.path("children")));
        }
        return codes;
    }

    private record ExpectedProfile(long id, String role, String permission, String menuCode) {
    }
}
