package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.ConversationRolePermissionEntity;
import com.vikids.social.chat.entity.ConversationRolePermissionId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ConversationRolePermissionRepository
        extends JpaRepository<ConversationRolePermissionEntity, ConversationRolePermissionId> {

    @Query("""
            SELECT CONCAT(p.id.functionCode, ':', p.id.commandCode)
            FROM ConversationRolePermissionEntity p
            WHERE p.id.roleCode = :roleCode
            """)
    List<String> findPermissionKeysByRoleCode(@Param("roleCode") String roleCode);
}
