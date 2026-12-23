package com.eval.gameeval.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FileReceiptVerifierTest {
    private static final String SECRET = "receipt-test-secret-with-at-least-32-characters";
    private static final String OTHER_SECRET = "forged-test-secret-with-at-least-32-characters";
    private static final String ISSUER = "upload-bff";
    private static final String AUDIENCE = "game-evaluate-backend";

    private final FileReceiptVerifier verifier = new FileReceiptVerifier(SECRET, ISSUER, AUDIENCE);

    @Test
    void verifiesSignedFileMetadata() {
        String receipt = createReceipt(SECRET, Instant.now().plusSeconds(300));

        FileReceiptClaims claims = verifier.verify(receipt, 42L, 7L, "project");

        assertEquals("upload_20260714_test", claims.uploadId());
        assertEquals("/uploads/2026/07/14/game.zip", claims.filePath());
        assertEquals(4L, claims.size());
    }

    @Test
    void rejectsForgedAndExpiredReceipts() {
        String forged = createReceipt(OTHER_SECRET, Instant.now().plusSeconds(300));
        String expired = createReceipt(SECRET, Instant.now().minusSeconds(1));

        assertThrows(IllegalArgumentException.class,
                () -> verifier.verify(forged, 42L, 7L, "project"));
        assertThrows(IllegalArgumentException.class,
                () -> verifier.verify(expired, 42L, 7L, "project"));
    }

    @Test
    void rejectsAnotherUserProjectOrFileType() {
        String receipt = createReceipt(SECRET, Instant.now().plusSeconds(300));

        assertThrows(IllegalArgumentException.class,
                () -> verifier.verify(receipt, 43L, 7L, "project"));
        assertThrows(IllegalArgumentException.class,
                () -> verifier.verify(receipt, 42L, 8L, "project"));
        assertThrows(IllegalArgumentException.class,
                () -> verifier.verify(receipt, 42L, 7L, "ppt"));
    }

    private String createReceipt(String secret, Instant expiration) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> claims = new HashMap<>();
        claims.put("uploadId", "upload_20260714_test");
        claims.put("userId", "42");
        claims.put("projectId", "7");
        claims.put("fileType", "project");
        claims.put("filePath", "/uploads/2026/07/14/game.zip");
        claims.put("fileHash", "a".repeat(64));
        claims.put("size", 4L);
        claims.put("originalFileName", "game.zip");
        claims.put("issuedAt", now.toString());
        claims.put("expiresAt", expiration.toString());

        return Jwts.builder()
                .setClaims(claims)
                .setIssuer(ISSUER)
                .setAudience(AUDIENCE)
                .setIssuedAt(Date.from(now))
                .setExpiration(Date.from(expiration))
                .signWith(
                        Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)),
                        SignatureAlgorithm.HS256
                )
                .compact();
    }
}
