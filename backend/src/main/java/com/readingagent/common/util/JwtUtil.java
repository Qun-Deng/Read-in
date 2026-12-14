package com.readingagent.common.util;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JwtUtil {
    private final SecretKey key;
    private final JwtParser parser;
    private final long expirationSeconds;

    public JwtUtil(@Value("${jwt.secret}") String secret,
                   @Value("${jwt.expiration}") long expirationSeconds) {
        if (expirationSeconds <= 0) {
            throw new IllegalArgumentException("JWT expiration must be positive");
        }
        this.key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        this.expirationSeconds = expirationSeconds;
        this.parser = Jwts.parser().verifyWith(key)
                .sig().clear().add(Jwts.SIG.HS256).and().build();
    }

    public String generateToken(Long userId, String username) {
        return issue(userId, username, Instant.now().getEpochSecond(), null);
    }

    public String renew(Claims verified) {
        Long start = verified.get("sessionStart", Long.class);
        long startedAt = start == null ? verified.getIssuedAt().toInstant().getEpochSecond() : start;
        return issue(verified.get("userId", Long.class), verified.get("username", String.class),
                startedAt, verified.getExpiration().toInstant());
    }

    private String issue(Long userId, String username, long startedAt, Instant previousExpiry) {
        if (userId == null || userId <= 0 || username == null || username.isBlank()) {
            throw new IllegalArgumentException("JWT requires a valid user identity");
        }
        Instant now = Instant.now();
        // Active reading may extend a short login, never beyond the original session window.
        long deadline = startedAt + Math.max(8 * 3600L, expirationSeconds);
        long expiry = Math.min(now.getEpochSecond() + expirationSeconds, deadline);
        if (previousExpiry != null && expiry <= previousExpiry.getEpochSecond()) return null;
        return Jwts.builder()
                .claim("sessionStart", startedAt)
                .claim("userId", userId)
                .claim("username", username)
                .issuedAt(Date.from(now))
                .expiration(Date.from(Instant.ofEpochSecond(expiry)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    public Claims parseToken(String token) {
        Claims claims = parser.parseSignedClaims(token).getPayload();
        Long userId = claims.get("userId", Long.class);
        String username = claims.get("username", String.class);
        if (userId == null || userId <= 0 || username == null || username.isBlank()
                || claims.getExpiration() == null || claims.getIssuedAt() == null) {
            throw new MalformedJwtException("JWT is missing required claims");
        }
        return claims;
    }
}
