package com.vikids.social.moderation.repository;

import com.vikids.social.moderation.entity.AiAnalysisEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AiAnalysisRepository extends JpaRepository<AiAnalysisEntity, UUID> {

    boolean existsByJobId(UUID jobId);

    Optional<AiAnalysisEntity> findByJobId(UUID jobId);

    List<AiAnalysisEntity> findByEntityTypeAndEntityIdOrderByAnalyzedAtDesc(String entityType, UUID entityId);
}
