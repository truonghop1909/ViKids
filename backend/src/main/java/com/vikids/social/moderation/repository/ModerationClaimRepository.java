package com.vikids.social.moderation.repository;

import com.vikids.social.moderation.entity.ModerationClaimEntity;
import com.vikids.social.moderation.entity.ModerationClaimId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface ModerationClaimRepository extends JpaRepository<ModerationClaimEntity, ModerationClaimId> {

    @Modifying
    @Query("DELETE FROM ModerationClaimEntity c WHERE c.id.entityType = :entityType AND c.id.entityId = :entityId")
    int deleteByEntityTypeAndEntityId(@Param("entityType") String entityType, @Param("entityId") UUID entityId);
}
