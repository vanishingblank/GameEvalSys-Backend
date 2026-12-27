package com.eval.gameeval.service.submission;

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

/** 下载和评分共用上传目录边界及文件完整性验证。 */
public final class SubmissionStorage {
    private static final String PREFIX = "/uploads/";

    private SubmissionStorage() {}

    static Path verifiedPath(String directory, String storedPath, String hash, Long size, String label) {
        Path file = resolve(directory, storedPath);
        try (InputStream ignored = openVerified(file, hash, size, label)) {
            return file;
        } catch (IOException e) {
            throw unavailable();
        }
    }

    /** 下载始终读取校验过的同一个文件句柄，避免二次按路径打开。 */
    public static InputStream openVerified(String directory, String storedPath, String hash, Long size) {
        return openVerified(resolve(directory, storedPath), hash, size, "作业文件");
    }

    private static Path resolve(String directory, String storedPath) {
        if (directory == null || directory.isBlank() || storedPath == null || storedPath.isBlank()) {
            throw unavailable();
        }
        if (!storedPath.startsWith(PREFIX) || storedPath.indexOf('\\') >= 0) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径不在上传目录内");
        }
        try {
            Path root = Path.of(directory).toRealPath();
            Path relative = Path.of(storedPath.substring(PREFIX.length()));
            if (relative.isAbsolute() || relative.toString().isBlank() || !relative.normalize().equals(relative)
                    || !root.resolve(relative).normalize().startsWith(root)) {
                throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
            }
            Path file = root.resolve(relative);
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

    private static InputStream openVerified(Path file, String hash, Long size, String label) {
        if (hash == null || hash.isBlank() || size == null || size <= 0) {
            throw unavailable();
        }
        try {
            FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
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
