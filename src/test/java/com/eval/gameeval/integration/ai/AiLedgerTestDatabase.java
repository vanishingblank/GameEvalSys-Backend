package com.eval.gameeval.integration.ai;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.Profiles;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Give committed ledger writes and the expiry scheduler a private MariaDB database. */
public final class AiLedgerTestDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final Pattern LOCAL_DB = Pattern.compile(
            "(jdbc:mariadb://(?:127[.]0[.]0[.]1|localhost):[0-9]+/)([A-Za-z0-9_]{1,64})(?:[?].*)?");
    private static final Set<String> RESERVED = Set.of("gameeval", "mysql", "information_schema", "performance_schema", "sys");
    private static final String DB_OPTIONS =
            "?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        var environment = context.getEnvironment();
        var source = LOCAL_DB.matcher(environment.getRequiredProperty("spring.datasource.url"));
        String configured = environment.getProperty("TEST_DB_NAME", "gameeval_test");
        if (!environment.acceptsProfiles(Profiles.of("test")) || !source.matches()
                || !source.group(2).equals(configured) || RESERVED.contains(configured.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("Expected the configured loopback test database");
        }
        String user = environment.getRequiredProperty("spring.datasource.username");
        String password = environment.getProperty("spring.datasource.password", "");
        String name = "gameeval_test_ai_" + UUID.randomUUID().toString().replace("-", "");
        String adminUrl = source.group(1) + configured + DB_OPTIONS;
        String isolatedUrl = source.group(1) + name + DB_OPTIONS;

        // Register before the data source so cleanup runs after the pool has closed.
        var beans = (DefaultListableBeanFactory) context.getBeanFactory();
        try (var connection = DriverManager.getConnection(adminUrl, user, password);
             var ddl = connection.createStatement()) {
            ddl.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            beans.registerDisposableBean("aiLedgerTestDatabase", () -> {
                try (var cleanup = DriverManager.getConnection(adminUrl, user, password);
                     var statement = cleanup.createStatement()) {
                    statement.execute("DROP DATABASE " + name);
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Unable to create the isolated AI test database", e);
        }

        environment.getPropertySources().addFirst(new MapPropertySource("aiLedgerTestDatabase", Map.of(
                "spring.datasource.url", isolatedUrl,
                "spring.datasource.hikari.jdbc-url", isolatedUrl,
                "spring.flyway.enabled", true,
                "spring.flyway.url", isolatedUrl,
                "spring.flyway.user", user,
                "spring.flyway.password", password,
                "spring.flyway.default-schema", name,
                "spring.flyway.schemas", name)));
    }
}
