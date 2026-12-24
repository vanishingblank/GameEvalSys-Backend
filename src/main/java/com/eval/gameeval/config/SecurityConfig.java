package com.eval.gameeval.config;

import com.eval.gameeval.interceptor.NotFoundFilter;
import com.eval.gameeval.interceptor.RestAccessDeniedHandler;
import com.eval.gameeval.interceptor.RestAuthenticationEntryPoint;
import com.eval.gameeval.interceptor.TokenAuthenticationFilter;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Resource
    private NotFoundFilter notFoundFilter;

    @Resource
    private TokenAuthenticationFilter tokenAuthenticationFilter;

    @Resource
    private RestAuthenticationEntryPoint authenticationEntryPoint;

    @Resource
    private RestAccessDeniedHandler accessDeniedHandler;


    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {

        http
                // 复用 MVC CorsConfig（WebMvcConfigurer）的允许来源配置，并让预检请求在鉴权前被正确处理
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)

                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/auth/login",
                                "/auth/logout",
                                "/auth/refresh"
                        ).permitAll()
                        // F07-B（#33）：OpenAPI 契约（/v3/api-docs）与 Swagger UI 仅超级管理员可访问；
                        // 不需要文档的环境可通过 OPENAPI_ENABLED=false 关闭生成与 UI（此时返回 404）。
                        .requestMatchers(
                                "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
                                "/swagger-ui.html", "/swagger-ui/**"
                        ).hasAnyAuthority("ROLE_super_admin")
                        .requestMatchers("/actuator/**").hasAnyAuthority("ROLE_super_admin")
                        // 监控与菜单管理仅超级管理员
                        .requestMatchers("/admin/monitor/**").hasAnyAuthority("ROLE_super_admin")
                        .requestMatchers("/admin/menus/**").hasAnyAuthority("ROLE_super_admin")
                        // 在线用户与会话管理：管理员与超级管理员
                        .requestMatchers(
                                "/admin/sessions", "/admin/sessions/**",
                                "/admin/online-users", "/admin/online-users/**",
                                "/admin/users/**"
                        ).hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers("/admin/**").hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        // 用户管理接口仅管理员；修改自己的密码对所有已认证角色开放
                        .requestMatchers(HttpMethod.PUT, "/users/me/password").authenticated()
                        .requestMatchers("/users/**").hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        // 管理端基础数据与统计
                        .requestMatchers("/reviewer-groups/**").hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers("/groups/**").hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers("/statistics/**").hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        .requestMatchers(HttpMethod.GET, "/ai/capabilities").authenticated()
                        .requestMatchers("/ai/scoring-standards/drafts", "/ai/scoring-standards/drafts/**",
                                "/projects/*/ai-reports", "/projects/*/ai-reports/**",
                                "/projects/*/score-reviews", "/projects/*/score-reviews/**")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        // 打分标准：读取（列表/详情）供 scorer 打分配置使用；写操作与概览仅管理员
                        .requestMatchers(HttpMethod.GET, "/scoring-standards/overview")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers(HttpMethod.POST, "/scoring-standards")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers(HttpMethod.PUT, "/scoring-standards/**")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        // 项目管理与统计导出仅管理员；/projects/authorized、/{id}、/{id}/groups、
                        // /{id}/records 保持已认证访问（归属校验在 service 层完成）
                        .requestMatchers(HttpMethod.GET, "/projects", "/projects/overview")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers(HttpMethod.POST, "/projects")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers(HttpMethod.PUT, "/projects/**")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers(HttpMethod.POST, "/projects/*/end")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")
                        .requestMatchers("/projects/*/peer-roster", "/projects/*/statistics/**", "/projects/*/export/**")
                        .hasAnyAuthority("ROLE_admin", "ROLE_super_admin")

                        .anyRequest().authenticated()
                )

                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                )

                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .addFilterBefore(
                        notFoundFilter,
                        UsernamePasswordAuthenticationFilter.class
                )
                .addFilterBefore(
                        tokenAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class
                );

        return http.build();
    }
}
