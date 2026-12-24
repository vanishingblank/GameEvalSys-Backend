package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.net.URI;

// Only test builds can substitute a loopback HTTP server for the official HTTPS destination.
@TestConfiguration(proxyBeanMethods = false)
public class LoopbackDeepSeek {
    @Bean
    @Primary
    @ConfigurationProperties("app.ai")
    public AiProperties localProvider() {
        return new Settings();
    }

    public static class Settings extends AiProperties {
        @Override
        public URI chatEndpoint() {
            String url = getEndpoint();
            return url != null && url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}/chat/completions")
                    ? URI.create(url) : null;
        }
    }
}
