package com.eval.gameeval.integration.service;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest;
import com.eval.gameeval.service.PeerRosterService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PeerRosterWebIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String URL = "/projects/9002/peer-roster";
    private static final Map<String, String> FIRST = Map.of("userId", "3", "groupId", "9002");
    private static final Map<String, String> SECOND = Map.of("userId", "9005", "groupId", "9001");

    @Resource
    private JdbcTemplate jdbc;
    @Resource
    private PeerRosterService service;

    private void addAssignments() {
        jdbc.update("INSERT INTO project_group(project_id,group_info_id) VALUES(9002,9001)");
        jdbc.update("INSERT INTO project_scorer(project_id,user_id) VALUES(9002,3)");
    }

    private JsonNode success(MvcResult response) throws Exception {
        assertHttpStatusAndBodyCode(response, 200, 200);
        return readJson(response).required("data");
    }

    private void assertConflict(MvcResult response) throws Exception {
        assertHttpStatusAndBodyCode(response, 200, 409);
        assertThat(readJson(response).required("retryable").booleanValue()).isFalse();
    }

    private Map<String, Object> roster(String revision) {
        return Map.of("revision", revision, "groupIds", List.of("9001", "9002"), "members", List.of(FIRST, SECOND));
    }

    @Test
    void staleCandidatesCannotExpandTargetsBeforeFirstSave() throws Exception {
        addAssignments();
        String token = login(ADMIN).token();
        JsonNode before = success(performGet(URL, token));
        assertThat(before.required("groups")).hasSize(2);
        jdbc.update("INSERT INTO project_group_info(id,name) VALUES (9099,'新增')");
        jdbc.update("INSERT INTO project_group(project_id,group_info_id) VALUES(9002,9099)");
        assertConflict(performPutJson(URL, token, Map.of("revision", before.required("revision").textValue(),
                "groupIds", List.of("9001", "9002"), "members", List.of(FIRST, SECOND))));
        assertThat(success(performGet(URL, token)).required("enabled").booleanValue()).isFalse();
    }

    @Test
    void oneDisabledAccountAlsoBlocksAnOtherwiseValidRoster() throws Exception {
        addAssignments();
        String token = login(ADMIN).token();
        jdbc.update("UPDATE sys_user SET is_enabled=0 WHERE id=9005");
        JsonNode before = success(performGet(URL, token));
        assertThat(before.at("/members/0/available").booleanValue()).isTrue();
        assertThat(before.at("/members/1/available").booleanValue()).isFalse();
        assertThat(before.required("editable").booleanValue()).isFalse();
        assertHttpStatusAndBodyCode(performPutJson(URL, token, roster("0")), 200, 400);
        assertThat(success(performGet(URL, token)).required("revision").textValue()).isEqualTo("0");
    }

    @Test
    void onlyDeletedScorerCannotEnablePeerScoring() throws Exception {
        String token = login(ADMIN).token();
        jdbc.update("INSERT INTO project_group(project_id,group_info_id) VALUES(9002,9001)");
        jdbc.update("UPDATE sys_user SET is_deleted=1 WHERE id=9005");
        JsonNode before = success(performGet(URL, token));
        assertThat(before.required("editable").booleanValue()).isFalse();
        assertHttpStatusAndBodyCode(performPutJson(URL, token, Map.of("revision", "0",
                "groupIds", List.of("9001", "9002"), "members", List.of(SECOND))), 200, 400);
        assertThat(success(performGet(URL, token)).required("enabled").booleanValue()).isFalse();
    }

    @Test
    void assignedAdminSeesAllGroupsOnlyWhenManagingTheProject() throws Exception {
        addAssignments();
        jdbc.update("INSERT INTO project_scorer(project_id,user_id) VALUES(9002,2)");
        String admin = login(ADMIN).token();
        String scorer = login(SCORER).token();
        String groups = "/projects/9002/groups";
        success(performPutJson(URL, admin, Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members",
                List.of(FIRST, SECOND, Map.of("userId", "2", "groupId", "9001")))));
        assertThat(success(performGet(groups, admin))).hasSize(1);
        assertThat(success(performGet(groups, admin)).at("/0/id").textValue()).isEqualTo("9002");
        assertThat(success(performGet(groups + "?management=true", admin))).hasSize(2);
        assertHttpStatusAndBodyCode(performGet(groups + "?management=true", scorer), 200, 403);
        assertThat(success(performGet(groups, scorer))).hasSize(1);
        assertThat(success(performGet(groups, scorer)).at("/0/id").textValue()).isEqualTo("9001");
    }

    @Test
    void adminsExplicitlyEnableAndReassignBeforeScoring() throws Exception {
        addAssignments();
        String admin = login(ADMIN).token();
        JsonNode initial = success(performGet(URL, admin));
        assertThat(initial.required("projectId").textValue()).isEqualTo("9002");
        assertThat(initial.required("enabled").booleanValue()).isFalse();
        assertThat(initial.required("editable").booleanValue()).isTrue();
        assertThat(initial.required("revision").textValue()).isEqualTo("0");
        assertThat(initial.required("groups")).hasSize(2);
        assertThat(initial.at("/groups/0/groupId").textValue()).isEqualTo("9001");
        assertThat(initial.at("/groups/0/name").textValue()).isNotBlank();
        assertThat(initial.required("members")).hasSize(2);
        assertThat(initial.at("/members/0/userId").textValue()).isEqualTo("3");
        assertThat(initial.at("/members/0/username").textValue()).isEqualTo(SCORER);
        assertThat(initial.at("/members/0/name").textValue()).isNotBlank();
        // 两人的评审组编号恰好与项目小组编号相同，不能据此推断归属。
        assertThat(initial.at("/members/0/groupId").isNull()).isTrue();
        assertThat(initial.at("/members/1/groupId").isNull()).isTrue();
        assertThat(initial.at("/members/0/reviewOnly")).isEqualTo(objectMapper.valueToTree(false));

        JsonNode enabled = success(performPutJson(URL, admin, roster("0")));
        assertThat(enabled.required("enabled").booleanValue()).isTrue();
        assertThat(enabled.required("revision").textValue()).isEqualTo("1");
        assertThat(enabled.at("/members/0/groupId").textValue()).isEqualTo("9002");
        assertThat(enabled.at("/members/1/groupId").textValue()).isEqualTo("9001");
        String superAdmin = login(SUPER_ADMIN).token();
        assertThat(success(performGet(URL, superAdmin))).isEqualTo(enabled);
        Map<String, Object> reassigned = Map.of("revision", "1", "groupIds", List.of("9001", "9002"), "members", List.of(
                Map.of("userId", "9005", "groupId", "9002"),
                Map.of("userId", "3", "groupId", "9001")));
        JsonNode updated = success(performPutJson(URL, superAdmin, reassigned));
        assertThat(updated.required("revision").textValue()).isEqualTo("2");
        assertThat(updated.at("/members/0/groupId").textValue()).isEqualTo("9001");
        assertConflict(performPutJson(URL, admin, roster("1")));
        assertThat(success(performGet(URL, admin))).isEqualTo(updated);
    }

    @Test
    void onlyAnExplicitReviewerMayHaveNoHomeGroup() throws Exception {
        addAssignments();
        String token = login(ADMIN).token();
        for (var invalid : List.of(Map.of("userId", "9005"), Map.of("userId", "9005", "reviewOnly", false),
                Map.of("userId", "9005", "reviewOnly", true, "groupId", "9001"))) {
            assertHttpStatusAndBodyCode(performPutJson(URL, token, Map.of(
                    "revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(FIRST, invalid))), 200, 400);
        }
        var reviewer = objectMapper.createObjectNode().put("userId", "9005").put("reviewOnly", true).putNull("groupId");
        JsonNode enabled = success(performPutJson(URL, token, Map.of(
                "revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(FIRST, reviewer))));
        assertThat(enabled.at("/members/1/reviewOnly").booleanValue()).isTrue();
        assertThat(enabled.at("/members/1/groupId").isNull()).isTrue();
        assertThat(enabled.at("/members/0/reviewOnly")).isEqualTo(objectMapper.valueToTree(false));
        assertThat(success(performGet(URL, token))).isEqualTo(enabled);
    }

    @Test
    void databaseRejectsAmbiguousAssignmentsOutsidersAndForeignGroups() {
        jdbc.update("INSERT INTO project_peer_roster(project_id,revision) VALUES(9002,1)");
        String insert = "INSERT INTO project_peer_member(project_id,user_id,group_info_id,review_only) VALUES(9002,?,?,?)";
        assertThatThrownBy(() -> jdbc.update(insert, 9005, null, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 9005, 9002, true))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 9005, 9001, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 3, 9002, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_member WHERE project_id=9002", Long.class))
                .isZero();
    }

    @Test
    void serviceRechecksTheDatabaseRoleForReadsAndWrites() {
        addAssignments();
        var principal = UsernamePasswordAuthenticationToken.authenticated(3L, null,
                List.of(new SimpleGrantedAuthority("ROLE_admin")));
        SecurityContextHolder.getContext().setAuthentication(principal);
        try {
            var body = objectMapper.convertValue(roster("0"), PeerRosterRequest.class);
            assertThatThrownBy(() -> service.get(PROJECT_B)).isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> service.save(PROJECT_B, body)).isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getCode()).isEqualTo(403));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void studentsAndAnonymousCannotReadOrChangeAnyRoster() throws Exception {
        addAssignments();
        assertHttpStatusAndBodyCode(performGet(URL, null), 401, 401);
        assertHttpStatusAndBodyCode(performPutJson(URL, null, roster("0")), 401, 401);
        for (String username : List.of(SCORER, NORMAL)) {
            String token = login(username).token();
            assertHttpStatusAndBodyCode(performGet(URL, token), 403, 403);
            assertHttpStatusAndBodyCode(performPutJson(URL, token, roster("0")), 403, 403);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_roster WHERE project_id=9002", Long.class)).isZero();
    }

    @Test
    void requiresFullProjectRosterAndAtLeastTwoGroups() throws Exception {
        String token = login(ADMIN).token();
        assertHttpStatusAndBodyCode(performPutJson(URL, token, Map.of(
                "revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(Map.of("userId", "9005", "groupId", "9002")))), 200, 400);
        addAssignments();
        jdbc.update("INSERT INTO project_group_info(id,name) VALUES(9099,'其他项目的小组')");
        jdbc.update("INSERT INTO project_group(project_id,group_info_id) VALUES(9001,9099)");
        for (var members : List.of(List.of(FIRST), List.of(FIRST, FIRST),
                List.of(FIRST, Map.of("userId", "4", "groupId", "9001")),
                List.of(FIRST, Map.of("userId", "9005", "groupId", "9099")))) {
            assertHttpStatusAndBodyCode(performPutJson(URL, token,
                    Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", members)), 200, 400);
        }
        jdbc.update("DELETE FROM project_scorer WHERE project_id=9002");
        assertHttpStatusAndBodyCode(performPutJson(URL, token, roster("0")), 200, 400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_roster WHERE project_id=9002", Long.class))
                .isZero();
    }

    @Test
    void firstScoreFreezesBothLegacyAndEnabledRosters() throws Exception {
        String token = login(ADMIN).token();
        jdbc.update("INSERT INTO project_group(project_id,group_info_id) VALUES(9001,9002)");
        String existing = "/projects/9001/peer-roster";
        assertThat(success(performGet(existing, token)).required("editable").booleanValue()).isFalse();
        assertConflict(performPutJson(existing, token, Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(FIRST))));
        assertThat(success(performGet(existing, token)).required("enabled").booleanValue()).isFalse();

        addAssignments();
        success(performPutJson(URL, token, roster("0")));
        jdbc.update("INSERT INTO scoring_record(project_id,group_info_id,user_id,total_score) VALUES(9002,9001,3,60)");
        assertConflict(performPutJson(URL, token, Map.of("revision", "1", "groupIds", List.of("9001", "9002"), "members",
                List.of(Map.of("userId", "3", "groupId", "9001"), SECOND))));
        assertThat(jdbc.queryForObject("SELECT revision FROM project_peer_roster WHERE project_id=9002", Long.class))
                .isEqualTo(1L);
    }

    @Test
    void requiresDecimalStringsAndNonNullEntries() throws Exception {
        addAssignments();
        String token = login(ADMIN).token();
        for (var body : List.of(Map.of("revision", 0, "groupIds", List.of("9001", "9002"), "members", List.of(FIRST, SECOND)),
                Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(Map.of("userId", 3, "groupId", "9002"), SECOND)),
                Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(Map.of("userId", "3", "groupId", "9002.0"), SECOND)),
                Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of(Map.of("userId", "3", "reviewOnly", "true"), SECOND)),
                Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", java.util.Arrays.asList(null, SECOND)),
                Map.of("revision", "0", "groupIds", List.of("9001", "9002"), "members", List.of()))) {
            assertHttpStatusAndBodyCode(performPutJson(URL, token, body), 400, 400);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_peer_roster WHERE project_id=9002", Long.class))
                .isZero();
    }
}
