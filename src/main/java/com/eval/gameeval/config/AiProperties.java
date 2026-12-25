package com.eval.gameeval.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.InstantSource;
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
    private String apiKey;
    private String provider = "deepseek";
    private String model;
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
                && "deepseek".equals(provider) && model != null && MODELS.contains(model)
                && apiKey != null && apiKey.matches("[!-~]+") && chatEndpoint() != null;
    }

    public URI chatEndpoint() {
        return CHAT_URL.toString().equals(endpoint) ? CHAT_URL : null;
    }
}
