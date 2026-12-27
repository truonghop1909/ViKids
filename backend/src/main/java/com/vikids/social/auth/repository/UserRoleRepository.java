package com.vikids.social.auth.repository;

import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.entity.UserRoleId;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface UserRoleRepository extends JpaRepository<UserRoleEntity, UserRoleId> {

    @Query("SELECT ur.id.roleCode FROM UserRoleEntity ur WHERE ur.id.userId = :userId ORDER BY ur.assignedAt DESC")
    List<String> findRoleCodesByUserId(@Param("userId") UUID userId);

    void deleteByIdUserId(UUID userId);
}
