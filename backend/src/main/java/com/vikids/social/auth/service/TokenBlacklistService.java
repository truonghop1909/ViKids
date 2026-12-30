package com.vikids.social.auth.service;

import com.vikids.social.config.CacheConfig;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

// Thu hồi/blacklist JWT trong Spring Cache tới hết hạn khi logout, đổi mật khẩu hoặc đổi vai trò (RULE-S04)
@Service
public class TokenBlacklistService {

    private final CacheManager cacheManager;

    public TokenBlacklistService(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    public void blacklistToken(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_JWT_BLACKLIST);
        if (cache != null) {
            long expEpochMillis = expiresAt != null ? expiresAt.toEpochMilli() : Instant.now().toEpochMilli();
            cache.put(jti, expEpochMillis);
        }
    }

    public boolean isTokenBlacklisted(String jti) {
        if (jti == null || jti.isBlank()) {
            return true;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_JWT_BLACKLIST);
        if (cache == null) {
            return false;
        }
        Long expEpochMillis = cache.get(jti, Long.class);
        if (expEpochMillis == null) {
            return false;
        }
        return Instant.now().toEpochMilli() <= expEpochMillis;
    }

    public void revokeAllUserTokensBefore(UUID userId, Instant cutoff) {
        if (userId == null) {
            return;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_USER_TOKEN_REVOCATION);
        if (cache != null) {
            cache.put(userId.toString(), cutoff.toEpochMilli());
        }
    }

    public boolean isUserTokenRevoked(UUID userId, Instant tokenIssuedAt) {
        if (userId == null || tokenIssuedAt == null) {
            return true;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_USER_TOKEN_REVOCATION);
        if (cache == null) {
            return false;
        }
        Long cutoffMillis = cache.get(userId.toString(), Long.class);
        return cutoffMillis != null && tokenIssuedAt.toEpochMilli() < cutoffMillis;
    }
}
