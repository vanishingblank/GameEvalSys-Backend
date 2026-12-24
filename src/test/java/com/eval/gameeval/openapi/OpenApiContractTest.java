package com.eval.gameeval.openapi;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * OpenAPI 契约快照与访问控制测试（F07-B / #33）。
 * <p>
 * 契约校验：以 super_admin 身份通过 MockMvc 获取 {@code /v3/api-docs}（springdoc 根据真实 Controller/DTO/VO 生成），
 * 去掉易变字段（root {@code servers}）并递归排序后，与版本控制的快照 {@code docs/api/openapi.json} 比较。
 * 快照不匹配时测试失败并提示更新命令；更新模式：{@code -Dopenapi.update=true}（或环境变量 {@code OPENAPI_UPDATE=true}），
 * 推荐使用 {@code ./scripts/export-openapi.sh}。
 * <p>
 * 访问控制：匿名 401；admin/scorer/normal 403；仅 super_admin 可读取契约与 Swagger UI（见 SecurityConfig）。
 */
@DisplayName("OpenAPI 契约快照与访问控制测试")
class OpenApiContractTest extends BaseAuthWebIntegrationTest {

    private static final String API_DOCS = "/v3/api-docs";
    private static final String SNAPSHOT_RELATIVE_PATH = "docs/api/openapi.json";
    private static final ObjectMapper PRETTY_MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    @Resource
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    // ---------------------------------------------------------------- 契约快照

    @Test
    @DisplayName("OpenAPI 契约与 docs/api/openapi.json 快照一致，并覆盖全部 Controller 映射")
    void openApiContractMatchesSnapshotAndCoversAllControllers() throws Exception {
        JsonNode document = fetchApiDocument();
        var responses = document.path("paths").path("/projects/{projectId}/ai-reports").at("/post/responses");
        assertThat(responses.at("/202/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/ResponseVOReport");
        assertThat(responses.at("/422/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/ReportError");
        assertThat(document.at("/components/schemas/ReportError/properties/data/$ref").asText())
                .isEqualTo("#/components/schemas/ErrorDetailVO");
        assertThat(document.at("/components/schemas/Result/properties").has("draft")).isTrue();
        assertThat(document.at("/components/schemas/PeerReviewResult/properties").has("points")).isTrue();
        var review = document.path("paths").path("/projects/{projectId}/score-reviews/{groupId}");
        for (String method : List.of("get", "post")) {
            var parameters = review.path(method).path("parameters");
            assertThat(parameters.size()).isGreaterThanOrEqualTo(2);
            for (var parameter : parameters) {
                if ("path".equals(parameter.path("in").asText())) {
                    assertThat(parameter.at("/schema/type").asText()).isEqualTo("string");
                }
            }
        }
        String raw = PRETTY_MAPPER.writeValueAsString(document);

        // 基本契约结构
        assertThat(document.path("openapi").asText()).as("OpenAPI 版本").startsWith("3.");
        assertThat(document.path("info").path("title").asText()).isEqualTo("GameEvalSys API");
        assertThat(document.path("info").path("version").asText()).isNotBlank();
        assertThat(document.path("info").path("description").asText()).contains("ResponseVO");
        assertThat(document.path("paths").isObject()).as("paths 必须存在").isTrue();
        assertThat(document.path("components").path("schemas").isObject()).as("components.schemas 必须存在").isTrue();
        assertThat(document.path("components").path("securitySchemes").path("bearerAuth").path("scheme").asText())
                .as("全局 bearerAuth 安全方案").isEqualTo("bearer");
        assertThat(document.path("security").toString()).contains("bearerAuth");

        // 自动生成的契约必须覆盖所有业务 Controller 映射（排除 springdoc / 错误页 / actuator）
        assertAllControllerMappingsDocumented(document);

        // 首批核心接口存在，且响应/请求 schema 均被生成
        for (String requiredPath : List.of(
                "/auth/login", "/auth/me", "/users", "/projects",
                "/scoring-standards", "/scoring/records", "/statistics/platform",
                "/projects/{projectId}/statistics")) {
            assertThat(document.path("paths").has(requiredPath))
                    .as("首批核心路径 %s 应出现在契约中", requiredPath)
                    .isTrue();
        }
        assertThat(document.path("paths").path("/auth/login").path("post").path("requestBody").isMissingNode())
                .as("登录接口应有请求体 schema").isFalse();

        JsonNode schemas = document.at("/components/schemas");
        for (String field : List.of("categories", "indicators")) {
            String createRef = schemas.at("/ScoringStandardCreateDTO/properties/" + field + "/items/$ref").asText();
            assertThat(createRef).startsWith("#/components/schemas/");
            assertThat(document.at(createRef.substring(1)).path("properties").has("id")).isFalse();
        }
        JsonNode category = document.at(schemas.at("/ScoringStandardUpdateDTO/properties/categories/items/$ref").asText().substring(1));
        JsonNode indicator = document.at(category.at("/properties/indicators/items/$ref").asText().substring(1));
        assertThat(category.at("/properties/id/type").asText()).isEqualTo("string");
        assertThat(indicator.at("/properties/id/type").asText()).isEqualTo("string");
        assertThat(indicator.at("/properties/rubricLevels/items/$ref").asText()).endsWith("/RubricLevel");

        // 二进制导出接口应声明 xlsx/csv 内容类型，而不是 ResponseVO JSON
        JsonNode exportResponses = document.path("paths").path("/projects/{projectId}/export").path("get").path("responses");
        assertThat(exportResponses.toString())
                .contains("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .contains("text/csv");

        // 公开接口（SecurityConfig permitAll）不应要求 bearer 认证
        assertThat(document.path("paths").path("/auth/login").path("post").path("security").isArray())
                .as("/auth/login 应显式声明无安全要求").isTrue();
        assertThat(document.path("paths").path("/auth/login").path("post").path("security")).isEmpty();
        assertThat(document.path("paths").path("/auth/refresh").path("post").path("security")).isEmpty();

        // 契约中不得出现密钥/口令/服务器地址等敏感或易变信息
        assertNoSensitiveOrVolatileContent(raw);

        // 快照比较（更新模式下写入快照）
        String actualCanonical = canonicalJson(document);
        Path snapshotPath = resolveSnapshotPath();
        if (isUpdateMode()) {
            Files.createDirectories(snapshotPath.toAbsolutePath().getParent());
            Files.writeString(snapshotPath, actualCanonical, StandardCharsets.UTF_8);
            return;
        }
        assertThat(Files.exists(snapshotPath))
                .as("契约快照不存在：%s；请运行 ./scripts/export-openapi.sh 生成", snapshotPath)
                .isTrue();
        JsonNode expectedDocument = objectMapper.readTree(Files.readString(snapshotPath, StandardCharsets.UTF_8));
        String expectedCanonical = canonicalJson(expectedDocument);
        assertThat(actualCanonical)
                .as("OpenAPI 契约与快照 %s 不一致。%n%s%n"
                                + "如确认契约变更有意为之，请运行 ./scripts/export-openapi.sh 更新快照并评审 diff。",
                        SNAPSHOT_RELATIVE_PATH, describeContractDiff(expectedDocument, document))
                .isEqualTo(expectedCanonical);
    }

    @Test
    @DisplayName("同一版本应用多次生成的 OpenAPI 文档稳定（可重复生成）")
    void openApiDocumentIsStableAcrossRequests() throws Exception {
        String first = canonicalJson(fetchApiDocument());
        String second = canonicalJson(fetchApiDocument());
        assertThat(second).as("/v3/api-docs 两次响应规范化后应完全一致").isEqualTo(first);
    }

    // ---------------------------------------------------------------- 访问控制

    @Test
    @DisplayName("匿名用户不能读取契约与 Swagger UI（401）")
    void anonymousCannotReadContractOrSwaggerUi() throws Exception {
        assertThat(mockMvc.perform(get(API_DOCS)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(get("/v3/api-docs/swagger-config")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        assertThat(mockMvc.perform(get("/v3/api-docs.yaml")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        assertThat(mockMvc.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        // 静态资源不在 RequestMappingHandlerMapping 中，既有“未知路由返回 404”语义优先于 401；
        // 两种状态都不会暴露文档内容。
        assertThat(mockMvc.perform(get("/swagger-ui/index.html")).andReturn().getResponse().getStatus())
                .isIn(401, 404)
                .isNotEqualTo(200);
    }

    @Test
    @DisplayName("admin/scorer/normal 不能读取契约与 Swagger UI（403）")
    void nonSuperAdminRolesCannotReadContractOrSwaggerUi() throws Exception {
        for (String username : List.of(ADMIN, SCORER, NORMAL)) {
            String token = login(username).token();
            for (String url : List.of(API_DOCS, "/v3/api-docs/swagger-config", "/v3/api-docs.yaml",
                    "/swagger-ui/index.html")) {
                MvcResult result = performGet(url, token);
                assertThat(result.getResponse().getStatus())
                        .as("%s 访问 %s 应返回 403；实际 body=%s", username, url,
                                result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                        .isEqualTo(403);
            }
        }
    }

    @Test
    @DisplayName("super_admin 可读取 OpenAPI 契约与 Swagger UI")
    void superAdminCanReadContractAndSwaggerUi() throws Exception {
        String token = login(SUPER_ADMIN).token();

        MvcResult docs = performGet(API_DOCS, token);
        assertThat(docs.getResponse().getStatus()).isEqualTo(200);
        assertThat(docs.getResponse().getContentType()).contains("application/json");
        JsonNode body = objectMapper.readTree(docs.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("openapi").asText()).startsWith("3.");
        assertThat(body.path("servers").isMissingNode() || body.path("servers").isEmpty())
                .as("契约不应包含依赖运行环境的 servers 地址").isTrue();

        MvcResult swaggerConfig = performGet("/v3/api-docs/swagger-config", token);
        assertThat(swaggerConfig.getResponse().getStatus()).isEqualTo(200);

        MvcResult yaml = performGet("/v3/api-docs.yaml", token);
        assertThat(yaml.getResponse().getStatus()).isEqualTo(200);
        assertThat(yaml.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .as("YAML 契约同样仅 super_admin 可读").startsWith("openapi:");

        MvcResult swaggerUi = performGet("/swagger-ui/index.html", token);
        assertThat(swaggerUi.getResponse().getStatus())
                .as("super_admin 应能访问 Swagger UI 静态页；实际 body=%s",
                        swaggerUi.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);

        MvcResult swaggerRedirect = performGet("/swagger-ui.html", token);
        assertThat(swaggerRedirect.getResponse().getStatus()).isIn(200, 302);
    }

    // ---------------------------------------------------------------- helpers

    private JsonNode fetchApiDocument() throws Exception {
        String token = login(SUPER_ADMIN).token();
        MvcResult result = performGet(API_DOCS, token);
        assertThat(result.getResponse().getStatus())
                .as("super_admin 获取 /v3/api-docs 应返回 200；body=%s",
                        result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(content).isNotBlank();
        return objectMapper.readTree(content);
    }

    private void assertAllControllerMappingsDocumented(JsonNode document) {
        Set<String> missing = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : requestMappingHandlerMapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = entry.getKey();
            for (String pattern : info.getPatternValues()) {
                if (isExcludedFromContract(pattern)) {
                    continue;
                }
                JsonNode pathItem = document.path("paths").path(pattern);
                if (pathItem.isMissingNode()) {
                    missing.add("PATH " + pattern + " (" + entry.getValue().getBeanType().getSimpleName()
                            + "#" + entry.getValue().getMethod().getName() + ")");
                    continue;
                }
                Set<org.springframework.web.bind.annotation.RequestMethod> methods = info.getMethodsCondition().getMethods();
                if (methods.isEmpty()) {
                    // 未限定方法的映射：只要该 path 下存在任一操作即视为覆盖
                    if (pathItem.isEmpty()) {
                        missing.add("ANY " + pattern);
                    }
                } else {
                    for (org.springframework.web.bind.annotation.RequestMethod method : methods) {
                        String key = method.name().toLowerCase(Locale.ROOT);
                        if (pathItem.path(key).isMissingNode()) {
                            missing.add(method + " " + pattern + " (" + entry.getValue().getMethod().getName() + ")");
                        }
                    }
                }
            }
        }
        assertThat(missing)
                .as("以下 Controller 映射未出现在 OpenAPI 契约中（可能导致契约不完整）：%s", missing)
                .isEmpty();
    }

    private static boolean isExcludedFromContract(String pattern) {
        return pattern.startsWith("/v3/api-docs")
                || pattern.startsWith("/swagger-ui")
                || pattern.equals("/swagger-ui.html")
                || pattern.startsWith("/error")
                || pattern.startsWith("/actuator");
    }

    private static void assertNoSensitiveOrVolatileContent(String raw) {
        assertThat(raw)
                .as("契约中不得包含密钥默认值或测试凭据")
                .doesNotContain("change-me")
                .doesNotContain("test-secret-key")
                .doesNotContain("test123456")
                .doesNotContain("$2a$")
                .doesNotContain("FILE_RECEIPT_SECRET")
                .doesNotContain("JWT_SECRET");
        assertThat(raw)
                .as("契约中不得包含依赖运行环境的服务器地址/端口")
                .doesNotContain("localhost")
                .doesNotContain("127.0.0.1")
                .doesNotContain("http://")
                .doesNotContain("https://");
    }

    private static boolean isUpdateMode() {
        return "true".equalsIgnoreCase(System.getProperty("openapi.update"))
                || "true".equalsIgnoreCase(System.getenv("OPENAPI_UPDATE"));
    }

    private static Path resolveSnapshotPath() {
        String configured = System.getProperty("openapi.snapshot", System.getenv("OPENAPI_SNAPSHOT"));
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath();
        }
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("pom.xml")) && Files.isDirectory(dir.resolve("docs"))) {
                return dir.resolve(SNAPSHOT_RELATIVE_PATH);
            }
            dir = dir.getParent();
        }
        return Path.of(SNAPSHOT_RELATIVE_PATH).toAbsolutePath();
    }

    /**
     * 契约规范化：去掉 root servers（主机/端口易变），递归排序对象键与顺序不稳定的数组，
     * 输出稳定缩进的 JSON 文本，用于快照比较与写入。
     */
    static String canonicalJson(JsonNode root) throws IOException {
        JsonNode copy = root.deepCopy();
        if (copy.isObject()) {
            ((ObjectNode) copy).remove("servers");
        }
        return PRETTY_MAPPER.writeValueAsString(canonicalizeNode(copy)) + "\n";
    }

    private static JsonNode canonicalizeNode(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = JsonNodeFactory.instance.objectNode();
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            for (String name : names) {
                JsonNode value = node.get(name);
                if (value.isArray()) {
                    if ("parameters".equals(name)) {
                        value = sortParameters(value);
                    } else if ("required".equals(name)) {
                        value = sortStrings(value);
                    } else if ("tags".equals(name)) {
                        value = sortTags(value);
                    } else if ("security".equals(name)) {
                        value = sortCanonically(value);
                    }
                }
                sorted.set(name, canonicalizeNode(value));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            for (JsonNode child : node) {
                array.add(canonicalizeNode(child));
            }
            return array;
        }
        return node;
    }

    private static JsonNode sortStrings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(item -> values.add(item.asText()));
        values.sort(Comparator.naturalOrder());
        ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
        values.forEach(sorted::add);
        return sorted;
    }

    private static JsonNode sortTags(JsonNode array) {
        List<JsonNode> tags = new ArrayList<>();
        array.forEach(tags::add);
        tags.sort(Comparator.comparing(tag -> tag.isObject() ? tag.path("name").asText() : tag.asText()));
        ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
        tags.forEach(sorted::add);
        return sorted;
    }

    private static JsonNode sortParameters(JsonNode array) {
        List<JsonNode> parameters = new ArrayList<>();
        array.forEach(parameters::add);
        parameters.sort(Comparator
                .comparing((JsonNode p) -> p.path("in").asText())
                .thenComparing(p -> p.path("name").asText())
                .thenComparing(p -> p.isObject() ? p.path("$ref").asText() : p.asText()));
        ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
        parameters.forEach(sorted::add);
        return sorted;
    }

    private static JsonNode sortCanonically(JsonNode array) {
        List<JsonNode> items = new ArrayList<>();
        array.forEach(items::add);
        items.sort(Comparator.comparing(JsonNode::toString));
        ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
        items.forEach(sorted::add);
        return sorted;
    }

    /** 生成可比对的契约差异摘要（路径、操作、schema、info 变化），便于 CI 失败时定位。 */
    static String describeContractDiff(JsonNode expected, JsonNode actual) {
        StringBuilder sb = new StringBuilder();
        appendKeyDiff(sb, "paths", expected.path("paths"), actual.path("paths"));
        appendKeyDiff(sb, "schemas", expected.path("components").path("schemas"),
                actual.path("components").path("schemas"));
        appendOperationDiff(sb, expected.path("paths"), actual.path("paths"));
        if (!expected.path("info").equals(actual.path("info"))) {
            sb.append("- info 元信息发生变化（title/version/description）\n");
        }
        if (sb.length() == 0) {
            sb.append("- 顶层结构未变化；请查看完整 JSON 差异（字段/schema/描述变更）\n");
        }
        return sb.toString();
    }

    private static void appendKeyDiff(StringBuilder sb, String label, JsonNode expected, JsonNode actual) {
        Set<String> expectedKeys = new TreeSet<>();
        expected.fieldNames().forEachRemaining(expectedKeys::add);
        Set<String> actualKeys = new TreeSet<>();
        actual.fieldNames().forEachRemaining(actualKeys::add);

        Set<String> added = new TreeSet<>(actualKeys);
        added.removeAll(expectedKeys);
        Set<String> removed = new TreeSet<>(expectedKeys);
        removed.removeAll(actualKeys);
        if (!added.isEmpty()) {
            sb.append("- 新增 ").append(label).append(": ").append(added).append('\n');
        }
        if (!removed.isEmpty()) {
            sb.append("- 删除 ").append(label).append(": ").append(removed).append('\n');
        }
    }

    private static void appendOperationDiff(StringBuilder sb, JsonNode expectedPaths, JsonNode actualPaths) {
        Set<String> commonPaths = new TreeSet<>();
        expectedPaths.fieldNames().forEachRemaining(commonPaths::add);
        Set<String> actualPathNames = new TreeSet<>();
        actualPaths.fieldNames().forEachRemaining(actualPathNames::add);
        commonPaths.retainAll(actualPathNames);

        for (String path : commonPaths) {
            Set<String> expectedOps = new TreeSet<>();
            expectedPaths.path(path).fieldNames().forEachRemaining(expectedOps::add);
            Set<String> actualOps = new TreeSet<>();
            actualPaths.path(path).fieldNames().forEachRemaining(actualOps::add);

            Set<String> added = new TreeSet<>(actualOps);
            added.removeAll(expectedOps);
            Set<String> removed = new TreeSet<>(expectedOps);
            removed.removeAll(actualOps);
            added.remove("parameters");
            removed.remove("parameters");
            if (!added.isEmpty()) {
                sb.append("- ").append(path).append(" 新增操作: ").append(added).append('\n');
            }
            if (!removed.isEmpty()) {
                sb.append("- ").append(path).append(" 删除操作: ").append(removed).append('\n');
            }
        }
    }
}
