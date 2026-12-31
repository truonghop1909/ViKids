package com.vikids.social.auth.service;

import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.PermissionRepository;
import com.vikids.social.auth.repository.RoleRepository;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.realtime.SseBroadcaster;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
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
import java.util.Set;
import java.util.UUID;

// Nạp & cache vai trò hiệu lực (đúng 1 vai trò/tài khoản, fail-closed) cùng ma trận permissions từ 3 bảng RBAC (RULE-S01 / RULE-P01)
@Service
public class RbacPermissionService {

    private static final Logger log = LoggerFactory.getLogger(RbacPermissionService.class);

    public record UserAuthSnapshot(
            UUID userId,
            String username,
            String status,
            String roleCode,
            OffsetDateTime createdAt
    ) {}

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final PermissionRepository permissionRepository;
    private final TokenBlacklistService tokenBlacklistService;
    private final CacheManager cacheManager;
    private final ObjectProvider<SseBroadcaster> sseBroadcasterProvider;

    public RbacPermissionService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            UserRoleRepository userRoleRepository,
            PermissionRepository permissionRepository,
            TokenBlacklistService tokenBlacklistService,
            CacheManager cacheManager,
            ObjectProvider<SseBroadcaster> sseBroadcasterProvider
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.userRoleRepository = userRoleRepository;
        this.permissionRepository = permissionRepository;
        this.tokenBlacklistService = tokenBlacklistService;
        this.cacheManager = cacheManager;
        this.sseBroadcasterProvider = sseBroadcasterProvider;
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_USER_AUTH_STATE, key = "#userId", unless = "#result == null")
    public UserAuthSnapshot getUserAuthSnapshot(UUID userId) {
        Optional<UserEntity> userOpt = userRepository.findById(userId);
        if (userOpt.isEmpty()) {
            return null;
        }
        UserEntity user = userOpt.get();
        String effectiveRole = resolveSingleEffectiveRoleInternal(userId);
        return new UserAuthSnapshot(
                user.getId(),
                user.getUsername(),
                user.getStatus(),
                effectiveRole,
                user.getCreatedAt()
        );
    }

    // Ràng buộc 1 tài khoản = đúng 1 vai trò hiệu lực tại 1 thời điểm (fail-closed nếu 0 hoặc >1 bản ghi trong user_roles - RULE-S01)
    @Transactional(readOnly = true)
    public String resolveSingleEffectiveRole(UUID userId) {
        return resolveSingleEffectiveRoleInternal(userId);
    }

    // Chuyển/gán vai trò nguyên tử: thay thế toàn bộ user_roles cũ thành đúng 1 vai trò mới, evict cache & thu hồi JWT cũ sau commit (RULE-S01)
    @Transactional
    public void replaceEffectiveRole(UUID userId, Role role, UUID assignedBy, boolean revokeExistingTokens) {
        if (userId == null || role == null) {
            throw new BadRequestException("Thông tin tài khoản hoặc vai trò không hợp lệ");
        }
        if (!roleRepository.existsById(role.name())) {
            throw new BadRequestException("Vai trò không tồn tại trong hệ thống: " + role.name());
        }
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));

        userRoleRepository.deleteByIdUserId(userId);
        userRoleRepository.flush();
        userRoleRepository.save(new UserRoleEntity(userId, role.name(), assignedBy, OffsetDateTime.now(ZoneOffset.UTC)));

        String username = user.getUsername();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictAuthAndProfileCaches(userId, username);
                    if (revokeExistingTokens) {
                        tokenBlacklistService.revokeAllUserTokensBefore(userId, Instant.now());
                    }
                    // Đóng ngay các kết nối SSE mang vai trò cũ sau khi đổi vai trò để tránh nhận sự kiện chéo vai trò (RULE-S01)
                    disconnectUserSseSessions(userId);
                }
            });
        } else {
            evictAuthAndProfileCaches(userId, username);
            if (revokeExistingTokens) {
                tokenBlacklistService.revokeAllUserTokensBefore(userId, Instant.now());
            }
            disconnectUserSseSessions(userId);
        }
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_ROLE_PERMISSIONS, key = "#roleCode")
    public Set<String> getPermissionsForRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return Set.of();
        }
        return Set.copyOf(permissionRepository.findPermissionKeysByRoleCode(roleCode));
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_USER_AUTH_STATE, key = "#userId")
    public void evictUserAuthState(UUID userId) {
        // Evict ngay khi trạng thái hoặc vai trò người dùng thay đổi (RULE-S01)
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_ROLE_PERMISSIONS, key = "#roleCode")
    public void evictRolePermissions(String roleCode) {
        // Evict ngay khi ma trận permissions của roleCode thay đổi (RULE-S01)
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_ROLE_PERMISSIONS, allEntries = true)
    public void evictAllRolePermissions() {
    }

    private String resolveSingleEffectiveRoleInternal(UUID userId) {
        List<String> roles = userRoleRepository.findRoleCodesByUserId(userId);
        if (roles.size() != 1) {
            if (roles.size() > 1) {
                log.warn("RBAC fail-closed: tài khoản {} có {} vai trò trong user_roles (vi phạm ràng buộc 1 vai trò hiệu lực)",
                        userId, roles.size());
            }
            return null;
        }
        return roles.getFirst();
    }

    private void evictAuthAndProfileCaches(UUID userId, String username) {
        Cache authCache = cacheManager.getCache(CacheConfig.CACHE_USER_AUTH_STATE);
        if (authCache != null && userId != null) {
            authCache.evict(userId);
        }
        if (username != null && !username.isBlank()) {
            Cache profileCache = cacheManager.getCache(CacheConfig.CACHE_USER_PROFILES);
            if (profileCache != null) {
                profileCache.evict(username.toLowerCase(Locale.ROOT));
            }
        }
    }

    private void disconnectUserSseSessions(UUID userId) {
        SseBroadcaster broadcaster = sseBroadcasterProvider.getIfAvailable();
        if (broadcaster != null && userId != null) {
            broadcaster.disconnectUser(userId);
        }
    }
}
