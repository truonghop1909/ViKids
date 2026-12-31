package com.vikids.social.realtime;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.auth.service.RbacPermissionService.UserAuthSnapshot;
import com.vikids.social.auth.service.TokenBlacklistService;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.UnauthorizedException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.realtime.SseDtos.SseAuthenticatedPrincipal;
import com.vikids.social.realtime.SseDtos.SseTicketResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentMap;

// Cấp và tiêu thụ nguyên tử One-time SSE Ticket trên Spring Cache (Caffeine -> Redis 7 ở Chặng 8)
// để tuyệt đối không đặt JWT dài hạn trên URL query (RULE-S04) và fail-closed 401 khi dùng trùng/hết hạn/SUSPENDED (RULE-S01)
@Service
public class SseTicketService {

    private static final String INVALID_TICKET_MESSAGE = "Mã phiên kết nối SSE không hợp lệ hoặc đã hết hạn";
    private static final String AUTH_READ_PERMISSION = "AUTH:READ";

    record StoredSseTicket(
            UUID userId,
            String username,
            String roleCode,
            String sourceTokenJti,
            Instant issuedAt,
            Instant expiresAt
    ) {}

    private final CacheManager cacheManager;
    private final RbacPermissionService rbacPermissionService;
    private final TokenBlacklistService tokenBlacklistService;
    private final ViKidsProperties properties;
    private final Clock clock;

    @Autowired
    public SseTicketService(
            CacheManager cacheManager,
            RbacPermissionService rbacPermissionService,
            TokenBlacklistService tokenBlacklistService,
            ViKidsProperties properties
    ) {
        this(cacheManager, rbacPermissionService, tokenBlacklistService, properties, Clock.systemUTC());
    }

    SseTicketService(
            CacheManager cacheManager,
            RbacPermissionService rbacPermissionService,
            TokenBlacklistService tokenBlacklistService,
            ViKidsProperties properties,
            Clock clock
    ) {
        this.cacheManager = cacheManager;
        this.rbacPermissionService = rbacPermissionService;
        this.tokenBlacklistService = tokenBlacklistService;
        this.properties = properties;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public SseTicketResponse issueTicket(AuthenticatedUser currentUser) {
        if (currentUser == null
                || currentUser.userId() == null
                || currentUser.jti() == null
                || currentUser.jti().isBlank()) {
            throw new UnauthorizedException("Bạn cần đăng nhập để mở kênh cập nhật thời gian thực");
        }

        UserAuthSnapshot snapshot = rbacPermissionService.getUserAuthSnapshot(currentUser.userId());
        if (snapshot == null
                || !UserStatus.ACTIVE.name().equals(snapshot.status())
                || !isValidRoleCode(snapshot.roleCode())) {
            throw new UnauthorizedException("Phiên đăng nhập không còn hợp lệ");
        }
        if (currentUser.roleCode() != null && !currentUser.roleCode().equals(snapshot.roleCode())) {
            throw new UnauthorizedException("Vai trò tài khoản đã thay đổi. Vui lòng đăng nhập lại.");
        }
        Set<String> permissions = rbacPermissionService.getPermissionsForRole(snapshot.roleCode());
        if (!permissions.contains(AUTH_READ_PERMISSION)) {
            throw new UnauthorizedException("Tài khoản không có quyền mở kênh cập nhật thời gian thực");
        }

        Cache ticketCache = requireTicketCache();
        long ttlSeconds = resolveTicketTtlSeconds();
        String ticket = UUID.randomUUID().toString();
        Instant issuedAt = clock.instant();
        StoredSseTicket stored = new StoredSseTicket(
                snapshot.userId(),
                snapshot.username(),
                snapshot.roleCode(),
                currentUser.jti(),
                issuedAt,
                issuedAt.plusSeconds(ttlSeconds)
        );
        ticketCache.put(ticket, stored);
        return new SseTicketResponse(ticket, ttlSeconds);
    }

    public SseAuthenticatedPrincipal consumeTicket(String rawTicket) {
        if (rawTicket == null || rawTicket.isBlank()) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }
        String normalizedTicket = rawTicket.trim();
        if (!isValidUuid(normalizedTicket)) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }

        Cache ticketCache = requireTicketCache();
        // Tiêu thụ đúng 1 lần nguyên tử trên native cache map (chống dùng trùng đồng thời — RULE-S04)
        StoredSseTicket stored = removeTicketAtomically(ticketCache, normalizedTicket);
        Instant now = clock.instant();
        if (stored == null
                || stored.userId() == null
                || stored.sourceTokenJti() == null
                || stored.sourceTokenJti().isBlank()
                || stored.issuedAt() == null
                || stored.expiresAt() == null
                || !stored.expiresAt().isAfter(now)) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }

        // Fail-closed 401 nếu JWT nguồn đã bị logout hoặc user vừa đổi mật khẩu / đổi vai trò (RULE-S04)
        if (tokenBlacklistService.isTokenBlacklisted(stored.sourceTokenJti())
                || tokenBlacklistService.isUserTokenRevoked(stored.userId(), stored.issuedAt())) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }

        // Tái xác thực trạng thái sống từ RbacPermissionService: bắt buộc ACTIVE, đúng 1 vai trò khớp ticket và còn AUTH:READ
        UserAuthSnapshot snapshot = rbacPermissionService.getUserAuthSnapshot(stored.userId());
        if (snapshot == null
                || !UserStatus.ACTIVE.name().equals(snapshot.status())
                || !isValidRoleCode(snapshot.roleCode())
                || !snapshot.roleCode().equals(stored.roleCode())) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }

        Set<String> permissions = rbacPermissionService.getPermissionsForRole(snapshot.roleCode());
        if (!permissions.contains(AUTH_READ_PERMISSION)) {
            throw new UnauthorizedException(INVALID_TICKET_MESSAGE);
        }

        return new SseAuthenticatedPrincipal(snapshot.userId(), snapshot.username(), snapshot.roleCode());
    }

    @SuppressWarnings("unchecked")
    private StoredSseTicket removeTicketAtomically(Cache ticketCache, String ticket) {
        Object nativeCache = ticketCache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            Object removed = ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache)
                    .asMap()
                    .remove(ticket);
            return extractStoredTicket(removed);
        }
        if (nativeCache instanceof ConcurrentMap<?, ?> map) {
            Object removed = ((ConcurrentMap<Object, Object>) map).remove(ticket);
            return extractStoredTicket(removed);
        }
        return removeTicketUnsupportedBackend(ticketCache, ticket, nativeCache);
    }

    // TODO(P8): Khi chuyển Spring Cache sang Redis 7 ở Chặng 8 (RedisCache), bắt buộc thay nhánh này bằng
    // thao tác nguyên tử Redis GETDEL (hoặc Lua script GET + DEL) để triệt tiêu TOCTOU đa nút/đa luồng;
    // tuyệt đối không rơi âm thầm xuống cache.get(...) + cache.evict(...) không nguyên tử.
    private StoredSseTicket removeTicketUnsupportedBackend(Cache ticketCache, String ticket, Object nativeCache) {
        throw new IllegalStateException(
                "Cache backend cho " + ticketCache.getName()
                        + " (" + (nativeCache != null ? nativeCache.getClass().getName() : "null")
                        + ") chưa hỗ trợ tiêu thụ one-time SSE ticket nguyên tử. "
                        + "TODO(P8): Bổ sung Redis GETDEL hoặc Lua script nguyên tử trước khi dùng RedisCache."
        );
    }

    private static StoredSseTicket extractStoredTicket(Object removed) {
        return removed instanceof StoredSseTicket stored ? stored : null;
    }

    private Cache requireTicketCache() {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_SSE_TICKETS);
        if (cache == null) {
            throw new IllegalStateException("Cache " + CacheConfig.CACHE_SSE_TICKETS + " chưa được khởi tạo");
        }
        return cache;
    }

    private long resolveTicketTtlSeconds() {
        if (properties.sse() == null) {
            return 60L;
        }
        return Math.max(10L, properties.sse().ticketTtlSeconds());
    }

    private static boolean isValidUuid(String candidate) {
        if (candidate.length() > 64) {
            return false;
        }
        try {
            UUID.fromString(candidate);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isValidRoleCode(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return false;
        }
        try {
            Role.valueOf(roleCode);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
