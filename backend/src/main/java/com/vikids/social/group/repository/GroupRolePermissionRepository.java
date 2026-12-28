package com.vikids.social.group.repository;

import com.vikids.social.group.entity.GroupRolePermissionEntity;
import com.vikids.social.group.entity.GroupRolePermissionId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface GroupRolePermissionRepository extends JpaRepository<GroupRolePermissionEntity, GroupRolePermissionId> {

    @Query("""
            SELECT CONCAT(p.id.functionCode, ':', p.id.commandCode)
            FROM GroupRolePermissionEntity p
            WHERE p.id.roleCode = :roleCode
            """)
    List<String> findPermissionKeysByRoleCode(@Param("roleCode") String roleCode);
}
