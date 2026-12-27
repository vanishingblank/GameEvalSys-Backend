package com.eval.gameeval.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AiFeatureLimitsTest {
    @Test
    void freshInstallHasEnoughTimeToGenerateAFullDraftAndGradeSubmissions() throws IOException {
        var settings = fromYaml(Map.of());
        assertThat(settings.getMaxOutputTokens()).isEqualTo(8192);
        assertThat(settings.getTimeoutSeconds()).isEqualTo(90);
        assertThat(settings.getSubmissionLeaseSeconds()).isGreaterThanOrEqualTo(125);
        assertThat(settings.getReviewMaxOutputTokens()).isEqualTo(256);
        assertThat(settings.getReportMaxOutputTokens()).isEqualTo(512);
        assertThat(settings.getSubmissionMaxOutputTokens()).isEqualTo(8192);
        assertThat(settings.getSubmissionTimeoutSeconds()).isEqualTo(120);
        assertThat(settings.getReportTimeoutSeconds()).isEqualTo(30);
        assertThat(settings.getReviewTimeoutSeconds()).isEqualTo(30);
        assertThat(settings.getRubricBriefMaxChars()).isEqualTo(8000);
        assertThat(settings.getSubmissionMaterialMaxChars()).isEqualTo(32000);
    }

    @Test
    void legacyEnvironmentIsFallbackOnlyForMissingOverrides() throws IOException {
        var settings = fromYaml(Map.of("AI_MAX_OUTPUT_TOKENS", 1250, "AI_TIMEOUT_SECONDS", 21,
                "AI_RUBRIC_TIMEOUT_SECONDS", 90, "AI_REPORT_MAX_OUTPUT_TOKENS", 150,
                "AI_SUBMISSION_LEASE_SECONDS", 60, "AI_SUBMISSION_MATERIAL_MAX_CHARS", 28000));
        assertThat(settings.getTimeoutSeconds()).isEqualTo(90);
        assertThat(settings.getMaxOutputTokens()).isEqualTo(1250);
        assertThat(settings.getSubmissionMaxOutputTokens()).isEqualTo(1250);
        assertThat(settings.getReviewMaxOutputTokens()).isEqualTo(1250);
        assertThat(settings.getReportMaxOutputTokens()).isEqualTo(150);
        assertThat(settings.getSubmissionTimeoutSeconds()).isEqualTo(21);
        assertThat(settings.getReviewTimeoutSeconds()).isEqualTo(21);
        assertThat(settings.getSubmissionMaterialMaxChars()).isEqualTo(28000);
    }

    @Test
    void shortLegacyLeasesKeepTheirOldTimeoutWhenNoExplicitTimeoutWasGiven() throws IOException {
        var settings = fromYaml(Map.of("AI_SUBMISSION_LEASE_SECONDS", 60, "AI_REPORT_LEASE_SECONDS", 30));
        assertThat(settings.getSubmissionTimeoutSeconds()).isEqualTo(25);
        assertThat(settings.getReportTimeoutSeconds()).isEqualTo(25);
        assertThat(settings.getTimeoutSeconds()).isEqualTo(90);
    }

    @Test
    void eachFeatureChecksItsOwnLimitsAndLease() throws IOException {
        var settings = fromYaml(Map.of("AI_SUBMISSION_TIMEOUT_SECONDS", 120, "AI_REPORT_TIMEOUT_SECONDS", 30));
        settings.setEnabled(true);
        settings.setRubricEnabled(true);
        settings.setSubmissionEnabled(true);
        settings.setReviewEnabled(true);
        settings.setReportEnabled(true);
        settings.setEndpoint("https://api.deepseek.com/chat/completions");
        settings.setModel("deepseek-flash");
        settings.setRequestsPerMinute(3);
        settings.setApiKey("synthetic");
        settings.setDailyTokens(100000L);
        settings.setSubmissionDailyTokens(100000L);
        settings.setReportDailyTokens(100000L);
        settings.setReviewDailyTokens(100000L);
        settings.setSubmissionLeaseSeconds(124);
        settings.setReportLeaseSeconds(35);
        assertThat(settings.submissionAvailable()).isFalse();
        assertThat(settings.reportAvailable()).isTrue();
        settings.setReportLeaseSeconds(34);
        settings.setSubmissionLeaseSeconds(125);
        settings.setRubricBriefMaxChars(8001);
        assertThat(settings.available()).isFalse();
        assertThat(settings.submissionAvailable()).isTrue();
        assertThat(settings.reportAvailable()).isFalse();
        assertThat(settings.reviewAvailable()).isTrue();
        settings.setReviewTimeoutSeconds(31);
        settings.setSubmissionMaterialMaxChars(64001);
        assertThat(settings.reviewAvailable()).isFalse();
        assertThat(settings.submissionAvailable()).isFalse();
    }

    private static AiProperties fromYaml(Map<String, Object> overrides) throws IOException {
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("overrides", overrides));
        var yaml = new YamlPropertySourceLoader();
        for (var source : yaml.load("application", new ClassPathResource("application.yml"))) {
            sources.addLast(source);
        }
        return Binder.get(env).bind("app.ai", AiProperties.class).get();
    }
}
