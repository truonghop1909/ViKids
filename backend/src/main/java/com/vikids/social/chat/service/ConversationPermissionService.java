package com.vikids.social.chat.service;

import com.vikids.social.chat.repository.ConversationRolePermissionRepository;
import com.vikids.social.config.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

// Tách bean riêng cho @Cacheable/@CacheEvict đi qua Spring AOP proxy (tránh self-invocation),
// nạp & cache ma trận 10 quyền phân quyền Lớp 3 Nhóm chat (conversation_role_permissions) trên Spring Cache (RULE-S01 / RULE-P01)
@Service
public class ConversationPermissionService {

    private final ConversationRolePermissionRepository conversationRolePermissionRepository;

    public ConversationPermissionService(
            ConversationRolePermissionRepository conversationRolePermissionRepository
    ) {
        this.conversationRolePermissionRepository = conversationRolePermissionRepository;
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_CONVERSATION_ROLE_PERMISSIONS, key = "#roleCode")
    public Set<String> getPermissionsForRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return Set.of();
        }
        return Set.copyOf(conversationRolePermissionRepository.findPermissionKeysByRoleCode(roleCode));
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_CONVERSATION_ROLE_PERMISSIONS, allEntries = true)
    public void evictAllConversationRolePermissions() {
    }
}
