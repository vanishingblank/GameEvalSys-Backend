package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
class SubmissionStorageConfig {
    @Bean(destroyMethod = "close")
    SubmissionStorage submissionStorage(AiProperties settings, Environment env) {
        String mode = env.getProperty("SUBMISSION_STORAGE", "local");
        String legacy = env.getProperty("SUBMISSION_LEGACY_STORAGE", "local");
        if (!"local".equals(legacy) && !("s3".equals(legacy) && "s3".equals(mode))) {
            throw new IllegalStateException("SUBMISSION_LEGACY_STORAGE must be local, or s3 with SUBMISSION_STORAGE=s3");
        }
        if ("local".equals(mode)) return new SubmissionStorage(settings);
        if (!"s3".equals(mode)) throw new IllegalStateException("SUBMISSION_STORAGE must be local or s3");
        return remote(settings, env, "s3".equals(legacy));
    }

    static SubmissionStorage remote(AiProperties settings, Environment env, boolean legacyOnS3) {
        return new SubmissionStorage(settings, client(env, "SUBMISSION_S3_"),
                required(env, "SUBMISSION_S3_BUCKET"), legacyOnS3);
    }

    static S3Client client(Environment env, String credentialsPrefix) {
        URI endpoint = endpoint(required(env, "SUBMISSION_S3_ENDPOINT"));
        String bucket = required(env, "SUBMISSION_S3_BUCKET");
        String region = env.getProperty("SUBMISSION_S3_REGION", "us-east-1");
        if (!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") || bucket.contains("..")
                || bucket.matches("(?:[0-9]+\\.){3}[0-9]+") || !region.matches("[a-z0-9][a-z0-9-]*")) {
            throw new IllegalStateException("Invalid SUBMISSION_S3_BUCKET or SUBMISSION_S3_REGION");
        }
        var credentials = AwsBasicCredentials.create(required(env, credentialsPrefix + "ACCESS_KEY"),
                required(env, credentialsPrefix + "SECRET_KEY"));
        return S3Client.builder()
                .endpointOverride(endpoint).forcePathStyle(true).region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(credentials))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(30)))
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMinutes(5)))
                .build();
    }

    private static String required(Environment env, String name) {
        String value = env.getProperty(name);
        if (value == null || value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static URI endpoint(String value) {
        try {
            URI uri = new URI(value);
            if (("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                    && uri.getHost() != null && uri.getPort() != 0 && uri.getPort() <= 65535
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) {
                return uri;
            }
        } catch (URISyntaxException ignored) {
            // 错误中不能包含来自配置的地址或凭证。
        }
        throw new IllegalStateException("Invalid SUBMISSION_S3_ENDPOINT");
    }
}
