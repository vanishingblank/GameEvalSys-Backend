package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/** 下载和评分共用上传目录边界及文件完整性验证。 */
public final class SubmissionStorage implements AutoCloseable {
    private static final String PREFIX = "/uploads/";
    private static final String OBJECT_PREFIX = PREFIX + "objects/";
    private static final Pattern OBJECT_PATH = Pattern.compile(OBJECT_PREFIX
            + "v1/[0-9]{4}/[0-9]{2}/[0-9]{2}/upload_[0-9]{8}_[a-f0-9]{32}\\.(zip|rar|7z|pdf|ppt|pptx)");
    private static final long MAX_OBJECT_SIZE = 5L * 1024 * 1024 * 1024;

    private final AiProperties settings;
    private final S3Client client;
    private final String bucket;
    private final boolean legacyOnS3;

    SubmissionStorage(AiProperties settings) {
        this(settings, null, null, false);
    }

    SubmissionStorage(AiProperties settings, S3Client client, String bucket, boolean legacyOnS3) {
        this.settings = settings;
        this.client = client;
        this.bucket = bucket;
        this.legacyOnS3 = legacyOnS3;
    }

    @Override
    public void close() {
        if (client != null) client.close();
    }

    /** 旧路径读切至对象存储后，禁止再写入未迁移的本地文件回执。 */
    public boolean accepts(String path, Long size) {
        if (path == null || !path.startsWith(PREFIX)) return false;
        if (!isNative(path)) return !legacyOnS3;
        return client != null && OBJECT_PATH.matcher(path).matches() && validSize(size);
    }

    static boolean isNative(String path) {
        return path != null && path.startsWith(OBJECT_PREFIX);
    }

    private static boolean validSize(Long size) {
        return size != null && size > 0 && size <= MAX_OBJECT_SIZE;
    }

    /** 数据库路径和评分摘要保持原值。历史对象只按已校验的内容哈希寻址。 */
    static String objectKey(String path, String hash, Long size) {
        if (!validSize(size) || hash == null || !hash.strip().matches("[a-fA-F0-9]{64}")) throw unavailable();
        if (isNative(path)) {
            if (!OBJECT_PATH.matcher(path).matches()) throw unavailable();
            return path.substring(PREFIX.length());
        }
        relativeLegacyPath(path);
        return "objects/v1/legacy/" + hash.strip().toLowerCase(Locale.ROOT);
    }

    /** 评分解析 ZIP 需要随机访问，在整个解析周期内持有临时文件。 */
    record VerifiedFile(Path path, boolean temporary) implements AutoCloseable {
        @Override
        public void close() {
            if (temporary) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw unavailable();
                }
            }
        }
    }

    VerifiedFile verifiedPath(String storedPath, String hash, Long size, String label) {
        VerifiedFile file = materialize(storedPath, hash, size);
        try (InputStream ignored = openVerified(file.path(), hash, size, label, false)) {
            return file;
        } catch (IOException | RuntimeException ex) {
            file.close();
            if (ex instanceof SubmissionSourceException source) throw source;
            throw unavailable();
        }
    }

    /** 下载直接返回校验过的文件句柄，对象临时文件随句柄关闭清理。 */
    public InputStream openVerified(String storedPath, String hash, Long size) {
        VerifiedFile file = materialize(storedPath, hash, size);
        try {
            return openVerified(file.path(), hash, size, "作业文件", file.temporary());
        } catch (RuntimeException ex) {
            file.close();
            throw ex;
        }
    }

    private VerifiedFile materialize(String storedPath, String hash, Long size) {
        if (!legacyOnS3 && !isNative(storedPath)) {
            return new VerifiedFile(resolve(settings.getSubmissionUploadDir(), storedPath), false);
        }
        if (client == null) throw unavailable();
        var request = GetObjectRequest.builder().bucket(bucket).key(objectKey(storedPath, hash, size)).build();
        // 不接受来自对象响应的任意长度。上限由已签收的大小决定，失败时清理部分文件。
        Path temp = null;
        try {
            temp = Files.createTempFile("gameeval-submission-", ".tmp");
            Path target = temp;
            client.getObject(request, (response, input) -> {
                if (!size.equals(response.contentLength())) {
                    input.abort();
                    throw unavailable();
                }
                // SDK 如重试，必须从头覆盖已写入的前缀。
                try (var output = Files.newOutputStream(target, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                    long remaining = size;
                    byte[] buffer = new byte[64 * 1024];
                    while (remaining > 0) {
                        int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (count < 0) throw unavailable();
                        output.write(buffer, 0, count);
                        remaining -= count;
                    }
                    if (input.read() != -1) throw unavailable();
                    return response;
                }
            });
            return new VerifiedFile(temp, true);
        } catch (IOException | RuntimeException ex) {
            if (temp != null) new VerifiedFile(temp, true).close();
            throw unavailable();
        }
    }

    private static Path relativeLegacyPath(String storedPath) {
        if (storedPath == null || storedPath.isBlank()) throw unavailable();
        if (!storedPath.startsWith(PREFIX) || storedPath.indexOf('\\') >= 0) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径不在上传目录内");
        }
        try {
            Path relative = Path.of(storedPath.substring(PREFIX.length()));
            // normalize() 保留以 ".." 开头的相对路径，远端校验不能依赖本地根目录。
            if (relative.isAbsolute() || relative.toString().isBlank() || relative.startsWith("..")
                    || !relative.normalize().equals(relative)) {
                throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
            }
            return relative;
        } catch (InvalidPathException e) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
        }
    }

    private static Path resolve(String directory, String storedPath) {
        if (directory == null || directory.isBlank()) throw unavailable();
        Path relative = relativeLegacyPath(storedPath);
        try {
            Path root = Path.of(directory).toRealPath();
            Path file = root.resolve(relative);
            if (!file.normalize().startsWith(root)) throw unavailable();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().equals(file)) {
                throw unavailable();
            }
            return file;
        } catch (InvalidPathException e) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
        } catch (IOException | SecurityException e) {
            throw unavailable();
        }
    }

    private static InputStream openVerified(Path file, String hash, Long size, String label, boolean deleteOnClose) {
        if (hash == null || hash.isBlank() || size == null || size <= 0) {
            throw unavailable();
        }
        try {
            FileChannel channel = deleteOnClose
                    ? FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.DELETE_ON_CLOSE)
                    : FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            try {
                if (channel.size() != size) {
                    throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", label + "大小与提交记录不一致");
                }
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                while (channel.read(buffer) >= 0) {
                    digest.update(buffer.flip());
                    buffer.clear();
                }
                if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(hash.strip())) {
                    throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", label + "内容与提交记录不一致");
                }
                return Channels.newInputStream(channel.position(0));
            } catch (Exception e) {
                channel.close();
                throw e;
            }
        } catch (IOException | NoSuchAlgorithmException | SecurityException e) {
            throw unavailable();
        }
    }

    private static SubmissionSourceException unavailable() {
        return new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件不存在或不可读");
    }
}
