package com.vikids.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "vikids")
public record ViKidsProperties(
        Cors cors,
        Ai ai,
        Worker worker,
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

    public record Worker(
            boolean pollingEnabled,
            long pollDelayMs,
            int batchSize,
            int leaseSeconds,
            long leaseRecoveryDelayMs,
            // Số lần retry sau lần chạy đầu tiên (3 mốc backoff 5s -> 15s -> 30s; tổng tối đa 4 lượt chạy trước FAILED_PERMANENTLY)
            int maxAttempts,
            int circuitBreakerFailureThreshold,
            int maxPollBackoffSeconds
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
