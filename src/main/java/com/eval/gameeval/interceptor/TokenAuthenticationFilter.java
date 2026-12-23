package com.eval.gameeval.interceptor;

import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.util.RedisToken;
import jakarta.annotation.Resource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;


@Slf4j
@Component
public class TokenAuthenticationFilter extends OncePerRequestFilter {

    @Resource
    private RedisToken redisToken;

    @Resource
    private UserMapper userMapper;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

//        String authorization = request.getHeader("Authorization");

        try {
            String authorization = request.getHeader("Authorization");

            if (isValidBearerToken(authorization)) {
                processAuthentication(authorization);
            } else {
                // EventSource 不能自定义 Authorization 头，只在 SSE 流接口上回退读取查询参数令牌。
                String queryToken = resolveSseQueryToken(request);
                if (queryToken != null) {
                    processAuthentication("Bearer " + queryToken);
                }
            }

            filterChain.doFilter(request, response);
        }

        //filterChain.doFilter(request, response);
        catch (Exception e) {
            log.error("Token authentication failed", e);
            SecurityContextHolder.clearContext();
            filterChain.doFilter(request, response);
        }

//        if (authorization != null && authorization.startsWith("Bearer ")) {
//            String token = authorization.substring(7);
//
//            if (redisUtil.validateToken(token)) {
//
//                Long userId = redisUtil.getUserIdByToken(token);
//                if (userId != null) {
//
//                    UsernamePasswordAuthenticationToken authentication =
//                            new UsernamePasswordAuthenticationToken(
//                                    userId,
//                                    null,
//                                    List.of()
//                            );
//
//                    SecurityContextHolder.getContext()
//                            .setAuthentication(authentication);
//                }
//            }
//        }
//
//        filterChain.doFilter(request, response);
    }

    private boolean isValidBearerToken(String authorization) {
        return authorization != null && authorization.startsWith("Bearer ");
    }

    private void processAuthentication(String authorization) {
        String token = authorization.substring(7);

        // getUserIdByToken 已校验 JWT 签名、会话存在性、黑名单与 tokenVersion。
        Long userId = redisToken.getUserIdByToken(token);
        if (userId == null) {
            log.debug("Invalid token");
            return;
        }

        // 每次请求以数据库中的启用状态与角色为准：用户被停用/删除后旧会话立即失效，
        // 即使会话未被清理或数据库被直接修改；同时避免使用过期的 JWT 角色声明。
        User user;
        try {
            user = userMapper.selectById(userId);
        } catch (RuntimeException e) {
            log.error("Failed to load authenticated user: userId={}", userId, e);
            return;
        }
        if (user == null || Boolean.FALSE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())) {
            log.debug("Authenticated user disabled or missing: userId={}", userId);
            return;
        }
        setAuthentication(userId, user.getRole());
    }

    private String resolveSseQueryToken(HttpServletRequest request) {
        // 阻止非SSE流接口滥用查询参数作为令牌来源
        if (!isSseStreamRequest(request)) {
            return null;
        }

        String accessToken = request.getParameter("accessToken");
        if (accessToken != null && !accessToken.trim().isEmpty()) {
            return accessToken.trim();
        }

        // String accessTokenAlt = request.getParameter("access_token");
        // if (accessTokenAlt != null && !accessTokenAlt.trim().isEmpty()) {
        //     return accessTokenAlt.trim();
        // }

        // String token = request.getParameter("token");
        // if (token != null && !token.trim().isEmpty()) {
        //     return token.trim();
        // }

        return null;
    }

    private boolean isSseStreamRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String contextPath = request.getContextPath();
        String path = uri;
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            path = uri.substring(contextPath.length());
        }
        return "/admin/monitor/stream".equals(path);
    }

    private void setAuthentication(Long userId, String role) {
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        if (role != null && !role.trim().isEmpty()) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        userId,
                        null,
                        authorities
                );
        SecurityContextHolder.getContext().setAuthentication(authentication);
        log.debug("Authentication set for user ID: {}", userId);
    }
}
