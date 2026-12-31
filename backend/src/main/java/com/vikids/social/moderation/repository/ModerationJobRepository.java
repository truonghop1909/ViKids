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
                j.lastError = NULL,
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
                j.lastError = NULL,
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

    // Pha 1 (Short TX - Claim): chọn và khóa lô job sẵn sàng bằng FOR UPDATE SKIP LOCKED để chạy song song an toàn (RULE-D04)
    @Query(
            value = """
                    SELECT *
                    FROM moderation_jobs
                    WHERE status = 'QUEUED'
                       OR (status = 'RETRY_WAIT' AND (next_retry_at IS NULL OR next_retry_at <= :now))
                    ORDER BY created_at ASC
                    LIMIT :batchSize
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    List<ModerationJobEntity> claimNextBatchForUpdateSkipLocked(
            @Param("batchSize") int batchSize,
            @Param("now") OffsetDateTime now
    );

    // Thu hồi các job PROCESSING bị kẹt quá lease_until (tận dụng partial index idx_jobs_processing_lease - RULE-D04)
    @Query(
            value = """
                    SELECT *
                    FROM moderation_jobs
                    WHERE status = 'PROCESSING'
                      AND lease_until IS NOT NULL
                      AND lease_until < :now
                    ORDER BY lease_until ASC
                    LIMIT :batchSize
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    List<ModerationJobEntity> findExpiredProcessingJobsForUpdateSkipLocked(
            @Param("batchSize") int batchSize,
            @Param("now") OffsetDateTime now
    );

    // Pha 3 (Short TX - Persist): khóa hàng và xác nhận job vẫn đang PROCESSING đúng claim_token trước khi chốt kết quả
    @Query(
            value = """
                    SELECT *
                    FROM moderation_jobs
                    WHERE id = :id
                      AND status = 'PROCESSING'
                      AND claim_token = :claimToken
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<ModerationJobEntity> findProcessingByIdAndClaimTokenForUpdate(
            @Param("id") UUID id,
            @Param("claimToken") UUID claimToken
    );

    boolean existsByIdAndStatusAndClaimToken(UUID id, String status, UUID claimToken);
}
