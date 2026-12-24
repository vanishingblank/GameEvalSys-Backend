package com.eval.gameeval.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Only create and remove fresh randomly named databases on the isolated test server. */
class SchemaMigrationPathsTest {
    private final String url = System.getenv().getOrDefault("SPRING_DATASOURCE_URL",
            "jdbc:mariadb://127.0.0.1:3306/gameeval_test");
    private final String user = System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "root");
    private final String password = System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", "");

    @Test
    void installAndUpgradeMatchAnEmptyFlywayDatabase(@TempDir Path install) throws Exception {
        assertThat(url).matches("jdbc:mariadb://(127[.]0[.]0[.]1|localhost):[0-9]+/gameeval_test(?:_[A-Za-z0-9_]+)?([?].*)?");
        String script = Files.readString(Path.of("deploy/shared/mariadb/01-schema.sql"));
        assertThat(script).containsOnlyOnce("\nUSE gameeval;\n");
        Files.writeString(install.resolve("V1__install.sql"), script.split("\nUSE gameeval;\n", 2)[1]);
        List<String> created = new ArrayList<>();
        try (Connection admin = DriverManager.getConnection(url, user, password);
             Statement ddl = admin.createStatement()) {
            try {
                List<String> reference = null;
                for (String route : List.of("empty", "install", "upgrade")) {
                    String name = "gameeval_test_" + route + "_" + UUID.randomUUID().toString().replace("-", "");
                    ddl.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                    created.add(name);
                    String jdbc = url.replaceFirst("/gameeval_test(?:_[A-Za-z0-9_]+)?(?=[?]|$)", "/" + name);
                    try (Connection db = DriverManager.getConnection(jdbc, user, password);
                         Statement sql = db.createStatement()) {
                        if (route.equals("install")) {
                            Flyway.configure().dataSource(jdbc, user, password).locations("filesystem:" + install)
                                    .table("install_history").load().migrate();
                            assertThat(snapshot(sql)).isEqualTo(reference);
                        }
                        if (route.equals("upgrade")) {
                            Flyway.configure().dataSource(jdbc, user, password).target("2").load().migrate();
                            sql.execute("INSERT INTO sys_user(username,password,name,role) VALUES('synthetic','disabled','旧数据','normal')");
                        }
                        Flyway flyway = Flyway.configure().dataSource(jdbc, user, password)
                                .baselineOnMigrate(true).baselineVersion("1").load();
                        flyway.migrate();
                        flyway.validate();
                        assertThat(flyway.info().pending()).isEmpty();
                        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(2);
                        List<String> actual = snapshot(sql);
                        if (reference == null) reference = actual;
                        assertThat(actual).as(route).isEqualTo(reference);
                        List<String> history = rows(sql, "SELECT * FROM flyway_schema_history ORDER BY installed_rank");
                        assertThat(flyway.migrate().migrationsExecuted).isZero();
                        assertThat(rows(sql, "SELECT * FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(history);
                        assertThat(snapshot(sql)).isEqualTo(reference);
                        if (route.equals("upgrade")) {
                            assertThat(rows(sql, "SELECT name FROM sys_user WHERE username='synthetic'")).containsExactly("旧数据");
                        }
                    }
                }
            } finally {
                for (String name : created) ddl.execute("DROP DATABASE " + name);
            }
        }
    }

    private List<String> snapshot(Statement sql) throws SQLException {
        List<String> out = new ArrayList<>();
        for (String table : rows(sql, "SHOW TABLES")) {
            if (Set.of("install_history", "flyway_schema_history").contains(table)) continue;
            out.add(rows(sql, "SHOW CREATE TABLE `" + table + "`").get(0).replaceAll(" AUTO_INCREMENT=[0-9]+", ""));
        }
        out.addAll(rows(sql, "SELECT EVENT_NAME,EVENT_DEFINITION,INTERVAL_VALUE,INTERVAL_FIELD,STATUS " +
                "FROM information_schema.EVENTS WHERE EVENT_SCHEMA=DATABASE() ORDER BY EVENT_NAME"));
        out.addAll(rows(sql, "SELECT id,parent_id,menu_code,menu_type,title,path,route_name,icon,hidden,component_code," +
                "sort_num,is_enabled,is_deleted FROM sys_menu ORDER BY id"));
        out.addAll(rows(sql, "SELECT role_code,menu_code FROM sys_role_menu ORDER BY role_code,menu_code"));
        return out;
    }

    private List<String> rows(Statement sql, String query) throws SQLException {
        List<String> result = new ArrayList<>();
        try (ResultSet rs = sql.executeQuery(query)) {
            while (rs.next()) {
                StringJoiner row = new StringJoiner("|");
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) row.add(rs.getString(i));
                result.add(row.toString());
            }
        }
        return result;
    }
}
