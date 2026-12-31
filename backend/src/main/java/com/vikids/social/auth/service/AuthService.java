package com.vikids.social.auth.service;

import com.vikids.social.auth.dto.AuthDtos;
import com.vikids.social.auth.dto.AuthDtos.AuthResponse;
import com.vikids.social.auth.dto.AuthDtos.AuthUserSummary;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.dto.AuthDtos.ChangePasswordRequest;
import com.vikids.social.auth.dto.AuthDtos.LoginRequest;
import com.vikids.social.auth.dto.AuthDtos.MeResponse;
import com.vikids.social.auth.dto.AuthDtos.RegisterRequest;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.security.JwtTokenProvider;
import com.vikids.social.auth.security.JwtTokenProvider.GeneratedToken;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.TooManyRequestsException;
import com.vikids.social.common.exception.UnauthorizedException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.realtime.SseBroadcaster;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    // Thông báo lỗi chung chống User Enumeration (RULE-S04)
    private static final String INVALID_CREDENTIALS_MESSAGE = "Tên đăng nhập hoặc mật khẩu không chính xác";

    private record LoginAttemptState(int failedAttempts, long lockedUntilEpochSeconds) {}

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final UserRoleRepository userRoleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final TokenBlacklistService tokenBlacklistService;
    private final RbacPermissionService rbacPermissionService;
    private final CacheManager cacheManager;
    private final ViKidsProperties properties;
    private final ObjectProvider<SseBroadcaster> sseBroadcasterProvider;

    public AuthService(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            UserRoleRepository userRoleRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            TokenBlacklistService tokenBlacklistService,
            RbacPermissionService rbacPermissionService,
            CacheManager cacheManager,
            ViKidsProperties properties,
            ObjectProvider<SseBroadcaster> sseBroadcasterProvider
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.userRoleRepository = userRoleRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.tokenBlacklistService = tokenBlacklistService;
        this.rbacPermissionService = rbacPermissionService;
        this.cacheManager = cacheManager;
        this.properties = properties;
        this.sseBroadcasterProvider = sseBroadcasterProvider;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String username = request.username().trim();
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        String displayName = request.displayName().trim();

        if (AuthDtos.isReservedUsername(username)) {
            throw new BadRequestException("Tên đăng nhập thuộc đường dẫn hệ thống và không thể sử dụng");
        }
        if (ProfilePresets.containsForbiddenTerms(displayName)) {
            throw new BadRequestException("Tên hiển thị chứa từ ngữ không phù hợp");
        }
        if (userRepository.existsByUsernameIgnoreCase(username)) {
            throw new ConflictException("Tên đăng nhập đã được sử dụng");
        }
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new ConflictException("Email đã được sử dụng");
        }

        // Đăng ký gọn nhẹ: tạo đồng thời users + profiles + user_roles('USER') trong cùng 1 transaction
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity(
                userId,
                username,
                email,
                passwordEncoder.encode(request.password()),
                now
        );
        userRepository.save(user);

        ProfileEntity profile = new ProfileEntity(user, displayName, now);
        profileRepository.save(profile);

        UserRoleEntity userRole = new UserRoleEntity(userId, Role.USER.name(), null, now);
        userRoleRepository.save(userRole);

        GeneratedToken generated = jwtTokenProvider.generateToken(userId, user.getUsername(), Role.USER.name());
        return new AuthResponse(
                generated.token(),
                "Bearer",
                generated.expiresInSeconds(),
                new AuthUserSummary(
                        user.getId(),
                        user.getUsername(),
                        user.getEmail(),
                        profile.getDisplayName(),
                        profile.getAvatarUrl(),
                        Role.USER.name(),
                        user.getStatus()
                )
        );
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request, String clientIp) {
        String identifier = request.usernameOrEmail().trim();
        String lockoutKey = buildLockoutKey(identifier, clientIp);

        checkLoginLockout(lockoutKey);

        Optional<UserEntity> userOpt = userRepository.findByUsernameOrEmail(identifier);
        if (userOpt.isEmpty() || !passwordEncoder.matches(request.password(), userOpt.get().getPasswordHash())) {
            recordLoginFailure(lockoutKey);
            throw new UnauthorizedException(INVALID_CREDENTIALS_MESSAGE);
        }

        UserEntity user = userOpt.get();
        if (!UserStatus.ACTIVE.name().equals(user.getStatus())) {
            throw new UnauthorizedException("Tài khoản của bạn hiện đang bị tạm khóa");
        }

        String effectiveRole = rbacPermissionService.resolveSingleEffectiveRole(user.getId());
        if (effectiveRole == null) {
            throw new UnauthorizedException("Tài khoản chưa được cấp đúng một vai trò hợp lệ");
        }

        clearLoginFailures(lockoutKey);

        ProfileEntity profile = profileRepository.findById(user.getId()).orElse(null);
        GeneratedToken generated = jwtTokenProvider.generateToken(user.getId(), user.getUsername(), effectiveRole);

        return new AuthResponse(
                generated.token(),
                "Bearer",
                generated.expiresInSeconds(),
                new AuthUserSummary(
                        user.getId(),
                        user.getUsername(),
                        user.getEmail(),
                        profile != null ? profile.getDisplayName() : null,
                        profile != null ? profile.getAvatarUrl() : null,
                        effectiveRole,
                        user.getStatus()
                )
        );
    }

    @Transactional
    public void logout(AuthenticatedUser currentUser) {
        tokenBlacklistService.blacklistToken(currentUser.jti(), currentUser.tokenExpiresAt());
        // Hook mở rộng ở P5-08 (Chặng 5): nếu là MODERATOR thì cập nhật moderator_duty_sessions.is_on_duty = false
        // và nhả toàn bộ moderation_claims đang giữ trong cùng @Transactional
    }

    @Transactional
    public void changePassword(AuthenticatedUser currentUser, ChangePasswordRequest request) {
        UserEntity user = userRepository.findById(currentUser.userId())
                .orElseThrow(() -> new UnauthorizedException("Phiên đăng nhập không hợp lệ"));

        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new BadRequestException("Mật khẩu hiện tại không chính xác");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw new BadRequestException("Mật khẩu mới phải khác mật khẩu hiện tại");
        }

        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);

        // Thu hồi ngay JWT hiện tại và mọi token phát hành trước thời điểm đổi mật khẩu (RULE-S04)
        tokenBlacklistService.blacklistToken(currentUser.jti(), currentUser.tokenExpiresAt());
        tokenBlacklistService.revokeAllUserTokensBefore(currentUser.userId(), Instant.now());
        rbacPermissionService.evictUserAuthState(currentUser.userId());

        // Cắt ngay toàn bộ kết nối SSE đang mở trên các thiết bị cũ sau khi commit đổi mật khẩu (RULE-S04)
        UUID userId = currentUser.userId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    disconnectUserSseSessions(userId);
                }
            });
        } else {
            disconnectUserSseSessions(userId);
        }
    }

    @Transactional(readOnly = true)
    public MeResponse getMe(AuthenticatedUser currentUser) {
        UserEntity user = userRepository.findById(currentUser.userId())
                .orElseThrow(() -> new UnauthorizedException("Phiên đăng nhập không hợp lệ"));
        ProfileEntity profile = profileRepository.findById(user.getId()).orElse(null);

        boolean isSocialUser = Role.USER.name().equals(currentUser.roleCode());
        return new MeResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                profile != null ? profile.getDisplayName() : null,
                isSocialUser && profile != null ? profile.getBio() : null,
                profile != null ? profile.getAvatarUrl() : null,
                isSocialUser && profile != null ? profile.getCoverUrl() : null,
                isSocialUser && profile != null ? profile.getGradeLevel() : null,
                isSocialUser && profile != null ? profile.getGender() : null,
                isSocialUser && profile != null && profile.getInterests() != null
                        ? List.copyOf(profile.getInterests())
                        : List.of(),
                currentUser.roleCode(),
                user.getStatus()
        );
    }

    private String buildLockoutKey(String identifier, String clientIp) {
        String safeIp = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        return identifier.toLowerCase(Locale.ROOT) + "|" + safeIp;
    }

    private void checkLoginLockout(String lockoutKey) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_LOGIN_FAILURES);
        if (cache == null) {
            return;
        }
        LoginAttemptState state = cache.get(lockoutKey, LoginAttemptState.class);
        if (state == null) {
            return;
        }
        long nowSeconds = Instant.now().getEpochSecond();
        if (state.lockedUntilEpochSeconds() > nowSeconds) {
            long retryAfter = state.lockedUntilEpochSeconds() - nowSeconds;
            throw new TooManyRequestsException(
                    "Bạn đã đăng nhập sai quá nhiều lần. Vui lòng thử lại sau ít phút.",
                    retryAfter
            );
        }
    }

    @SuppressWarnings("unchecked")
    private void recordLoginFailure(String lockoutKey) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_LOGIN_FAILURES);
        if (cache == null) {
            return;
        }
        int maxAttempts = Math.max(1, properties.security().loginMaxAttempts());
        long lockoutSeconds = Math.max(5, properties.security().loginLockoutMinutes()) * 60L;
        long nowSeconds = Instant.now().getEpochSecond();

        // Cập nhật nguyên tử trên Caffeine và reset bộ đếm khi kỳ khóa cũ đã hết hạn (RULE-S04)
        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache).asMap().compute(lockoutKey, (k, existing) -> {
                LoginAttemptState current = existing instanceof LoginAttemptState s ? s : null;
                return nextLoginAttemptState(current, maxAttempts, lockoutSeconds, nowSeconds);
            });
            return;
        }

        LoginAttemptState current = cache.get(lockoutKey, LoginAttemptState.class);
        cache.put(lockoutKey, nextLoginAttemptState(current, maxAttempts, lockoutSeconds, nowSeconds));
    }

    private LoginAttemptState nextLoginAttemptState(
            LoginAttemptState current,
            int maxAttempts,
            long lockoutSeconds,
            long nowSeconds
    ) {
        if (current == null
                || (current.lockedUntilEpochSeconds() > 0 && current.lockedUntilEpochSeconds() <= nowSeconds)) {
            long lockedUntil = 1 >= maxAttempts ? nowSeconds + lockoutSeconds : 0L;
            return new LoginAttemptState(1, lockedUntil);
        }
        int nextAttempts = current.failedAttempts() + 1;
        long lockedUntil = nextAttempts >= maxAttempts
                ? nowSeconds + lockoutSeconds
                : 0L;
        return new LoginAttemptState(nextAttempts, lockedUntil);
    }

    private void clearLoginFailures(String lockoutKey) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_LOGIN_FAILURES);
        if (cache != null) {
            cache.evict(lockoutKey);
        }
    }

    private void disconnectUserSseSessions(UUID userId) {
        SseBroadcaster broadcaster = sseBroadcasterProvider.getIfAvailable();
        if (broadcaster != null && userId != null) {
            broadcaster.disconnectUser(userId);
        }
    }
}
