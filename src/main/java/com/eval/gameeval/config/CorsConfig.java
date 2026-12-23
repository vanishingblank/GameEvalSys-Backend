package com.eval.gameeval.config;

import com.eval.gameeval.interceptor.RequestIdFilter;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

    @Value("${app.cors.allowed-origins:http://localhost:5173,http://localhost,http://192.168.1.151:8999,http://192.168.1.151:8899,http://192.168.175.1:5173}")
    private String allowedOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = parseOrigins(allowedOrigins);
        boolean allowAll = Arrays.stream(origins).anyMatch("*"::equals);

        if (allowAll) {
            registry.addMapping("/**")
                    .allowedOriginPatterns("*")
                    .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                    // allowedHeaders("*") 已允许 X-Request-Id；响应中显式暴露，便于前端读取错误请求的 requestId
                    .allowedHeaders("*")
                    .exposedHeaders(RequestIdFilter.HEADER_NAME)
                    .allowCredentials(true)
                    .maxAge(3600);
            return;
        }

        registry.addMapping("/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                // 仅新增暴露请求 ID 响应头；允许来源/方法/凭据策略保持不变（G06-B #35）
                .exposedHeaders(RequestIdFilter.HEADER_NAME)
                .allowCredentials(true)
                .maxAge(3600);
    }

    private static String[] parseOrigins(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[0];
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }
}
