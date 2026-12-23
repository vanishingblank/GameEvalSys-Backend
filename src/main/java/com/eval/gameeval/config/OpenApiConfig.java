package com.eval.gameeval.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.ServerBaseUrlCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 文档元信息与安全方案配置（F07-B / #33）。
 * <p>
 * 契约内容由 springdoc 根据 Controller 与 DTO/VO 自动生成，本类只补充：
 * <ul>
 *   <li>API 标题、版本（取 {@code app.version}）与统一响应/错误语义说明；</li>
 *   <li>全局 {@code bearerAuth} 安全方案（JWT）：默认所有接口都需要
 *       {@code Authorization: Bearer <accessToken>}，公开接口（如 /auth/login、/auth/refresh）
 *       在 Controller 方法上用 {@code @SecurityRequirements} 显式清除。</li>
 * </ul>
 * 访问控制见 {@link SecurityConfig}：/v3/api-docs 与 /swagger-ui/** 仅 ROLE_super_admin 可访问，
 * 并可通过 {@code OPENAPI_ENABLED=false}（springdoc.api-docs.enabled / springdoc.swagger-ui.enabled）完全关闭。
 */
@Configuration
public class OpenApiConfig {

    /** 全局安全方案名，供 OpenAPI 组件与文档引用。 */
    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI gameEvalOpenAPI(@Value("${app.version:0.0.1-SNAPSHOT}") String appVersion) {
        return new OpenAPI()
                .info(new Info()
                        .title("GameEvalSys API")
                        .version(appVersion)
                        .description("""
                                GameEvalSys 后端 REST 接口契约（由 springdoc 从 Controller / DTO / VO 自动生成）。

                                统一响应结构 ResponseVO：{ code, message, data, retryable? }。
                                - HTTP 状态码语义：401 未认证、403 权限不足、404 资源不存在（含未知路由）；
                                  业务成功/失败通常返回 HTTP 200，并在 code 字段给出 200/400/401/403/404/409/500。
                                - 评分并发冲突：HTTP 200 + code=409，retryable=true 表示同一请求可安全重试。
                                - 认证：除 /auth/login、/auth/refresh 外，接口需要 Authorization: Bearer <accessToken>；
                                  角色与路径的访问矩阵见 docs/security/rbac-matrix.md（以 SecurityConfig 为准）。

                                本契约快照位于 docs/api/openapi.json，由 OpenApiContractTest 校验；更新方式见 docs/api/README.md。
                                """))
                .components(new Components().addSecuritySchemes(BEARER_AUTH_SCHEME,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("通过 POST /auth/login 获取 accessToken，请求头携带 Authorization: Bearer <accessToken>")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME));
    }

    /**
     * 移除 springdoc 按当前请求自动推断的 servers（如 http://localhost）。
     * 契约应描述与主机/端口无关的接口；绝对地址由调用方按部署环境拼接，避免契约快照出现易变内容。
     */
    @Bean
    public OpenApiCustomizer hostIndependentServerCustomizer() {
        return openApi -> openApi.setServers(null);
    }

    /**
     * 禁用 springdoc 按当前请求推导默认 server URL（springdoc 在 customizer 之后仍会回填默认 server，
     * 返回 null 可阻止回填），避免契约包含 http://localhost 等环境相关地址。
     */
    @Bean
    public ServerBaseUrlCustomizer noServerBaseUrlCustomizer() {
        return serverBaseUrl -> null;
    }
}
