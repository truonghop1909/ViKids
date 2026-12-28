package com.vikids.social.group.service;

import com.vikids.social.config.CacheConfig;
import com.vikids.social.group.repository.GroupRolePermissionRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

// Nạp & cache ma trận 13 quyền phân quyền Lớp 3 (group_role_permissions) trên Spring Cache (RULE-S01 / RULE-P01)
@Service
public class GroupPermissionService {

    private final GroupRolePermissionRepository groupRolePermissionRepository;

    public GroupPermissionService(GroupRolePermissionRepository groupRolePermissionRepository) {
        this.groupRolePermissionRepository = groupRolePermissionRepository;
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_GROUP_ROLE_PERMISSIONS, key = "#roleCode")
    public Set<String> getPermissionsForRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return Set.of();
        }
        return Set.copyOf(groupRolePermissionRepository.findPermissionKeysByRoleCode(roleCode));
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_GROUP_ROLE_PERMISSIONS, allEntries = true)
    public void evictAllGroupRolePermissions() {
    }
}
