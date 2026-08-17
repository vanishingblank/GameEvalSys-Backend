package com.eval.gameeval.security;

import java.time.Instant;

public record FileReceiptClaims(
        String uploadId,
        Long userId,
        Long projectId,
        String fileType,
        String filePath,
        String fileHash,
        Long size,
        String originalFileName,
        Instant issuedAt,
        Instant expiresAt
) {
}
