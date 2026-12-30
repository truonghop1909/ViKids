package com.vikids.social.moderation.repository;

import com.vikids.social.moderation.entity.ModerationJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModerationJobRepository extends JpaRepository<ModerationJobEntity, UUID> {

    boolean existsByRequestId(UUID requestId);

    List<ModerationJobEntity> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, UUID entityId);

    // Khớp điều kiện partial unique index uq_jobs_active_revision để bảo vệ idempotent khi enqueue
    @Query("""
            SELECT j
            FROM ModerationJobEntity j
            WHERE j.entityType = :entityType
              AND j.entityId = :entityId
              AND j.contentRevision = :contentRevision
              AND j.status IN ('QUEUED', 'PROCESSING', 'RETRY_WAIT')
            """)
    Optional<ModerationJobEntity> findActiveJobForRevision(
            @Param("entityType") String entityType,
            @Param("entityId") UUID entityId,
            @Param("contentRevision") int contentRevision
    );

    // Chuyển các job revision cũ còn QUEUED/RETRY_WAIT sang SUCCEEDED/STALE_IGNORED khi có revision mới (RULE-A03);
    // dọn phòng vệ claimToken/leaseUntil từ RETRY_WAIT và tuyệt đối không chạm status = PROCESSING để Stale Guard (P3-04) xử lý
    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("""
            UPDATE ModerationJobEntity j
            SET j.status = 'SUCCEEDED',
                j.outcome = 'STALE_IGNORED',
                j.claimToken = NULL,
                j.leaseUntil = NULL,
                j.nextRetryAt = NULL,
                j.updatedAt = :now
            WHERE j.entityType = :entityType
              AND j.entityId = :entityId
              AND j.contentRevision < :newRevision
              AND j.status IN ('QUEUED', 'RETRY_WAIT')
            """)
    int supersedePendingJobsForOlderRevisions(
            @Param("entityType") String entityType,
            @Param("entityId") UUID entityId,
            @Param("newRevision") int newRevision,
            @Param("now") OffsetDateTime now
    );

    // Chuyển các job còn QUEUED/RETRY_WAIT của thực thể đã bị xóa mềm/ẩn (contentRevision <= currentRevision)
    // sang SUCCEEDED/STALE_IGNORED để Worker không tốn lượt gọi AI; tuyệt đối không chạm status = PROCESSING (RULE-A03)
    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("""
            UPDATE ModerationJobEntity j
            SET j.status = 'SUCCEEDED',
                j.outcome = 'STALE_IGNORED',
                j.claimToken = NULL,
                j.leaseUntil = NULL,
                j.nextRetryAt = NULL,
                j.updatedAt = :now
            WHERE j.entityType = :entityType
              AND j.entityId = :entityId
              AND j.contentRevision <= :currentRevision
              AND j.status IN ('QUEUED', 'RETRY_WAIT')
            """)
    int supersedePendingJobsUpToRevision(
            @Param("entityType") String entityType,
            @Param("entityId") UUID entityId,
            @Param("currentRevision") int currentRevision,
            @Param("now") OffsetDateTime now
    );
}
