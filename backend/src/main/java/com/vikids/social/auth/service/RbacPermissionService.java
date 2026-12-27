package com.vikids.social.auth.service;

import com.vikids.social.auth.repository.PermissionRepository;
import com.vikids.social.auth.repository.UserRoleRepository;

import com.vikids.social.config.CacheConfig;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Nạp & cache vai trò hiệu lực cùng ma trận (function_code, command_code) từ 3 bảng RBAC (RULE-S01 / RULE-P01)
@Service
public class RbacPermissionService {

    public record UserAuthSnapshot(
            UUID userId,
            String username,
            String status,
            String roleCode,
            OffsetDateTime createdAt
    ) {}

    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final PermissionRepository permissionRepository;

    public RbacPermissionService(
            UserRepository userRepository,
            UserRoleRepository userRoleRepository,
            PermissionRepository permissionRepository
    ) {
        this.userRepository = userRepository;
        this.userRoleRepository = userRoleRepository;
        this.permissionRepository = permissionRepository;
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_USER_AUTH_STATE, key = "#userId", unless = "#result == null")
    public UserAuthSnapshot getUserAuthSnapshot(UUID userId) {
        Optional<UserEntity> userOpt = userRepository.findById(userId);
        if (userOpt.isEmpty()) {
            return null;
        }
        UserEntity user = userOpt.get();
        List<String> roles = userRoleRepository.findRoleCodesByUserId(userId);
        String effectiveRole = roles.isEmpty() ? null : roles.getFirst();
        return new UserAuthSnapshot(
                user.getId(),
                user.getUsername(),
                user.getStatus(),
                effectiveRole,
                user.getCreatedAt()
        );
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
}
