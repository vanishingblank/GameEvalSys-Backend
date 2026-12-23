package com.eval.gameeval.aspect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 日志脱敏工具：对 @LogRecord 记录的方法参数与返回值做统一脱敏，
 * 避免密码、Token、Cookie、密钥等敏感认证信息写入日志。
 */
public final class SensitiveDataMasker {

    public static final String MASK = "***";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper().findAndRegisterModules();

    /**
     * 归一化后的敏感字段名（小写、去除下划线/连字符等）。
     */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password",
            "passwd",
            "pwd",
            "newpassword",
            "oldpassword",
            "confirmpassword",
            "token",
            "accesstoken",
            "refreshtoken",
            "idtoken",
            "authorization",
            "cookie",
            "setcookie",
            "secret",
            "secretkey",
            "jwtsecret",
            "filereceiptsecret",
            "credential",
            "credentials",
            "apikey",
            "privatekey"
    );

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+");

    private static final Pattern STRING_FIELD_PATTERN = Pattern.compile(
            "(?i)(\"?(?:password|passwd|pwd|newPassword|oldPassword|token|accessToken|refreshToken|"
                    + "authorization|cookie|setCookie|secret|secretKey|apiKey|credential)\"?)"
                    + "\\s*[:=]\\s*(\"[^\"]*\"|[^,;}\\s]+)");

    private SensitiveDataMasker() {
    }

    /**
     * 将任意对象转为可安全写入日志的字符串。
     */
    public static String mask(Object value) {
        if (value == null) {
            return "null";
        }
        try {
            JsonNode tree = OBJECT_MAPPER.valueToTree(value);
            if (tree.isTextual()) {
                return maskFallback(tree.asText());
            }
            sanitize(tree);
            return OBJECT_MAPPER.writeValueAsString(tree);
        } catch (Exception | StackOverflowError e) {
            return maskFallback(String.valueOf(value));
        }
    }

    /**
     * 对普通字符串做兜底脱敏（例如异常兜底或 toString 场景）。
     */
    public static String maskFallback(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = BEARER_PATTERN.matcher(text).replaceAll("Bearer " + MASK);
        return STRING_FIELD_PATTERN.matcher(masked).replaceAll("$1:" + MASK);
    }

    private static void sanitize(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            ObjectNode objectNode = (ObjectNode) node;
            Iterator<Map.Entry<String, JsonNode>> fields = objectNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (isSensitiveKey(entry.getKey())) {
                    entry.setValue(TextNode.valueOf(MASK));
                } else {
                    JsonNode child = entry.getValue();
                    if (child != null && child.isTextual()) {
                        String masked = maskFallback(child.asText());
                        if (!masked.equals(child.asText())) {
                            entry.setValue(TextNode.valueOf(masked));
                        }
                    } else {
                        sanitize(child);
                    }
                }
            }
        } else if (node.isArray()) {
            ArrayNode arrayNode = (ArrayNode) node;
            for (int i = 0; i < arrayNode.size(); i++) {
                JsonNode item = arrayNode.get(i);
                if (item != null && item.isTextual()) {
                    String text = item.asText();
                    String masked = maskFallback(text);
                    if (!masked.equals(text)) {
                        arrayNode.set(i, TextNode.valueOf(masked));
                    }
                } else {
                    sanitize(item);
                }
            }
        }
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return SENSITIVE_KEYS.contains(normalized);
    }
}
