package com.eval.gameeval.integration.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 认证/RBAC Web 层集成测试基类。
 * <p>
 * 使用 MockMvc + 真实 MariaDB/Redis（测试隔离库），并位于测试事务内：
 * 夹具与测试内数据库修改对同一线程的 MockMvc 请求可见且自动回滚；
 * Redis 中的会话/缓存键在测试前后清理（独立 Redis DB）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@Sql(
        scripts = {"classpath:db/test-fixtures.sql", "classpath:db/auth-fixtures.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD
)
public abstract class BaseAuthWebIntegrationTest {

    protected static final String PASSWORD = "test123456";

    protected static final String SUPER_ADMIN = "test_super_admin";
    protected static final String ADMIN = "test_admin";
    protected static final String SCORER = "test_scorer";
    protected static final String NORMAL = "test_normal";
    protected static final String SCORER2 = "test_scorer2";
    protected static final String NORMAL2 = "test_normal2";

    protected static final long PROJECT_A = 9001L;
    protected static final long PROJECT_B = 9002L;
    protected static final long GROUP_A = 9001L;
    protected static final long GROUP_B = 9002L;
    protected static final long STANDARD_ID = 9001L;
    protected static final long REVIEWER_GROUP_A = 9001L;
    protected static final long SUBMISSION_USER4 = 9001L;
    protected static final long SUBMISSION_USER9006 = 9002L;

    private static final List<String> REDIS_TEST_KEY_PATTERNS = List.of(
            "auth:*", "project:*", "scoring:*", "overview:*", "statistics:*"
    );

    @Resource
    protected MockMvc mockMvc;

    @Resource
    protected ObjectMapper objectMapper;

    @Resource
    protected RedisTemplate<String, Object> redisTemplate;

    @BeforeEach
    void clearRedisStateBefore() {
        clearApplicationRedisKeys();
    }

    @AfterEach
    void clearRedisStateAfter() {
        clearApplicationRedisKeys();
    }

    protected void clearApplicationRedisKeys() {
        try {
            for (String pattern : REDIS_TEST_KEY_PATTERNS) {
                Set<String> keys = redisTemplate.keys(pattern);
                if (keys != null && !keys.isEmpty()) {
                    redisTemplate.delete(keys);
                }
            }
        } catch (RuntimeException ignored) {
            // Redis 不可用时由具体测试断言暴露；此处不掩盖主流程异常
        }
    }

    /**
     * 登录并返回令牌信息；失败时给出明确断言信息。
     */
    protected AuthSession login(String username) throws Exception {
        return login(username, PASSWORD);
    }

    protected AuthSession login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "password", password))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as("login HTTP status").isEqualTo(200);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("code").asInt()).as("login body: %s", body).isEqualTo(200);
        String token = body.path("data").path("token").asText();
        String sid = body.path("data").path("sid").asText();
        assertThat(token).isNotBlank();
        assertThat(sid).isNotBlank();
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        return new AuthSession(token, sid, extractRefreshToken(setCookie), setCookie);
    }

    protected static String extractRefreshToken(String setCookieHeader) {
        if (setCookieHeader == null) {
            return null;
        }
        for (String part : setCookieHeader.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("refreshToken=")) {
                return trimmed.substring("refreshToken=".length());
            }
        }
        return null;
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }

    protected MvcResult performGet(String url, String token) throws Exception {
        MockHttpServletRequestBuilder builder = get(url);
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        return mockMvc.perform(builder).andReturn();
    }

    protected MvcResult performPostJson(String url, String token, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        return mockMvc.perform(builder).andReturn();
    }

    protected MvcResult performPutJson(String url, String token, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = put(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        return mockMvc.perform(builder).andReturn();
    }

    protected JsonNode readJson(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(content.isEmpty() ? "{}" : content);
    }

    protected void assertHttpStatusAndBodyCode(MvcResult result, int expectedHttpStatus, int expectedBodyCode)
            throws Exception {
        JsonNode body = readJson(result);
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", body)
                .isEqualTo(expectedHttpStatus);
        assertThat(body.path("code").asInt())
                .as("body code, body=%s", body)
                .isEqualTo(expectedBodyCode);
    }

    protected record AuthSession(String token, String sid, String refreshToken, String setCookieHeader) {
    }
}
