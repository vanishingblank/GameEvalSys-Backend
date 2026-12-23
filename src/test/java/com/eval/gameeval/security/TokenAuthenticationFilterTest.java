package com.eval.gameeval.security;

import com.eval.gameeval.interceptor.TokenAuthenticationFilter;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.util.RedisToken;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TokenAuthenticationFilter 单元测试：令牌解析、DB 用户状态校验、SSE 查询参数令牌范围。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TokenAuthenticationFilter 会话认证测试")
class TokenAuthenticationFilterTest {

    @Mock
    private RedisToken redisToken;

    @Mock
    private UserMapper userMapper;

    @InjectMocks
    private TokenAuthenticationFilter filter;

    private final AtomicBoolean chainInvoked = new AtomicBoolean(false);
    private final FilterChain chain = (request, response) -> chainInvoked.set(true);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest bearerRequest(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/auth/me");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    private User user(long id, String role, boolean enabled) {
        return new User().setId(id).setUsername("u" + id).setRole(role).setIsEnabled(enabled).setIsDeleted(false);
    }

    private void assertAuthenticatedAs(long userId, String role) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authentication).isNotNull();
        assertThat(authentication.getPrincipal()).isEqualTo(userId);
        List<String> authorities = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();
        assertThat(authorities).containsExactly("ROLE_" + role);
    }

    @Test
    @DisplayName("有效 Bearer Token 且 DB 用户启用：按 DB 角色建立认证")
    void validBearerTokenWithEnabledUserAuthenticates() throws Exception {
        when(redisToken.getUserIdByToken("token-1")).thenReturn(3L);
        when(userMapper.selectById(3L)).thenReturn(user(3L, "scorer", true));

        filter.doFilter(bearerRequest("token-1"), new MockHttpServletResponse(), chain);

        assertThat(chainInvoked).isTrue();
        assertAuthenticatedAs(3L, "scorer");
        verify(redisToken, never()).getRoleByToken(anyString());
    }

    @Test
    @DisplayName("DB 中角色与令牌声明不一致时以 DB 角色为准")
    void databaseRoleIsAuthoritative() throws Exception {
        when(redisToken.getUserIdByToken("token-2")).thenReturn(2L);
        when(userMapper.selectById(2L)).thenReturn(user(2L, "normal", true));

        filter.doFilter(bearerRequest("token-2"), new MockHttpServletResponse(), chain);

        assertAuthenticatedAs(2L, "normal");
    }

    @Test
    @DisplayName("用户被停用：已有会话令牌立即失效")
    void disabledUserIsRejected() throws Exception {
        when(redisToken.getUserIdByToken("token-3")).thenReturn(4L);
        when(userMapper.selectById(4L)).thenReturn(user(4L, "normal", false));

        filter.doFilter(bearerRequest("token-3"), new MockHttpServletResponse(), chain);

        assertThat(chainInvoked).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("用户被删除或不存在：不建立认证")
    void deletedOrMissingUserIsRejected() throws Exception {
        when(redisToken.getUserIdByToken("token-deleted")).thenReturn(5L);
        when(userMapper.selectById(5L)).thenReturn(null);

        filter.doFilter(bearerRequest("token-deleted"), new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        when(redisToken.getUserIdByToken("token-flag-deleted")).thenReturn(6L);
        when(userMapper.selectById(6L)).thenReturn(
                user(6L, "scorer", true).setIsDeleted(true));
        filter.doFilter(bearerRequest("token-flag-deleted"), new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("无效 Token：不建立认证且不查询 DB")
    void invalidTokenIsIgnored() throws Exception {
        when(redisToken.getUserIdByToken("bad")).thenReturn(null);

        filter.doFilter(bearerRequest("bad"), new MockHttpServletResponse(), chain);

        assertThat(chainInvoked).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("SSE 流接口允许 accessToken 查询参数回退")
    void sseEndpointAcceptsQueryParamToken() throws Exception {
        when(redisToken.getUserIdByToken("sse-token")).thenReturn(1L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, "super_admin", true));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/monitor/stream");
        request.setParameter("accessToken", " sse-token ");
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertAuthenticatedAs(1L, "super_admin");
    }

    @Test
    @DisplayName("非 SSE 接口忽略 accessToken 查询参数")
    void nonSseEndpointIgnoresQueryParamToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/auth/me");
        request.setParameter("accessToken", "sse-token");
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(redisToken, userMapper);
    }

    @Test
    @DisplayName("SSE 路径校验为精确匹配，前缀/包含/子路径不享受查询参数回退")
    void ssePathMatchingIsExact() throws Exception {
        for (String uri : List.of(
                "/admin/monitor/stream/extra",
                "/foo/admin/monitor/stream",
                "/auth/me/admin/monitor/stream")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            request.setParameter("accessToken", "sse-token");
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            assertThat(SecurityContextHolder.getContext().getAuthentication())
                    .as("uri=%s", uri)
                    .isNull();
        }
        verifyNoInteractions(redisToken, userMapper);
    }

    @Test
    @DisplayName("存在 Authorization 头时优先使用请求头，不再回退查询参数")
    void authorizationHeaderTakesPrecedenceOverQueryParam() throws Exception {
        when(redisToken.getUserIdByToken("bad-header-token")).thenReturn(null);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/monitor/stream");
        request.addHeader("Authorization", "Bearer bad-header-token");
        request.setParameter("accessToken", "sse-token");
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("带 context-path 的 SSE 路径可识别")
    void ssePathWithContextPathIsRecognized() throws Exception {
        when(redisToken.getUserIdByToken("sse-token")).thenReturn(1L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, "super_admin", true));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/monitor/stream");
        request.setContextPath("/api/v1");
        request.setParameter("accessToken", "sse-token");
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertAuthenticatedAs(1L, "super_admin");
    }

    @Test
    @DisplayName("认证过程异常时清理上下文并继续过滤链")
    void authenticationExceptionClearsContextAndContinues() throws Exception {
        when(redisToken.getUserIdByToken("token-error")).thenThrow(new RuntimeException("redis down"));

        filter.doFilter(bearerRequest("token-error"), new MockHttpServletResponse(), chain);

        assertThat(chainInvoked).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("DB 查询异常时不建立认证并继续过滤链")
    void databaseExceptionDoesNotAuthenticate() throws Exception {
        when(redisToken.getUserIdByToken("token-db-error")).thenReturn(3L);
        when(userMapper.selectById(3L)).thenThrow(new RuntimeException("db down"));

        filter.doFilter(bearerRequest("token-db-error"), new MockHttpServletResponse(), chain);

        assertThat(chainInvoked).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("主键类型为 Long，供 CurrentUserContext 读取")
    void principalIsLong() throws Exception {
        when(redisToken.getUserIdByToken("token-long")).thenReturn(3L);
        when(userMapper.selectById(3L)).thenReturn(user(3L, "scorer", true));

        filter.doFilter(bearerRequest("token-long"), new MockHttpServletResponse(), chain);

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authentication).isInstanceOf(UsernamePasswordAuthenticationToken.class);
        assertThat(authentication.getPrincipal()).isInstanceOf(Long.class);
    }
}
