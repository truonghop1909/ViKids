package com.vikids.social.auth.security;

import com.vikids.social.config.ViKidsProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Component
public class JwtTokenProvider {

    public record GeneratedToken(
            String token,
            String jti,
            Instant issuedAt,
            Instant expiresAt,
            long expiresInSeconds
    ) {}

    public record ParsedToken(
            UUID userId,
            String jti,
            String username,
            String roleCode,
            Instant issuedAt,
            Instant expiresAt
    ) {}

    private final SecretKey signingKey;
    private final long expirationSeconds;

    public JwtTokenProvider(ViKidsProperties properties) {
        byte[] secretBytes = properties.jwt().secret().getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET phải có độ dài tối thiểu 32 bytes cho thuật toán HS256");
        }
        this.signingKey = Keys.hmacShaKeyFor(secretBytes);
        this.expirationSeconds = properties.jwt().expirationSeconds();
    }

    public GeneratedToken generateToken(UUID userId, String username, String roleCode) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(expirationSeconds);
        String jti = UUID.randomUUID().toString();

        String jwt = Jwts.builder()
                .id(jti)
                .subject(userId.toString())
                .claim("username", username)
                .claim("role", roleCode)
                .claim("iatMs", now.toEpochMilli())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        return new GeneratedToken(jwt, jti, now, expiresAt, expirationSeconds);
    }

    public ParsedToken parseAndValidate(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            UUID userId = UUID.fromString(claims.getSubject());
            String jti = claims.getId();
            String username = claims.get("username", String.class);
            String roleCode = claims.get("role", String.class);
            Long iatMs = claims.get("iatMs", Long.class);
            Instant issuedAt = iatMs != null
                    ? Instant.ofEpochMilli(iatMs)
                    : (claims.getIssuedAt() != null ? claims.getIssuedAt().toInstant() : null);
            Instant expiresAt = claims.getExpiration() != null ? claims.getExpiration().toInstant() : null;

            if (jti == null || issuedAt == null || expiresAt == null) {
                return null;
            }
            return new ParsedToken(userId, jti, username, roleCode, issuedAt, expiresAt);
        } catch (JwtException | IllegalArgumentException ex) {
            return null;
        }
    }
}
