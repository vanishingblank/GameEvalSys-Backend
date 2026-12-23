package com.eval.gameeval.openapi;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OpenAPI 关闭开关验证（F07-B / #33）。
 * <p>
 * 通过 {@code springdoc.api-docs.enabled=false} / {@code springdoc.swagger-ui.enabled=false}
 * （生产由 {@code OPENAPI_ENABLED=false} 统一控制）关闭文档生成后，即使 super_admin 也无法读取契约与 Swagger UI（404）。
 * 普通部署默认开启但仅 super_admin 可访问，见 {@link OpenApiContractTest} 与 SecurityConfig。
 */
@SpringBootTest(properties = {
        "springdoc.api-docs.enabled=false",
        "springdoc.swagger-ui.enabled=false"
})
@DisplayName("OpenAPI 关闭开关测试（OPENAPI_ENABLED=false）")
class OpenApiDisabledTest extends BaseAuthWebIntegrationTest {

    @Test
    @DisplayName("关闭 OpenAPI 后 super_admin 也无法访问契约与 Swagger UI（404）")
    void contractAndSwaggerUiAreNotRegisteredWhenDisabled() throws Exception {
        String token = login(SUPER_ADMIN).token();

        for (String url : List.of(
                "/v3/api-docs",
                "/v3/api-docs/swagger-config",
                "/swagger-ui/index.html",
                "/swagger-ui.html")) {
            MvcResult result = performGet(url, token);
            assertThat(result.getResponse().getStatus())
                    .as("OpenAPI 关闭后 %s 应返回 404；实际 body=%s", url,
                            result.getResponse().getContentAsString())
                    .isEqualTo(404);
        }
    }
}
