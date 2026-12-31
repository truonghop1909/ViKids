package com.vikids.social.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

// Đặt @EnableCaching trên lớp cấu hình riêng để tránh lỗi slice test (@DataJpaTest)
// và gom toàn bộ cache hiệu năng, RBAC, Chống spam 5 lớp trên Spring Cache (Caffeine -> Redis 7 ở Chặng 8, RULE-P01)
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig {

    public static final String CACHE_USER_AUTH_STATE = "userAuthState";
    public static final String CACHE_ROLE_PERMISSIONS = "rolePermissions";
    public static final String CACHE_USER_PROFILES = "userProfiles";
    public static final String CACHE_LOGIN_FAILURES = "loginFailures";
    public static final String CACHE_JWT_BLACKLIST = "jwtBlacklist";
    public static final String CACHE_USER_TOKEN_REVOCATION = "userTokenRevocation";
    public static final String CACHE_RATE_LIMIT = "rateLimitCounters";
    public static final String CACHE_DUPLICATE_CONTENT = "duplicateContent";
    public static final String CACHE_SPAM_STRIKES = "spamStrikes";
    public static final String CACHE_SPAM_COOLDOWNS = "spamCooldowns";
    public static final String CACHE_FALSE_REPORTS = "falseReports";
    public static final String CACHE_POST_VIEW_DEDUP = "postViewDedup";
    public static final String CACHE_POST_DETAILS = "postDetails";
    public static final String CACHE_FRIEND_IDS = "friendIds";
    public static final String CACHE_BLOCKED_USER_IDS = "blockedUserIds";
    public static final String CACHE_GROUP_ROLE_PERMISSIONS = "groupRolePermissions";
    // Chỉ cache ma trận 10 quyền tĩnh của Nhóm chat (conversation_role_permissions);
    // tuyệt đối KHÔNG cache danh sách hội thoại hay nội dung tin nhắn (RULE-S07 / RULE-P01)
    public static final String CACHE_CONVERSATION_ROLE_PERMISSIONS = "conversationRolePermissions";
    // One-time SSE ticket ngắn hạn (TTL 60s) cho GET /api/v1/events/stream?ticket=... (RULE-S04)
    public static final String CACHE_SSE_TICKETS = "sseTickets";

    @Bean
    public CacheManager cacheManager(ViKidsProperties properties) {
        int loginLockoutMinutes = Math.max(5, properties.security().loginLockoutMinutes());
        int duplicateTtlMinutes = Math.max(5, properties.rateLimit().duplicateTtlMinutes());
        long jwtTtlSeconds = Math.max(60L, properties.jwt().expirationSeconds());
        long sseTicketTtlSeconds = properties.sse() != null
                ? Math.max(10L, properties.sse().ticketTtlSeconds())
                : 60L;

        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                buildCache(CACHE_USER_AUTH_STATE, 10_000, Duration.ofMinutes(5)),
                buildCache(CACHE_ROLE_PERMISSIONS, 100, Duration.ofMinutes(30)),
                buildCache(CACHE_USER_PROFILES, 10_000, Duration.ofMinutes(10)),
                buildCache(CACHE_LOGIN_FAILURES, 20_000, Duration.ofMinutes(loginLockoutMinutes)),
                buildCache(CACHE_JWT_BLACKLIST, 50_000, Duration.ofSeconds(jwtTtlSeconds)),
                buildCache(CACHE_USER_TOKEN_REVOCATION, 20_000, Duration.ofSeconds(jwtTtlSeconds)),
                buildCache(CACHE_RATE_LIMIT, 100_000, Duration.ofHours(24)),
                buildCache(CACHE_DUPLICATE_CONTENT, 50_000, Duration.ofMinutes(duplicateTtlMinutes)),
                buildCache(CACHE_SPAM_STRIKES, 20_000, Duration.ofHours(24)),
                buildCache(CACHE_SPAM_COOLDOWNS, 20_000, Duration.ofHours(2)),
                buildCache(CACHE_FALSE_REPORTS, 20_000, Duration.ofHours(24)),
                buildCache(CACHE_POST_VIEW_DEDUP, 50_000, Duration.ofMinutes(15)),
                buildCache(CACHE_POST_DETAILS, 5_000, Duration.ofMinutes(3)),
                buildCache(CACHE_FRIEND_IDS, 10_000, Duration.ofMinutes(5)),
                buildCache(CACHE_BLOCKED_USER_IDS, 10_000, Duration.ofMinutes(5)),
                buildCache(CACHE_GROUP_ROLE_PERMISSIONS, 100, Duration.ofMinutes(30)),
                buildCache(CACHE_CONVERSATION_ROLE_PERMISSIONS, 100, Duration.ofMinutes(30)),
                buildCache(CACHE_SSE_TICKETS, 20_000, Duration.ofSeconds(sseTicketTtlSeconds))
        ));
        return manager;
    }

    private CaffeineCache buildCache(String name, long maxSize, Duration ttl) {
        return new CaffeineCache(
                name,
                Caffeine.newBuilder()
                        .maximumSize(maxSize)
                        .expireAfterWrite(ttl)
                        .recordStats()
                        .build()
        );
    }
}
