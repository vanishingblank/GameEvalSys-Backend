package com.eval.gameeval.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/** Only create and remove fresh randomly named databases on the isolated test server. */
class SchemaMigrationPathsTest {
    private final String url = System.getenv().getOrDefault("SPRING_DATASOURCE_URL",
            "jdbc:mariadb://127.0.0.1:3306/gameeval_test");
    private final String user = System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "root");
    private final String password = System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", "");

    private static final Pattern LOCAL_DB = Pattern.compile(
            "(jdbc:mariadb://(?:127[.]0[.]0[.]1|localhost):[0-9]+/)([A-Za-z0-9_]{1,64})([?].*)?");
    private static final String LEGACY_USER = """
            SELECT id,username,SHA2(password,256),name,role,is_enabled,is_deleted,deleted_time,
                   delete_token,create_time,update_time FROM sys_user WHERE username='synthetic' ORDER BY id
            """;

    private static String isolatedUrl(String source, String configuredName, String freshName) {
        var match = LOCAL_DB.matcher(source);
        if (!match.matches() || !match.group(2).equals(configuredName)
                || Set.of("gameeval", "mysql", "information_schema", "performance_schema", "sys")
                        .contains(configuredName.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Expected the configured loopback test database");
        }
        return match.group(1) + freshName + Objects.toString(match.group(3), "");
    }

    @Test
    void onlyReplaceTheExplicitLocalTestDatabase() {
        String server = "jdbc:mariadb://127.0.0.1:3306/";
        assertThat(isolatedUrl(server + "gameeval_test", "gameeval_test", "fresh")).isEqualTo(server + "fresh");
        assertThat(isolatedUrl(server + "review55_test?useSSL=false", "review55_test", "fresh"))
                .isEqualTo(server + "fresh?useSSL=false");
        assertThatIllegalArgumentException().isThrownBy(() -> isolatedUrl(server + "gameeval", "gameeval", "fresh"));
        assertThatIllegalArgumentException().isThrownBy(() -> isolatedUrl(server + "other", "gameeval_test", "fresh"));
        assertThatIllegalArgumentException().isThrownBy(() ->
                isolatedUrl("jdbc:mariadb://example.invalid:3306/gameeval_test", "gameeval_test", "fresh"));
    }

    @Test
    void installAndUpgradeMatchAnEmptyFlywayDatabase(@TempDir Path install) throws Exception {
        String configuredName = System.getenv().getOrDefault("TEST_DB_NAME", "gameeval_test");
        isolatedUrl(url, configuredName, configuredName); // guard before any connection or DDL
        String script = Files.readString(Path.of("deploy/shared/mariadb/01-schema.sql"));
        assertThat(script).containsOnlyOnce("\nUSE gameeval;\n");
        Files.writeString(install.resolve("V1__install.sql"), script.split("\nUSE gameeval;\n", 2)[1]);
        List<String> created = new ArrayList<>();
        try (Connection admin = DriverManager.getConnection(url, user, password);
             Statement ddl = admin.createStatement()) {
            try {
                List<String> reference = null;
                for (String route : List.of("empty", "install", "upgrade", "v8")) {
                    String name = "gameeval_test_" + route + "_" + UUID.randomUUID().toString().replace("-", "");
                    ddl.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                    created.add(name);
                    String jdbc = isolatedUrl(url, configuredName, name);
                    try (Connection db = DriverManager.getConnection(jdbc, user, password);
                         Statement sql = db.createStatement()) {
                        if (route.equals("install")) {
                            Flyway.configure().dataSource(jdbc, user, password).locations("filesystem:" + install)
                                    .table("install_history").load().migrate();
                            assertThat(snapshot(sql)).isEqualTo(reference);
                        }
                        List<String> legacy = List.of();
                        if (route.equals("upgrade")) {
                            Flyway.configure().dataSource(jdbc, user, password).target("2").load().migrate();
                            assertThat(rows(sql, "SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank"))
                                    .containsExactly("1", "2");
                            sql.execute("INSERT INTO sys_user(username,password,name,role) VALUES('synthetic','disabled','旧数据','normal')");
                            sql.execute("INSERT INTO scoring_standard(id,creator_id,name) SELECT 101,id,'合成标准' FROM sys_user WHERE username='synthetic'");
                            sql.execute("""
                                    INSERT INTO project(id,name,creator_id,standard_id,start_date,end_date,allow_submission)
                                    SELECT 102,'合成项目',id,101,'2026-01-01','2027-01-01',1 FROM sys_user WHERE username='synthetic'
                                    """);
                            sql.execute("""
                                    INSERT INTO submission_record(project_id,user_id,file_path,file_hash,file_size,
                                        file_original_name,ppt_path,ppt_hash,ppt_size,ppt_original_name)
                                    SELECT 102,id,'p.zip','archive',123,'p.zip','p.pdf','slides',456,'p.pdf'
                                    FROM sys_user WHERE username='synthetic'
                                    """);
                            legacy = rows(sql, LEGACY_USER);
                            assertThat(legacy).hasSize(1);
                        }
                        if (route.equals("v8")) {
                            Flyway.configure().dataSource(jdbc, user, password).target("8").load().migrate();
                            sql.execute("""
                                    INSERT INTO ai_settings (
                                        id,enabled,rubric_enabled,review_enabled,report_enabled,submission_enabled,
                                        endpoint,model,daily_tokens,review_daily_tokens,report_daily_tokens,submission_daily_tokens,
                                        requests_per_minute,max_output_tokens,timeout_seconds,
                                        report_worker_enabled,report_workers,report_lease_seconds,report_queue_limit,
                                        submission_worker_enabled,submission_workers,submission_lease_seconds,submission_queue_limit,
                                        revision,created_at,updated_at)
                                    VALUES (1,0,0,0,0,0,'https://example.invalid','test',10,20,30,40,4,777,23,
                                            0,1,30,99,0,1,35,99,7,'2025-01-02','2025-01-02')
                                    """);
                        }
                        Flyway flyway = Flyway.configure().dataSource(jdbc, user, password)
                                .baselineOnMigrate(true).baselineVersion("1").load();
                        var result = flyway.migrate();
                        if (route.equals("upgrade")) {
                            assertThat(rows(sql, LEGACY_USER)).isEqualTo(legacy);
                            assertThat(result.migrationsExecuted).isEqualTo(flyway.info().applied().length - 2);
                            assertThat(rows(sql, """
                                    SELECT p.submission_ppt_mode,s.ppt_path,s.ppt_hash,s.ppt_size,s.ppt_original_name
                                    FROM project p JOIN submission_record s ON s.project_id=p.id WHERE p.id=102
                                    """)).containsExactly("REQUIRED|p.pdf|slides|456|p.pdf");
                        }
                        if (route.equals("v8")) {
                            assertThat(rows(sql, """
                                    SELECT max_output_tokens,timeout_seconds,review_max_output_tokens,review_timeout_seconds,
                                           report_max_output_tokens,report_timeout_seconds,submission_max_output_tokens,
                                           submission_timeout_seconds,rubric_brief_max_chars,submission_material_max_chars,
                                           daily_tokens,review_daily_tokens,report_daily_tokens,submission_daily_tokens,
                                           report_lease_seconds,submission_lease_seconds,revision FROM ai_settings WHERE id=1
                                    """)).containsExactly("777|23|777|23|777|23|777|23|2000|20000|10|20|30|40|30|35|7");
                        }
                        assertThat(rows(sql, """
                                SELECT column_name FROM information_schema.columns
                                WHERE table_schema=DATABASE() AND table_name='submission_record'
                                  AND column_name LIKE 'ppt_%' AND is_nullable='YES'
                                """)).containsExactlyInAnyOrder("ppt_path", "ppt_hash", "ppt_size", "ppt_original_name");
                        flyway.validate();
                        assertThat(flyway.info().pending()).isEmpty();
                        assertThat(rows(sql, "SELECT COUNT(*) FROM project_peer_roster")).containsExactly("0");
                        assertThat(rows(sql, "SELECT COUNT(*) FROM project_peer_member")).containsExactly("0");
                        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(2);
                        List<String> actual = snapshot(sql);
                        if (reference == null) reference = actual;
                        assertThat(actual).as(route).isEqualTo(reference);
                        List<String> history = rows(sql, "SELECT * FROM flyway_schema_history ORDER BY installed_rank");
                        assertThat(flyway.migrate().migrationsExecuted).isZero();
                        assertThat(rows(sql, "SELECT * FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(history);
                        assertThat(snapshot(sql)).isEqualTo(reference);
                        if (route.equals("upgrade")) {
                            assertThat(rows(sql, LEGACY_USER)).isEqualTo(legacy);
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
        out.addAll(rows(sql, "SELECT EVENT_NAME,EVENT_DEFINITION,INTERVAL_VALUE,INTERVAL_FIELD,TIME(STARTS),STATUS " +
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
