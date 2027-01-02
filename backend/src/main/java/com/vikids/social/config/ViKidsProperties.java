package com.vikids.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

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
        Media media,
        Policy policy,
        Sse sse
) {
    @ConstructorBinding
    public ViKidsProperties {
    }

    // Constructor tương thích ngược cho các unit test khởi tạo trực tiếp ViKidsProperties ở Chặng 2–3
    public ViKidsProperties(
            Cors cors,
            Ai ai,
            Worker worker,
            Jwt jwt,
            Security security,
            RateLimit rateLimit,
            ProfanityMask profanityMask,
            Media media
    ) {
        this(
                cors,
                ai,
                worker,
                jwt,
                security,
                rateLimit,
                profanityMask,
                media,
                new Policy(false, 300_000L, 200),
                new Sse(60L, 5, 25_000L, false, 1_800_000L)
        );
    }

    public ViKidsProperties(
            Cors cors,
            Ai ai,
            Worker worker,
            Jwt jwt,
            Security security,
            RateLimit rateLimit,
            ProfanityMask profanityMask,
            Media media,
            Policy policy
    ) {
        this(
                cors,
                ai,
                worker,
                jwt,
                security,
                rateLimit,
                profanityMask,
                media,
                policy,
                new Sse(60L, 5, 25_000L, false, 1_800_000L)
        );
    }

    public record Cors(List<String> allowedOrigins) {}

    public record Ai(
            String baseUrl,
            String token,
            int connectTimeoutMs,
            int readTimeoutMs,
            Mtls mtls
    ) {
        @ConstructorBinding
        public Ai {
            mtls = mtls != null ? mtls : Mtls.disabled();
        }

        // Constructor 4 tham số tương thích ngược cho các unit test cũ không bật mTLS
        public Ai(
                String baseUrl,
                String token,
                int connectTimeoutMs,
                int readTimeoutMs
        ) {
            this(baseUrl, token, connectTimeoutMs, readTimeoutMs, Mtls.disabled());
        }

        public record Mtls(
                boolean enabled,
                String keyStore,
                String keyStorePassword,
                String trustStore,
                String trustStorePassword
        ) {
            public static Mtls disabled() {
                return new Mtls(false, "", "", "", "");
            }
        }
    }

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

    public record Policy(
            boolean priorityRefreshEnabled,
            long priorityRefreshDelayMs,
            int priorityRefreshBatchSize
    ) {}

    public record Sse(
            long ticketTtlSeconds,
            int maxConnectionsPerUser,
            long heartbeatIntervalMs,
            boolean heartbeatEnabled,
            long emitterTimeoutMs
    ) {}
}
