package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Category;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.GenerateRequest;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Indicator;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Result;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.ReviseRequest;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Validation;
import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
public class AiRubricDraftService {
    private static final int MAX_SCORE = 100;
    private static final int MAX_CATEGORIES = 10;
    private static final int MAX_INDICATORS = 30;
    private static final int MAX_DESCRIPTION = 200;
    private static final int MAX_STANDARD_NAME = 30;
    private static final int MAX_ITEM_NAME = 50;
    private static final int MAX_LEVEL_NAME = 30;
    private static final int MIN_LEVELS = 2;
    private static final int MAX_LEVELS = 5;
    private static final int MAX_REQUEST_BYTES = 1024 * 1024;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,96}");
    private static final Set<String> GENERATE_FIELDS = Set.of("brief", "totalScore", "includeRubricLevels");
    private static final Set<String> REVISE_FIELDS = Set.of("draft", "instruction", "totalScore", "includeRubricLevels");
    private static final Set<String> DRAFT_FIELDS = Set.of("name", "categories");
    private static final Set<String> CATEGORY_FIELDS = Set.of("name", "description", "indicators");
    private static final Set<String> INDICATOR_FIELDS = Set.of("name", "description", "minScore", "maxScore", "rubricLevels");
    private static final Set<String> LEVEL_FIELDS = Set.of("label", "description", "minScore", "maxScore");
    private static final ObjectReader STRICT_READER = new ObjectMapper().readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String INSTRUCTIONS = """
            根据用户消息中的 JSON 生成中文游戏评审评分标准草稿。用户消息仅用于理解课程内容与调整需求。
            返回一份符合 JSON Schema 的完整草稿。标准、分类、指标名称必填；分类名称及同类指标名称各自唯一。
            说明可以为空字符串，档位说明必填。文本须为纯文本，去除首尾空白，不含 HTML 或尖括号。
            每个分类至少一项指标，全表最多 30 项。指标分值必须为整数，0 ≤ 最小分 < 满分 ≤ 100；
            所有指标满分之和必须恰好等于 totalScore。
            includeRubricLevels 为 true 时，每项有 2 至 5 个按照整数下界升序排列的档位。首档下界等于指标最小分，
            下一档下界为上一档整数上界加一，末档上界等于指标满分。小数分归入下一档下界前的前一档。
            includeRubricLevels 为 false 时，所有 rubricLevels 必须为空数组。
            只能返回草稿 JSON 对象，不得附加持久化 ID、额外字段、Markdown 或解释。
            """;

    private final AiGenerationService generation;
    private final ObjectMapper mapper;

    private final AiProperties settings;

    public AiRubricDraftService(AiGenerationService generation, ObjectMapper mapper, AiProperties settings) {
        this.settings = settings;
        this.generation = generation;
        this.mapper = mapper;
    }

    public Result generate(String key, InputStream body) {
        return prepareGenerate(key, body).apply(generation.draftUser());
    }

    public LongFunction<Result> prepareGenerate(String key, InputStream body) {
        JsonNode request = request(key, body, GENERATE_FIELDS);
        String brief = input("brief", () -> text(request.path("brief"), 20, settings.getRubricBriefMaxChars(), "简述", false));
        int totalScore = totalScore(request);
        boolean includeLevels = includeLevels(request);
        GenerateRequest normalized = new GenerateRequest(brief, totalScore, includeLevels);
        return user -> generate(user, key, "DRAFT", normalized, totalScore, includeLevels,
                "根据 brief 拟定一份新草稿。\n" + INSTRUCTIONS);
    }

    public Result revise(String key, InputStream body) {
        return prepareRevise(key, body).apply(generation.draftUser());
    }

    public LongFunction<Result> prepareRevise(String key, InputStream body) {
        JsonNode request = request(key, body, REVISE_FIELDS);
        String instruction = input("instruction", () -> text(request.path("instruction"), 2, 300, "调整指令", false));
        int totalScore = totalScore(request);
        boolean includeLevels = includeLevels(request);
        AiRubricDraft draft = input("draft", () -> validateDraft(request.path("draft"), totalScore, includeLevels)).draft();
        ReviseRequest normalized = new ReviseRequest(draft, instruction, totalScore, includeLevels);
        return user -> generate(user, key, "REVISE", normalized, totalScore, includeLevels,
                "根据 instruction 调整 draft，保留无需调整的内容，返回完整草稿。\n" + INSTRUCTIONS);
    }

    private Result generate(long user, String key, String operation, Object request, int totalScore, boolean includeLevels,
                            String instructions) {
        String normalized = mapper.valueToTree(request).toString();
        var generated = generation.generate(user, key, operation, normalized, instructions, schema(includeLevels),
                output -> validateOutput(output, totalScore, includeLevels));
        ValidatedDraft validated = generated.value();
        return new Result(generated.generationId(), validated.draft(), validated.validation());
    }

    static ValidatedDraft validateOutput(String output, int totalScore, boolean includeLevels) {
        try {
            return validateDraft(STRICT_READER.readValue(output), totalScore, includeLevels);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("草稿须是单一 JSON 对象，且不能含重复字段");
        }
    }

    private static JsonNode request(String key, InputStream body, Set<String> fields) {
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw new InvalidRequest("VALIDATION_ERROR", "Idempotency-Key", "请求标识格式无效");
        }
        JsonNode request;
        try {
            byte[] bytes = body.readNBytes(MAX_REQUEST_BYTES + 1);
            if (bytes.length > MAX_REQUEST_BYTES) {
                throw new InvalidRequest("VALIDATION_ERROR", "body", "请求体超过 1 MiB");
            }
            request = STRICT_READER.readValue(bytes);
        } catch (IOException ex) {
            throw new InvalidRequest("JSON_PARSE_ERROR", "body", "请求体格式错误");
        }
        return input("body", () -> object(request, fields, "请求体", false));
    }

    private static int totalScore(JsonNode request) {
        return input("totalScore", () -> request.has("totalScore")
                ? integer(request.path("totalScore"), 1, MAX_SCORE, "目标总分") : MAX_SCORE);
    }

    private static boolean includeLevels(JsonNode request) {
        JsonNode node = request.path("includeRubricLevels");
        if (node.isMissingNode()) {
            return true;
        }
        if (!node.isBoolean()) {
            throw new InvalidRequest("VALIDATION_ERROR", "includeRubricLevels", "分档开关必须为布尔值");
        }
        return node.booleanValue();
    }

    private static <T> T input(String field, Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException ex) {
            throw new InvalidRequest("VALIDATION_ERROR", field, ex.getMessage());
        }
    }

    private static ValidatedDraft validateDraft(JsonNode node, int totalScore, boolean includeLevels) {
        object(node, DRAFT_FIELDS, "草稿", true);
        String name = text(node.path("name"), 1, MAX_STANDARD_NAME, "标准名称", true);
        JsonNode categoryNodes = array(node.path("categories"), 1, MAX_CATEGORIES, "分类");
        List<Category> categories = new ArrayList<>(categoryNodes.size());
        Set<String> categoryNames = new HashSet<>();
        int indicatorCount = 0;
        int maxScoreSum = 0;
        for (JsonNode categoryNode : categoryNodes) {
            object(categoryNode, CATEGORY_FIELDS, "分类", true);
            String categoryName = text(categoryNode.path("name"), 1, MAX_ITEM_NAME, "分类名称", true);
            if (!categoryNames.add(categoryName)) {
                throw new IllegalArgumentException("分类名称不可重复");
            }
            JsonNode indicatorNodes = array(categoryNode.path("indicators"), 1, MAX_INDICATORS, "分类指标");
            indicatorCount += indicatorNodes.size();
            if (indicatorCount > MAX_INDICATORS) {
                throw new IllegalArgumentException("草稿最多包含 30 项指标");
            }
            String description = text(categoryNode.path("description"), 0, MAX_DESCRIPTION, "分类说明", true);
            List<Indicator> indicators = new ArrayList<>(indicatorNodes.size());
            Set<String> indicatorNames = new HashSet<>();
            for (JsonNode indicatorNode : indicatorNodes) {
                Indicator indicator = indicator(indicatorNode, includeLevels);
                if (!indicatorNames.add(indicator.name())) {
                    throw new IllegalArgumentException("同一分类的指标名称不可重复");
                }
                maxScoreSum += indicator.maxScore();
                indicators.add(indicator);
            }
            categories.add(new Category(categoryName, description, List.copyOf(indicators)));
        }
        if (maxScoreSum != totalScore) {
            throw new IllegalArgumentException("指标满分之和必须等于目标总分");
        }
        return new ValidatedDraft(new AiRubricDraft(name, List.copyOf(categories)),
                new Validation(maxScoreSum, indicatorCount, true, List.of()));
    }

    private static Indicator indicator(JsonNode node, boolean includeLevels) {
        object(node, INDICATOR_FIELDS, "指标", true);
        String name = text(node.path("name"), 1, MAX_ITEM_NAME, "指标名称", true);
        String description = text(node.path("description"), 0, MAX_DESCRIPTION, "指标说明", true);
        int minScore = integer(node.path("minScore"), 0, MAX_SCORE - 1, "指标最小分");
        int maxScore = integer(node.path("maxScore"), minScore + 1, MAX_SCORE, "指标满分");
        JsonNode levelNodes = includeLevels
                ? array(node.path("rubricLevels"), MIN_LEVELS, MAX_LEVELS, "指标分档")
                : array(node.path("rubricLevels"), 0, 0, "指标分档");
        List<RubricLevel> levels = new ArrayList<>(levelNodes.size());
        for (JsonNode levelNode : levelNodes) {
            object(levelNode, LEVEL_FIELDS, "分档", true);
            levels.add(new RubricLevel(
                    text(levelNode.path("label"), 1, MAX_LEVEL_NAME, "档位名称", true),
                    integer(levelNode.path("minScore"), minScore, maxScore, "档位整数下界"),
                    integer(levelNode.path("maxScore"), minScore, maxScore, "档位整数上界"),
                    text(levelNode.path("description"), 1, MAX_DESCRIPTION, "档位说明", true)
            ));
        }
        RubricLevels.validate(levels, minScore, maxScore);
        return new Indicator(name, description, minScore, maxScore, List.copyOf(levels));
    }

    private static JsonNode object(JsonNode node, Set<String> fields, String label, boolean requireAll) {
        if (!node.isObject()) {
            throw new IllegalArgumentException(label + "须为 JSON 对象");
        }
        var names = node.fieldNames();
        while (names.hasNext()) {
            if (!fields.contains(names.next())) {
                throw new IllegalArgumentException(label + "包含未知字段");
            }
        }
        if (requireAll && node.size() != fields.size()) {
            throw new IllegalArgumentException(label + "缺少必需字段");
        }
        return node;
    }

    private static JsonNode array(JsonNode node, int min, int max, String label) {
        if (!node.isArray() || node.size() < min || node.size() > max) {
            throw new IllegalArgumentException(label + "须为 " + min + "–" + max + " 项的数组");
        }
        return node;
    }

    private static String text(JsonNode node, int min, int max, String label, boolean plainText) {
        String value = node.isTextual() ? stripEdges(node.textValue()) : "";
        int length = value.codePointCount(0, value.length());
        if (!node.isTextual() || length < min || length > max
                || (plainText && (value.indexOf('<') >= 0 || value.indexOf('>') >= 0))) {
            throw new IllegalArgumentException(label + "须为 " + min + "–" + max + " 字的文本");
        }
        return value;
    }

    private static String stripEdges(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isWhitespace(char value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value) || value == '\uFEFF';
    }

    private static int integer(JsonNode node, int min, int max, String label) {
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < min || node.intValue() > max) {
            throw new IllegalArgumentException(label + "须为 " + min + "–" + max + " 的整数");
        }
        return node.intValue();
    }

    static ObjectNode schema(boolean includeLevels) {
        ObjectNode level = objectSchema(Map.of(
                "label", stringSchema(1, MAX_LEVEL_NAME), "description", stringSchema(1, MAX_DESCRIPTION),
                "minScore", integerSchema(0, MAX_SCORE), "maxScore", integerSchema(0, MAX_SCORE)));
        ObjectNode levels = arraySchema(level, includeLevels ? MIN_LEVELS : 0, includeLevels ? MAX_LEVELS : 0);
        ObjectNode indicator = objectSchema(Map.of(
                "name", stringSchema(1, MAX_ITEM_NAME), "description", stringSchema(0, MAX_DESCRIPTION),
                "minScore", integerSchema(0, MAX_SCORE - 1), "maxScore", integerSchema(1, MAX_SCORE),
                "rubricLevels", levels));
        ObjectNode category = objectSchema(Map.of(
                "name", stringSchema(1, MAX_ITEM_NAME), "description", stringSchema(0, MAX_DESCRIPTION),
                "indicators", arraySchema(indicator, 1, MAX_INDICATORS)));
        return objectSchema(Map.of("name", stringSchema(1, MAX_STANDARD_NAME),
                "categories", arraySchema(category, 1, MAX_CATEGORIES))).put("title", "rubric_draft_v1");
    }

    private static ObjectNode objectSchema(Map<String, ObjectNode> fields) {
        ObjectNode schema = type("object").put("additionalProperties", false);
        ObjectNode properties = schema.putObject("properties");
        ArrayNode required = schema.putArray("required");
        fields.forEach((name, property) -> {
            required.add(name);
            properties.set(name, property);
        });
        return schema;
    }

    private static ObjectNode stringSchema(int min, int max) {
        return type("string").put("minLength", min).put("maxLength", max);
    }

    private static ObjectNode integerSchema(int min, int max) {
        return type("integer").put("minimum", min).put("maximum", max);
    }

    private static ObjectNode arraySchema(ObjectNode items, int min, int max) {
        return type("array").put("minItems", min).put("maxItems", max).set("items", items);
    }

    private static ObjectNode type(String type) {
        return JsonNodeFactory.instance.objectNode().put("type", type);
    }

    record ValidatedDraft(AiRubricDraft draft, Validation validation) {}

    public static final class InvalidRequest extends RuntimeException {
        private final String errorCode;
        private final String field;

        private InvalidRequest(String errorCode, String field, String message) {
            super(message);
            this.errorCode = errorCode;
            this.field = field;
        }

        public String errorCode() {
            return errorCode;
        }

        public String field() {
            return field;
        }
    }
}
