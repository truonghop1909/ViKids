package com.vikids.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "vikids")
public record ViKidsProperties(
        Cors cors,
        Ai ai,
        Jwt jwt,
        Security security,
        RateLimit rateLimit,
        ProfanityMask profanityMask,
        Media media
) {
    public record Cors(List<String> allowedOrigins) {}

    public record Ai(
            String baseUrl,
            String token,
            int connectTimeoutMs,
            int readTimeoutMs
    ) {}

    public record Jwt(
            String secret,
            long expirationSeconds
    ) {}

    public record Security(
            int loginMaxAttempts,
            int loginLockoutMinutes
    ) {}

    public record RateLimit(
            boolean enabled,
            int duplicateTtlMinutes,
            int duplicateMaxRepeats
    ) {}

    public record ProfanityMask(
            boolean enabled
    ) {}

    public record Media(
            String storageDir,
            long maxUploadBytes,
            long maxStoredBytes,
            int maxImageDimension,
            long maxImagePixels,
            int orphanRetentionHours,
            String orphanCleanupCron
    ) {}
}
