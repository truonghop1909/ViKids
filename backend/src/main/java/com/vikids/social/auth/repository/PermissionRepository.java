package com.vikids.social.auth.repository;

import com.vikids.social.auth.entity.PermissionEntity;
import com.vikids.social.auth.entity.PermissionId;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PermissionRepository extends JpaRepository<PermissionEntity, PermissionId> {

    @Query("""
            SELECT CONCAT(p.id.functionCode, ':', p.id.commandCode)
            FROM PermissionEntity p
            WHERE p.id.roleCode = :roleCode
            """)
    List<String> findPermissionKeysByRoleCode(@Param("roleCode") String roleCode);
}
