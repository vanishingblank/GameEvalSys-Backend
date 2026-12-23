package com.eval.gameeval.integration.auth;

import com.eval.gameeval.security.AuthSessionStore;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 会话与令牌安全集成测试：Cookie 属性、登录失败、刷新轮换、旧令牌失效、
 * 用户禁用/角色变更/tokenVersion、登出、管理员踢下线与超级管理员保护。
 */
@DisplayName("会话与令牌安全集成测试")
class AuthSessionRotationIntegrationTest extends BaseAuthWebIntegrationTest {

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Resource
    private SqlSessionTemplate sqlSessionTemplate;

    @Resource
    private AuthSessionStore authSessionStore;

    // ---------------------------------------------------------------- helpers

    private MvcResult postWithCookie(String url, String sid, String refreshToken) throws Exception {
        MockHttpServletRequestBuilder builder = post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("sid", sid)));
        if (refreshToken != null) {
            builder.cookie(new Cookie("refreshToken", refreshToken));
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult refresh(AuthSession session) throws Exception {
        return postWithCookie("/auth/refresh", session.sid(), session.refreshToken());
    }

    private MvcResult logout(String token) throws Exception {
        return mockMvc.perform(post("/auth/logout")
                .header("Authorization", bearer(token))).andReturn();
    }

    private MvcResult loginRaw(String username, String password) throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", username, "password", password)))).andReturn();
    }

    private void assertTokenUsable(String token, boolean usable) throws Exception {
        MvcResult result = performGet("/auth/me", token);
        if (usable) {
            assertHttpStatusAndBodyCode(result, 200, 200);
        } else {
            assertHttpStatusAndBodyCode(result, 401, 401);
        }
    }

    private List<String> sessionSidsFor(String adminToken, long userId) throws Exception {
        MvcResult result = performGet("/admin/sessions?userId=" + userId, adminToken);
        assertHttpStatusAndBodyCode(result, 200, 200);
        List<String> sids = new ArrayList<>();
        for (JsonNode item : readJson(result).path("data")) {
            sids.add(item.path("sid").asText());
        }
        return sids;
    }

    // ---------------------------------------------------------------- 登录 / Cookie

    @Test
    @DisplayName("登录下发 HttpOnly+Secure+SameSite=None 的 refresh Cookie，响应体不含密码/refreshToken")
    void loginCookieAttributesAndResponseRedaction() throws Exception {
        AuthSession session = login(SCORER);

        String setCookie = session.setCookieHeader();
        assertThat(setCookie).isNotNull();
        assertThat(setCookie).contains("refreshToken=" + session.refreshToken());
        assertThat(setCookie).contains("Path=/api/v1/auth/refresh");
        assertThat(setCookie).contains("HttpOnly");
        assertThat(setCookie).contains("Secure");
        assertThat(setCookie).contains("SameSite=None");
        assertThat(setCookie).contains("Max-Age=604800");
        assertThat(setCookie).doesNotContain("Domain=");

        // 响应体：包含 access token，但不含 refresh token / 密码
        MvcResult rawLogin = loginRaw(SCORER, PASSWORD);
        String raw = rawLogin.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = objectMapper.readTree(raw);
        assertThat(body.path("data").path("token").asText()).isNotBlank();
        assertThat(body.path("data").has("refreshToken")).isFalse();
        assertThat(raw)
                .doesNotContain("password")
                .doesNotContain("$2a$")
                .doesNotContain(session.refreshToken());
        assertThat(rawLogin.getResponse().getHeader("Cache-Control"))
                .contains("no-store");
    }

    @Test
    @DisplayName("登录失败（密码错误/用户不存在/已禁用）返回相同提示且不下发 Cookie")
    void failedLoginIsIndistinguishableAndSetsNoCookie() throws Exception {
        MvcResult wrongPassword = loginRaw(SCORER, "definitely-wrong-pass");
        assertHttpStatusAndBodyCode(wrongPassword, 200, 401);
        String wrongPasswordMessage = readJson(wrongPassword).path("message").asText();

        MvcResult unknownUser = loginRaw("no_such_user_xyz", "definitely-wrong-pass");
        assertHttpStatusAndBodyCode(unknownUser, 200, 401);
        assertThat(readJson(unknownUser).path("message").asText()).isEqualTo(wrongPasswordMessage);

        AuthSession admin = login(ADMIN);
        assertHttpStatusAndBodyCode(performPutJson("/users/4", admin.token(), Map.of("isEnabled", false)), 200, 200);

        MvcResult disabledUser = loginRaw(NORMAL, PASSWORD);
        assertHttpStatusAndBodyCode(disabledUser, 200, 401);
        assertThat(readJson(disabledUser).path("message").asText()).isEqualTo(wrongPasswordMessage);

        for (MvcResult failure : List.of(wrongPassword, unknownUser, disabledUser)) {
            assertThat(failure.getResponse().getHeader("Set-Cookie")).isNull();
        }
    }

    // ---------------------------------------------------------------- 刷新轮换

    @Test
    @DisplayName("刷新轮换：新 access/refresh 生效，旧 access 立即失效；旧 refresh 重放触发会话撤销")
    void refreshRotatesTokensAndOldTokensAreInvalidated() throws Exception {
        AuthSession original = login(SCORER);

        MvcResult refreshResult = refresh(original);
        assertHttpStatusAndBodyCode(refreshResult, 200, 200);
        JsonNode refreshed = readJson(refreshResult).path("data");
        String newAccessToken = refreshed.path("token").asText();
        String newRefreshToken = extractRefreshToken(refreshResult.getResponse().getHeader("Set-Cookie"));
        assertThat(newAccessToken).isNotBlank().isNotEqualTo(original.token());
        assertThat(newRefreshToken).isNotBlank().isNotEqualTo(original.refreshToken());
        assertThat(refreshed.path("sid").asText()).isEqualTo(original.sid());
        assertThat(refreshResult.getResponse().getHeader("Set-Cookie"))
                .contains("refreshToken=" + newRefreshToken)
                .contains("HttpOnly")
                .contains("Secure");
        assertThat(refreshResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(original.refreshToken())
                .doesNotContain(newRefreshToken);

        // 新 access token 可用；旧 access token 立即失效（refresh 时拉黑旧 jti）
        assertTokenUsable(newAccessToken, true);
        assertTokenUsable(original.token(), false);

        // 旧 refresh token 重放：被拒绝并撤销该会话（reuse detection）
        MvcResult replay = refresh(original);
        assertHttpStatusAndBodyCode(replay, 200, 401);
        assertThat(replay.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");

        // 会话撤销后，新 access token 与新 refresh token 也全部失效
        assertTokenUsable(newAccessToken, false);
        MvcResult newRefreshAfterRevoke = postWithCookie("/auth/refresh", original.sid(), newRefreshToken);
        assertHttpStatusAndBodyCode(newRefreshAfterRevoke, 200, 401);
    }

    @Test
    @DisplayName("刷新参数缺失/错误 Cookie 不破坏正常会话；缺失 Cookie 返回 400")
    void refreshValidationAndWrongCookie() throws Exception {
        AuthSession session = login(SCORER);

        // 缺少 refresh Cookie -> 400（业务码），会话仍有效
        assertHttpStatusAndBodyCode(postWithCookie("/auth/refresh", session.sid(), null), 200, 400);
        assertTokenUsable(session.token(), true);

        // 缺少 sid -> 参数校验 400
        MvcResult missingSid = mockMvc.perform(post("/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .cookie(new Cookie("refreshToken", session.refreshToken()))
                .content("{}")).andReturn();
        assertHttpStatusAndBodyCode(missingSid, 400, 400);

        // 使用其他 sid + 当前 refresh token -> 401；原会话不受影响
        MvcResult wrongSid = postWithCookie("/auth/refresh", "some-other-sid", session.refreshToken());
        assertHttpStatusAndBodyCode(wrongSid, 200, 401);
        assertTokenUsable(session.token(), true);

        // 正常刷新仍成功
        assertHttpStatusAndBodyCode(refresh(session), 200, 200);
    }

    // ---------------------------------------------------------------- 禁用 / 角色 / tokenVersion

    @Test
    @DisplayName("管理员禁用用户：旧 access 失效、refresh 失败、无法重新登录")
    void adminDisableRevokesSessionsAndBlocksRefreshAndLogin() throws Exception {
        AuthSession scorer = login(SCORER);
        AuthSession admin = login(ADMIN);

        assertHttpStatusAndBodyCode(performPutJson("/users/3", admin.token(), Map.of("isEnabled", false)), 200, 200);

        assertTokenUsable(scorer.token(), false);
        assertHttpStatusAndBodyCode(refresh(scorer), 200, 401);
        assertHttpStatusAndBodyCode(loginRaw(SCORER, PASSWORD), 200, 401);

        // 管理员自身会话不受影响
        assertTokenUsable(admin.token(), true);
    }

    @Test
    @DisplayName("DB 直接禁用用户：旧会话立即不可访问，refresh 拒绝并清理会话")
    void databaseDisableTakesEffectImmediately() throws Exception {
        AuthSession scorer = login(SCORER);

        // 模拟运维/DB 直接停用（未走 revokeUserSessions，Redis 会话仍在）
        jdbcTemplate.update("UPDATE sys_user SET is_enabled = 0 WHERE id = ?", 3L);
        clearMyBatisLocalCache();

        // 每请求 DB 校验：旧 access token 立即失效
        assertTokenUsable(scorer.token(), false);

        // refresh 同样校验 DB 状态，并清理会话
        assertHttpStatusAndBodyCode(refresh(scorer), 200, 401);

        // 即使恢复启用，被清理的会话也不再可用（证明 refresh 失败时已清理）
        jdbcTemplate.update("UPDATE sys_user SET is_enabled = 1 WHERE id = ?", 3L);
        clearMyBatisLocalCache();
        assertTokenUsable(scorer.token(), false);
        assertHttpStatusAndBodyCode(refresh(scorer), 200, 401);
        // 重新登录成功
        AuthSession reLogin = login(SCORER);
        assertTokenUsable(reLogin.token(), true);
    }

    @Test
    @DisplayName("管理员改角色：旧会话失效，重新登录后权限随新角色生效")
    void adminRoleChangeRevokesSessionsAndNewRoleApplies() throws Exception {
        AuthSession normal = login(NORMAL);
        AuthSession admin = login(ADMIN);
        assertHttpStatusAndBodyCode(performGet("/users", normal.token()), 403, 403);

        assertHttpStatusAndBodyCode(performPutJson("/users/4", admin.token(), Map.of("role", "admin")), 200, 200);

        // 旧 token 已被撤销
        assertTokenUsable(normal.token(), false);
        // 原 refresh 也不可用
        assertHttpStatusAndBodyCode(refresh(normal), 200, 401);

        AuthSession promoted = login(NORMAL);
        assertHttpStatusAndBodyCode(performGet("/users", promoted.token()), 200, 200);
        assertThat(readJson(performGet("/auth/me", promoted.token())).path("data").path("role").asText())
                .isEqualTo("admin");
    }

    @Test
    @DisplayName("DB 直接改角色：每请求以 DB 角色为准，旧 token 权限立即收敛/提升")
    void databaseRoleChangeIsAuthoritative() throws Exception {
        AuthSession admin = login(ADMIN);
        assertHttpStatusAndBodyCode(performGet("/users", admin.token()), 200, 200);

        // 模拟 DB 直接降级 admin -> normal（JWT 声明仍为 admin，Redis 会话仍在）
        jdbcTemplate.update("UPDATE sys_user SET role = 'normal' WHERE id = ?", 2L);
        clearMyBatisLocalCache();

        assertHttpStatusAndBodyCode(performGet("/users", admin.token()), 403, 403);
        MvcResult me = performGet("/auth/me", admin.token());
        assertHttpStatusAndBodyCode(me, 200, 200);
        assertThat(readJson(me).path("data").path("role").asText()).isEqualTo("normal");
        assertThat(readJson(me).path("data").path("permissions").toString()).doesNotContain("admin:");

        // 反向：提升为 admin 后旧 token 立即获得 admin 权限
        AuthSession scorer = login(SCORER);
        jdbcTemplate.update("UPDATE sys_user SET role = 'admin' WHERE id = ?", 3L);
        clearMyBatisLocalCache();
        assertHttpStatusAndBodyCode(performGet("/users", scorer.token()), 200, 200);
        assertHttpStatusAndBodyCode(performGet("/projects", scorer.token()), 200, 200);
    }

    @Test
    @DisplayName("tokenVersion 变更：旧 access 失效，旧会话 refresh 也被拒绝并清理")
    void tokenVersionChangeInvalidatesSessionAndRefresh() throws Exception {
        AuthSession scorer = login(SCORER);

        authSessionStore.bumpTokenVersion(3L);

        assertTokenUsable(scorer.token(), false);
        assertHttpStatusAndBodyCode(refresh(scorer), 200, 401);

        // 重新登录获得新 tokenVersion 后可正常使用
        AuthSession reLogin = login(SCORER);
        assertTokenUsable(reLogin.token(), true);
        assertHttpStatusAndBodyCode(refresh(reLogin), 200, 200);
    }

    // ---------------------------------------------------------------- 登出

    @Test
    @DisplayName("登出：清除 refresh Cookie、撤销当前会话与 access token")
    void logoutRevokesSessionAndClearsCookie() throws Exception {
        AuthSession scorer = login(SCORER);

        MvcResult logoutResult = logout(scorer.token());
        assertHttpStatusAndBodyCode(logoutResult, 200, 200);
        String clearedCookie = logoutResult.getResponse().getHeader("Set-Cookie");
        assertThat(clearedCookie)
                .contains("refreshToken=")
                .contains("Max-Age=0")
                .contains("Path=/api/v1/auth/refresh")
                .contains("HttpOnly");

        assertTokenUsable(scorer.token(), false);
        assertHttpStatusAndBodyCode(refresh(scorer), 200, 401);
        assertHttpStatusAndBodyCode(performGet("/auth/sessions/me", scorer.token()), 401, 401);
        // 登出后再次登录正常
        AuthSession reLogin = login(SCORER);
        assertTokenUsable(reLogin.token(), true);
    }

    @Test
    @DisplayName("登出缺少 Authorization 头返回 400；无效 Token 返回业务 401 并清 Cookie")
    void logoutEdgeCases() throws Exception {
        MvcResult noHeader = mockMvc.perform(post("/auth/logout")).andReturn();
        assertHttpStatusAndBodyCode(noHeader, 400, 400);

        MvcResult invalidToken = logout("invalid-token-value");
        assertHttpStatusAndBodyCode(invalidToken, 200, 401);
        assertThat(invalidToken.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");
    }

    // ---------------------------------------------------------------- 管理员踢下线

    @Test
    @DisplayName("管理员踢指定会话与踢全端：目标会话失效，其他会话不受影响")
    void adminKickSessionAndKickAll() throws Exception {
        AuthSession session1 = login(SCORER);
        AuthSession session2 = login(SCORER);
        AuthSession admin = login(ADMIN);

        List<String> sids = sessionSidsFor(admin.token(), 3L);
        assertThat(sids).contains(session1.sid(), session2.sid());

        // 踢指定会话
        MvcResult kick = performPostJson("/admin/sessions/" + session1.sid() + "/kick", admin.token(), Map.of());
        assertHttpStatusAndBodyCode(kick, 200, 200);
        assertTokenUsable(session1.token(), false);
        assertHttpStatusAndBodyCode(refresh(session1), 200, 401);
        assertTokenUsable(session2.token(), true);

        // 踢全端
        MvcResult kickAll = performPostJson("/admin/users/3/kick-all", admin.token(), Map.of());
        assertHttpStatusAndBodyCode(kickAll, 200, 200);
        assertTokenUsable(session2.token(), false);
        assertHttpStatusAndBodyCode(refresh(session2), 200, 401);
        assertThat(sessionSidsFor(admin.token(), 3L)).isEmpty();

        // 非管理员调用被安全层拒绝
        AuthSession normal = login(NORMAL);
        assertHttpStatusAndBodyCode(performPostJson("/admin/sessions/" + session2.sid() + "/kick",
                normal.token(), Map.of()), 403, 403);
        assertHttpStatusAndBodyCode(performPostJson("/admin/users/3/kick-all", normal.token(), Map.of()), 403, 403);
        // 管理员自身未受影响
        assertTokenUsable(admin.token(), true);
    }

    @Test
    @DisplayName("普通管理员不能踢超级管理员会话；超级管理员可踢管理员会话")
    void adminCannotKickSuperAdminSession() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        AuthSession admin = login(ADMIN);

        // admin 可查看会话列表，但不可踢 super_admin
        assertThat(sessionSidsFor(admin.token(), 1L)).contains(superAdmin.sid());
        MvcResult kickSuper = performPostJson(
                "/admin/sessions/" + superAdmin.sid() + "/kick", admin.token(), Map.of());
        assertHttpStatusAndBodyCode(kickSuper, 200, 403);
        assertThat(readJson(kickSuper).path("message").asText()).contains("超级管理员");
        assertTokenUsable(superAdmin.token(), true);

        MvcResult kickAllSuper = performPostJson("/admin/users/1/kick-all", admin.token(), Map.of());
        assertHttpStatusAndBodyCode(kickAllSuper, 200, 403);
        assertTokenUsable(superAdmin.token(), true);

        // super_admin 可以踢 admin
        MvcResult kickAdmin = performPostJson(
                "/admin/sessions/" + admin.sid() + "/kick", superAdmin.token(), Map.of());
        assertHttpStatusAndBodyCode(kickAdmin, 200, 200);
        assertTokenUsable(admin.token(), false);
        assertTokenUsable(superAdmin.token(), true);
    }

    /**
     * 测试方法整体位于一个事务内，MyBatis 一级缓存会在多次 MockMvc 请求间复用；
     * 模拟外部 DB 变更后清理本地缓存，等价于真实环境下每请求独立 SqlSession。
     */
    private void clearMyBatisLocalCache() {
        sqlSessionTemplate.clearCache();
    }
}
