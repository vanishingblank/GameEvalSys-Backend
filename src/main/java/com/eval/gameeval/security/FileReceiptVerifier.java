package com.eval.gameeval.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.time.Instant;

@Component
public class FileReceiptVerifier {
    private final String secret;
    private final String issuer;
    private final String audience;

    public FileReceiptVerifier(
            @Value("${upload.file-receipt.secret}") String secret,
            @Value("${upload.file-receipt.issuer:upload-bff}") String issuer,
            @Value("${upload.file-receipt.audience:game-evaluate-backend}") String audience
    ) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("upload.file-receipt.secret must contain at least 32 characters");
        }
        this.secret = secret;
        this.issuer = issuer;
        this.audience = audience;
    }

    public FileReceiptClaims verify(
            String receipt,
            Long expectedUserId,
            Long expectedProjectId,
            String expectedFileType
    ) {
        if (receipt == null || receipt.isBlank()) {
            throw new IllegalArgumentException("文件回执不能为空");
        }

        try {
            Claims claims = Jwts.parserBuilder()
                    .requireIssuer(issuer)
                    .requireAudience(audience)
                    .setSigningKey(getSigningKey())
                    .build()
                    .parseClaimsJws(receipt)
                    .getBody();
            FileReceiptClaims result = toFileReceiptClaims(claims);

            if (!expectedUserId.equals(result.userId())) {
                throw new IllegalArgumentException("文件回执不属于当前用户");
            }
            if (!expectedProjectId.equals(result.projectId())) {
                throw new IllegalArgumentException("文件回执不属于当前项目");
            }
            if (!expectedFileType.equals(result.fileType())) {
                throw new IllegalArgumentException("文件回执类型不匹配");
            }
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (JwtException | ReceiptTimeException e) {
            throw new IllegalArgumentException("文件回执无效或已过期", e);
        }
    }

    private FileReceiptClaims toFileReceiptClaims(Claims claims) {
        String uploadId = requireText(claims, "uploadId");
        Long userId = parseLong(claims, "userId");
        Long projectId = parseLong(claims, "projectId");
        String fileType = requireText(claims, "fileType");
        String filePath = requireText(claims, "filePath");
        String fileHash = requireText(claims, "fileHash");
        Long size = parseLong(claims, "size");
        String originalFileName = requireText(claims, "originalFileName");
        Instant issuedAt = parseInstant(claims, "issuedAt");
        Instant expiresAt = parseInstant(claims, "expiresAt");

        if (!uploadId.matches("^upload_[A-Za-z0-9_]+$")
                || !filePath.startsWith("/uploads/")
                || filePath.contains("..")
                || !fileHash.matches("^[a-fA-F0-9]{64}$")
                || size <= 0
                || expiresAt.isBefore(Instant.now())
                || !expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("文件回执内容无效");
        }

        return new FileReceiptClaims(
                uploadId,
                userId,
                projectId,
                fileType,
                filePath,
                fileHash.toLowerCase(),
                size,
                originalFileName,
                issuedAt,
                expiresAt
        );
    }

    private String requireText(Claims claims, String field) {
        String value = claims.get(field, String.class);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("文件回执缺少字段: " + field);
        }
        return value;
    }

    private Long parseLong(Claims claims, String field) {
        Object value = claims.get(field);
        try {
            return value instanceof Number
                    ? ((Number) value).longValue()
                    : Long.parseLong(String.valueOf(value));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("文件回执字段无效: " + field, e);
        }
    }

    private Instant parseInstant(Claims claims, String field) {
        try {
            return Instant.parse(requireText(claims, field));
        } catch (RuntimeException e) {
            throw new ReceiptTimeException(e);
        }
    }

    private Key getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private static class ReceiptTimeException extends RuntimeException {
        private ReceiptTimeException(Throwable cause) {
            super(cause);
        }
    }
}
