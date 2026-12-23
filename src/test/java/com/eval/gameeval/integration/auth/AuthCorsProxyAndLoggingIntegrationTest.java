package com.eval.gameeval.integration.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * CORS 预检、代理 IP 信任边界与日志脱敏集成测试。
 */
@DisplayName("CORS / 代理信任 / 敏感日志脱敏集成测试")
class AuthCorsProxyAndLoggingIntegrationTest extends BaseAuthWebIntegrationTest {

    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    // ---------------------------------------------------------------- CORS

    @Test
    @DisplayName("受保护接口的 CORS 预检在鉴权前返回 200，允许来源携带凭据")
    void corsPreflightIsHandledBeforeAuthentication() throws Exception {
        for (String path : List.of("/auth/me", "/projects", "/users", "/admin/monitor/overview")) {
            MvcResult preflight = mockMvc.perform(options(path)
                            .header("Origin", ALLOWED_ORIGIN)
                            .header("Access-Control-Request-Method", "GET")
                            .header("Access-Control-Request-Headers", "authorization,content-type"))
                    .andReturn();
            assertThat(preflight.getResponse().getStatus()).as("preflight %s", path).isEqualTo(200);
            assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Origin"))
                    .as("preflight %s", path).isEqualTo(ALLOWED_ORIGIN);
            assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Credentials"))
                    .as("preflight %s", path).isEqualTo("true");
            assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Headers"))
                    .as("preflight %s", path).containsIgnoringCase("authorization");
            assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Methods"))
                    .as("preflight %s", path).contains("GET");
        }

        // 未列入允许来源的预检被拒绝，且不回显来源
        MvcResult evilPreflight = mockMvc.perform(options("/auth/me")
                        .header("Origin", "http://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andReturn();
        assertThat(evilPreflight.getResponse().getStatus()).isEqualTo(403);
        assertThat(evilPreflight.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    @DisplayName("实际跨域请求：允许来源返回凭据头，不允许来源被拒绝")
    void corsActualRequestsRespectAllowedOrigins() throws Exception {
        AuthSession normal = login(NORMAL);

        MvcResult allowed = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header("Origin", ALLOWED_ORIGIN))
                .andReturn();
        assertHttpStatusAndBodyCode(allowed, 200, 200);
        assertThat(allowed.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED_ORIGIN);
        assertThat(allowed.getResponse().getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");

        MvcResult disallowed = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header("Origin", "http://evil.example"))
                .andReturn();
        assertThat(disallowed.getResponse().getStatus()).isEqualTo(403);
        assertThat(disallowed.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
    }

    // ---------------------------------------------------------------- 代理 IP 信任

    @Test
    @DisplayName("登录 IP 解析：不可信直连忽略伪造头；可信代理按 XFF 右侧真实客户端")
    void clientIpResolutionRespectsTrustBoundary() throws Exception {
        // 1. 不可信直连客户端伪造 X-Forwarded-For / X-Real-IP 被忽略
        AuthSession direct = loginWithRemoteAddr(SCORER, "203.0.113.10", "1.2.3.4", "5.6.7.8");
        assertThat(sessionIp(direct)).isEqualTo("203.0.113.10");

        // 2. 可信代理（私网 nginx）：客户端伪造左侧地址被丢弃，取右侧真实客户端
        AuthSession proxied = loginWithRemoteAddr(SCORER, "172.18.0.2", "1.2.3.4, 203.0.113.7", "198.51.100.9");
        assertThat(sessionIp(proxied)).isEqualTo("203.0.113.7");

        // 3. 可信代理且仅有 X-Real-IP 时使用 X-Real-IP
        AuthSession realIpOnly = loginWithRemoteAddr(SCORER, "172.18.0.2", null, "198.51.100.11");
        assertThat(sessionIp(realIpOnly)).isEqualTo("198.51.100.11");
    }

    private AuthSession loginWithRemoteAddr(String username, String remoteAddr, String forwardedFor, String realIp)
            throws Exception {
        MockHttpServletRequestBuilder builder = post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "username", username, "password", PASSWORD)));
        if (forwardedFor != null) {
            builder.header("X-Forwarded-For", forwardedFor);
        }
        if (realIp != null) {
            builder.header("X-Real-IP", realIp);
        }
        builder.with(request -> {
            request.setRemoteAddr(remoteAddr);
            return request;
        });
        MvcResult result = mockMvc.perform(builder).andReturn();
        assertHttpStatusAndBodyCode(result, 200, 200);
        JsonNode data = readJson(result).path("data");
        String token = data.path("token").asText();
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        return new AuthSession(token, data.path("sid").asText(), extractRefreshToken(setCookie), setCookie);
    }

    private String sessionIp(AuthSession session) throws Exception {
        MvcResult result = performGet("/auth/sessions/me", session.token());
        assertHttpStatusAndBodyCode(result, 200, 200);
        // /auth/sessions/me 返回的会话集合顺序不保证稳定（Redis Set），必须按 sid 精确定位本次登录会话
        for (JsonNode node : readJson(result).path("data")) {
            if (session.sid().equals(node.path("sid").asText())) {
                return node.path("ip").asText();
            }
        }
        throw new AssertionError("未在 /auth/sessions/me 中找到会话 sid=" + session.sid());
    }

    // ---------------------------------------------------------------- 日志脱敏

    @Test
    @DisplayName("登录/刷新/用户创建与改密日志不泄露密码与 Token（脱敏后保留审计日志）")
    void sensitiveCredentialsAndTokensAreNotLogged() throws Exception {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);
        try {
            AuthSession scorer = login(SCORER);
            AuthSession admin = login(ADMIN);
            AuthSession normal = login(NORMAL);

            // 自助改密（UserController @LogRecord，参数含 oldPassword/newPassword）
            String newSelfPassword = "NewSecretPwd!123";
            MvcResult selfUpdate = performPutJson("/users/me/password", normal.token(),
                    Map.of("oldPassword", PASSWORD, "newPassword", newSelfPassword));
            assertHttpStatusAndBodyCode(selfUpdate, 200, 200);

            // admin 创建用户（UserController @LogRecord，参数含 password）
            String createdPassword = "Zx9!SuperSecretPwd";
            MvcResult created = performPostJson("/users", admin.token(), Map.of("users", List.of(Map.of(
                    "username", "rbac_log_probe", "password", createdPassword,
                    "name", "日志探针", "role", "scorer", "isEnabled", true))));
            assertHttpStatusAndBodyCode(created, 200, 200);

            // admin 重置用户密码（UserController @LogRecord，参数含 newPassword）
            String adminSetPassword = "AdminSetSecret!99";
            assertHttpStatusAndBodyCode(performPutJson("/users/4", admin.token(),
                    Map.of("newPassword", adminSetPassword)), 200, 200);

            // 刷新 Token（AuthController 已移除 @LogRecord，服务层日志不含 token）
            MvcResult refreshResult = postWithCookie("/auth/refresh", scorer.sid(), scorer.refreshToken());
            assertHttpStatusAndBodyCode(refreshResult, 200, 200);
            String rotatedRefreshToken = extractRefreshToken(refreshResult.getResponse().getHeader("Set-Cookie"));
            String rotatedAccessToken = readJson(refreshResult).path("data").path("token").asText();

            String logs = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.joining("\n"));

            // 审计日志仍然存在（@LogRecord 行为未被移除），且敏感字段已脱敏
            assertThat(logs).contains("创建用户").contains("修改密码").contains("编辑用户").contains("***");

            // 密码、Access Token、Refresh Token 均不得出现在日志中
            assertThat(logs)
                    .doesNotContain(PASSWORD)
                    .doesNotContain(newSelfPassword)
                    .doesNotContain(createdPassword)
                    .doesNotContain(adminSetPassword)
                    .doesNotContain(scorer.token())
                    .doesNotContain(admin.token())
                    .doesNotContain(normal.token())
                    .doesNotContain(scorer.refreshToken())
                    .doesNotContain(rotatedAccessToken)
                    .doesNotContain(rotatedRefreshToken);

            // 登录/刷新/登出请求不再由 @LogRecord 打印参数或返回值（无明显密码字段结构）
            assertThat(logs).doesNotContain("\"password\":\"" + PASSWORD + "\"");
        } finally {
            rootLogger.detachAppender(appender);
            appender.stop();
        }
    }

    private MvcResult postWithCookie(String url, String sid, String refreshToken) throws Exception {
        MockHttpServletRequestBuilder builder = post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("sid", sid)));
        if (refreshToken != null) {
            builder.cookie(new jakarta.servlet.http.Cookie("refreshToken", refreshToken));
        }
        return mockMvc.perform(builder).andReturn();
    }
}
