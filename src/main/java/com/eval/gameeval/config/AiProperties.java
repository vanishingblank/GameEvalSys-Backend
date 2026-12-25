package com.eval.gameeval.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component
@ConfigurationProperties("app.ai")
@Getter
@Setter
public class AiProperties {
    private static final URI CHAT_URL = URI.create("https://api.deepseek.com/chat/completions");
    private static final Set<String> MODELS = Set.of("deepseek-flash", "deepseek-v4-pro");

    private boolean enabled;
    private boolean rubricEnabled;
    private boolean reportEnabled;
    private boolean reviewEnabled;
    private long reviewDailyTokens;
    private boolean submissionEnabled;
    private boolean submissionWorkerEnabled = true;
    private long submissionDailyTokens;
    private int submissionLeaseSeconds = 60;
    private int submissionQueueLimit = 100;
    private int submissionWorkers = 2;
    private String submissionUploadDir = "./uploads";
    private boolean reportWorkerEnabled = true;
    private long reportDailyTokens;
    private int reportLeaseSeconds = 60;
    private int reportQueueLimit = 100;
    private int reportWorkers = 2;
    private String endpoint;
    /** 运维显式授权的完整 Chat Completions 地址（逗号分隔，精确匹配）；为空时只允许官方 DeepSeek 地址。 */
    private String allowedEndpoints = "";
    private String apiKey;
    private String provider = "deepseek";
    private String model;
    /** 运维显式授权的模型名（逗号分隔，精确匹配）；为空时只允许内置 DeepSeek 模型。 */
    private String allowedModels = "";
    private long dailyTokens;
    private int requestsPerMinute;
    private int maxOutputTokens = 4096;
    private int timeoutSeconds = 25;

    @Bean
    public InstantSource aiTimeSource() {
        return InstantSource.system();
    }

    public boolean available() {
        return rubricEnabled && dailyTokens > 0 && configured();
    }

    public boolean reviewAvailable() {
        return reviewEnabled && reviewDailyTokens > 0 && configured();
    }

    public boolean submissionAvailable() {
        return submissionEnabled && submissionDailyTokens > 0 && configured()
                && submissionLeaseSeconds >= timeoutSeconds + 5 && submissionLeaseSeconds <= 600
                && submissionQueueLimit > 0 && submissionQueueLimit <= 10000
                && submissionWorkers > 0 && submissionWorkers <= 16;
    }

    public boolean reportAvailable() {
        return reportEnabled && reportDailyTokens > 0 && configured()
                && reportLeaseSeconds >= timeoutSeconds + 5 && reportLeaseSeconds <= 600
                && reportQueueLimit > 0 && reportQueueLimit <= 10000
                && reportWorkers > 0 && reportWorkers <= 16;
    }

    private boolean configured() {
        return enabled && requestsPerMinute > 0
                && maxOutputTokens >= 1 && maxOutputTokens <= 32768 && timeoutSeconds >= 1 && timeoutSeconds <= 25
                && "deepseek".equals(provider) && modelAllowed()
                && apiKey != null && apiKey.matches("[!-~]+") && chatEndpoint() != null;
    }

    private boolean modelAllowed() {
        if (model == null || model.isBlank()) return false;
        return MODELS.contains(model) || csv(allowedModels).contains(model);
    }

    public URI chatEndpoint() {
        if (endpoint == null || endpoint.isBlank()) return null;
        String candidate = endpoint.trim();
        if (CHAT_URL.toString().equals(candidate)) return CHAT_URL;
        if (!csv(allowedEndpoints).contains(candidate)) return null;
        try {
            URI uri = URI.create(candidate);
            String scheme = uri.getScheme();
            if (uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static List<String> csv(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.isBlank()) return result;
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) result.add(trimmed);
        }
        return result;
    }
}
