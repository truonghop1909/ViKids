package com.vikids.social.moderation.repository;

import com.vikids.social.moderation.entity.ModerationJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ModerationJobRepository extends JpaRepository<ModerationJobEntity, UUID> {

    boolean existsByRequestId(UUID requestId);

    List<ModerationJobEntity> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, UUID entityId);
}
