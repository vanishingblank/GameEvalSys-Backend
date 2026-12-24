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
    private boolean enabled;
    private boolean rubricEnabled;
    private boolean reportEnabled;
    private boolean reportWorkerEnabled = true;
    private long reportDailyTokens;
    private int reportLeaseSeconds = 60;
    private int reportQueueLimit = 100;
    private int reportWorkers = 2;
    private String endpoint;
    private String apiKey;
    private String provider = "openai-compatible";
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

    public boolean reportAvailable() {
        return reportEnabled && reportDailyTokens > 0 && configured()
                && reportLeaseSeconds >= timeoutSeconds + 5 && reportLeaseSeconds <= 600
                && reportQueueLimit > 0 && reportQueueLimit <= 10000
                && reportWorkers > 0 && reportWorkers <= 16;
    }

    private boolean configured() {
        if (!enabled || requestsPerMinute < 1
                || maxOutputTokens < 1 || maxOutputTokens > 32768 || timeoutSeconds < 1 || timeoutSeconds > 25
                || model == null || !model.matches("[a-zA-Z0-9_./:-]{1,128}")
                || provider == null || !provider.matches("[a-zA-Z0-9_.-]{1,64}")
                || apiKey == null || !apiKey.matches("[!-~]+") || endpoint == null) return false;
        try {
            URI uri = URI.create(endpoint);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getQuery() != null) return false;
            return "https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                    && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
