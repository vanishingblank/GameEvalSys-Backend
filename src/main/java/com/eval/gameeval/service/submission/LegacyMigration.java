package com.eval.gameeval.service.submission;

import ch.qos.logback.classic.Level;
import com.eval.gameeval.config.AiProperties;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HexFormat;

/** 独立运维入口。不启动 Spring 应用、Flyway、缓存或异步工作线程。 */
public final class LegacyMigration {
    private static final String PAGE = """
            SELECT id,file_path,file_hash,file_size,file_original_name,
                   ppt_path,ppt_hash,ppt_size,ppt_original_name
              FROM submission_record WHERE id > ? AND id <= ? ORDER BY id LIMIT 100
            """;

    private long rows, lastId, legacy, nativeCount, copied, existing, failed;
    private final SubmissionStorage local;
    private final SubmissionStorage remote;
    private final S3Client writer;
    private final String bucket;

    private LegacyMigration(SubmissionStorage local, SubmissionStorage remote, S3Client writer, String bucket) {
        this.local = local;
        this.remote = remote;
        this.writer = writer;
        this.bucket = bucket;
    }

    public static void main(String[] args) {
        // 独立启动时没有应用的日志配置。避免数据库驱动和 SDK 输出请求、签名及文件位置。
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger("ROOT")).setLevel(Level.OFF);
        System.exit(run(args, new StandardEnvironment()));
    }

    static int run(String[] args, Environment env) {
        if (args.length != 1 || !args[0].matches("inventory|copy|verify")) {
            System.err.println("usage: LegacyMigration inventory|copy|verify");
            return 2;
        }
        String mode = args[0];
        try {
            long after = Long.parseLong(env.getProperty("MIGRATION_AFTER_ID", "0"));
            long through = Long.parseLong(env.getProperty("MIGRATION_THROUGH_ID", Long.toString(Long.MAX_VALUE)));
            if (after < 0 || through <= after) throw new IllegalArgumentException();
            var settings = new AiProperties();
            if (!mode.equals("verify")) settings.setSubmissionUploadDir(required(env, "AI_SUBMISSION_UPLOAD_DIR"));
            try (var local = new SubmissionStorage(settings);
                 var remote = mode.equals("inventory") ? null : SubmissionStorageConfig.remote(settings, env, true);
                 var writer = mode.equals("copy") ? SubmissionStorageConfig.client(env, "MIGRATION_S3_") : null;
                 var db = connect(env)) {
                var job = new LegacyMigration(local, remote, writer, env.getProperty("SUBMISSION_S3_BUCKET"));
                job.scan(db, after, through);
                System.out.printf("mode=%s rows=%d lastId=%d legacy=%d native=%d copied=%d existing=%d failed=%d%n",
                        mode, job.rows, job.lastId, job.legacy, job.nativeCount, job.copied, job.existing, job.failed);
                if (job.rows == 0) {
                    System.err.println("EMPTY: no submission records in selected range");
                    return 3;
                }
                return job.failed == 0 ? 0 : 1;
            }
        } catch (SQLException e) {
            System.err.println("migration stopped: database access failed");
        } catch (RuntimeException e) {
            System.err.println("migration stopped: invalid configuration or initialization failure");
        }
        return 2;
    }

    private static String required(Environment env, String name) {
        String value = env.getRequiredProperty(name);
        if (value.isBlank()) throw new IllegalArgumentException();
        return value;
    }

    private static Connection connect(Environment env) throws SQLException {
        String url = required(env, "MIGRATION_DB_URL");
        // 只接收单一 MariaDB 地址。凭证由独立环境变量提供，禁止通过 URL 覆盖或注入连接初始化语句。
        if (!url.matches("jdbc:mariadb://[a-zA-Z0-9._:\\[\\]-]+/[a-zA-Z0-9_-]+"
                + "(?:\\?sslMode=(?:disable|trust|verify-ca|verify-full))?")) {
            throw new IllegalArgumentException();
        }
        return DriverManager.getConnection(url, required(env, "MIGRATION_DB_USER"), required(env, "MIGRATION_DB_PASSWORD"));
    }

    private void scan(Connection db, long after, long through) throws SQLException {
        db.setReadOnly(true);
        try (var statement = db.createStatement()) {
            statement.execute("SET SESSION TRANSACTION READ ONLY");
        }
        lastId = after;
        try (var page = db.prepareStatement(PAGE)) {
            page.setQueryTimeout(30);
            page.setLong(2, through);
            while (lastId < through) {
                page.setLong(1, lastId);
                try (var records = page.executeQuery()) {
                    if (!records.next()) break;
                    do {
                        lastId = records.getLong("id");
                        rows++;
                        process(records, "file");
                        process(records, "ppt");
                    } while (records.next());
                }
            }
        }
    }

    private void process(ResultSet record, String part) throws SQLException {
        String path = record.getString(part + "_path");
        String hash = record.getString(part + "_hash");
        Long size = record.getObject(part + "_size", Long.class);
        String name = record.getString(part + "_original_name");
        if (part.equals("ppt") && path == null && hash == null && size == null && name == null) {
            return;
        }
        boolean nativeObject = SubmissionStorage.isNative(path);
        if (nativeObject) nativeCount++;
        else legacy++;
        String stage = "metadata";
        try {
            // 下载需要非空原名，不能只凭桶内字节完整就允许切换。
            if (name == null || name.trim().isBlank()) throw new IllegalArgumentException();
            String key = SubmissionStorage.objectKey(path, hash, size);
            if (!nativeObject && (remote == null || writer != null)) {
                stage = "local";
                try (InputStream input = local.openVerified(path, hash, size)) {
                    if (writer != null) {
                        stage = "put";
                        copyIfAbsent(key, hash, size, input);
                    }
                }
            }
            if (remote != null) {
                stage = "remote";
                // openVerified 已在返回前完整校验大小与摘要，包括冲突时原有对象的内容。
                remote.openVerified(path, hash, size).close();
            }
        } catch (IOException | RuntimeException e) {
            failed++;
            System.err.printf("row=%d part=%s failedAt=%s%n", lastId, part, stage);
        }
    }

    private void copyIfAbsent(String key, String hash, long size, InputStream input) {
        String checksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(hash.strip()));
        var request = PutObjectRequest.builder().bucket(bucket).key(key).ifNoneMatch("*")
                .checksumSHA256(checksum).contentLength(size).build();
        try {
            writer.putObject(request, RequestBody.fromInputStream(input, size));
            copied++;
        } catch (S3Exception ex) {
            if (ex.statusCode() != 412) throw ex;
            existing++;
        }
    }
}
