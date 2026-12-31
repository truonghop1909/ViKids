package com.vikids.social.comment.repository;

import com.vikids.social.comment.entity.CommentEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CommentRepository extends JpaRepository<CommentEntity, UUID> {

    // DTO Projection chống N+1: chỉ nạp 4 cột tóm tắt tác giả (id, username, display_name, avatar_url)
    // cùng u.status; tuyệt đối không nạp profiles.interests JSONB, bio hay cover_url (RULE-P01)
    interface CommentSummaryProjection {
        UUID getId();

        UUID getPostId();

        UUID getParentId();

        UUID getAuthorId();

        String getAuthorUsername();

        String getAuthorDisplayName();

        String getAuthorAvatarUrl();

        String getAuthorStatus();

        String getBody();

        int getDepth();

        int getContentRevision();

        int getDecisionVersion();

        String getVisibilityStatus();

        String getReviewStatus();

        String getRiskTier();

        Instant getCreatedAt();

        Instant getUpdatedAt();
    }

    // Khóa hàng bình luận bằng FOR UPDATE để tuần tự hóa ghi đồng thời (PATCH/DELETE) và phối hợp an toàn với Stale Guard Pha 3 (RULE-A03 / RULE-C01);
    // mọi luồng khóa thực thể đích trước tuyệt đối chỉ cập nhật moderation_jobs ở QUEUED/RETRY_WAIT, không chạm dòng PROCESSING
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM CommentEntity c WHERE c.id = :commentId")
    Optional<CommentEntity> findByIdForUpdate(@Param("commentId") UUID commentId);

    Optional<CommentEntity> findByAuthorIdAndCreateKey(UUID authorId, String createKey);

    @Query(
            value = """
                    SELECT c.id AS id,
                           c.post_id AS postId,
                           c.parent_id AS parentId,
                           c.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           c.body AS body,
                           c.depth AS depth,
                           c.content_revision AS contentRevision,
                           c.decision_version AS decisionVersion,
                           c.visibility_status AS visibilityStatus,
                           c.review_status AS reviewStatus,
                           c.risk_tier AS riskTier,
                           c.created_at AS createdAt,
                           c.updated_at AS updatedAt
                    FROM comments c
                    JOIN users u ON u.id = c.author_id
                    LEFT JOIN profiles pr ON pr.user_id = c.author_id
                    WHERE c.id = :commentId
                    """,
            nativeQuery = true
    )
    Optional<CommentSummaryProjection> findProjectionById(@Param("commentId") UUID commentId);

    // Danh sách bình luận công khai cho Guest theo idx_comments_post (post_id, created_at ASC, id ASC) (RULE-P01 / RULE-S02)
    @Query(
            value = """
                    SELECT c.id AS id,
                           c.post_id AS postId,
                           c.parent_id AS parentId,
                           c.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           c.body AS body,
                           c.depth AS depth,
                           c.content_revision AS contentRevision,
                           c.decision_version AS decisionVersion,
                           c.visibility_status AS visibilityStatus,
                           c.review_status AS reviewStatus,
                           c.risk_tier AS riskTier,
                           c.created_at AS createdAt,
                           c.updated_at AS updatedAt
                    FROM comments c
                    JOIN users u ON u.id = c.author_id
                    LEFT JOIN profiles pr ON pr.user_id = c.author_id
                    WHERE c.post_id = :postId
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                    ORDER BY c.created_at ASC, c.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM comments c
                    JOIN users u ON u.id = c.author_id
                    WHERE c.post_id = :postId
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    Page<CommentSummaryProjection> findVisibleCommentsForGuest(@Param("postId") UUID postId, Pageable pageable);

    // Danh sách bình luận công khai cho USER: loại trừ tác giả bị chặn 2 chiều BLOCKED (RULE-S01 / RULE-S02)
    @Query(
            value = """
                    SELECT c.id AS id,
                           c.post_id AS postId,
                           c.parent_id AS parentId,
                           c.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           c.body AS body,
                           c.depth AS depth,
                           c.content_revision AS contentRevision,
                           c.decision_version AS decisionVersion,
                           c.visibility_status AS visibilityStatus,
                           c.review_status AS reviewStatus,
                           c.risk_tier AS riskTier,
                           c.created_at AS createdAt,
                           c.updated_at AS updatedAt
                    FROM comments c
                    JOIN users u ON u.id = c.author_id
                    LEFT JOIN profiles pr ON pr.user_id = c.author_id
                    WHERE c.post_id = :postId
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(c.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(c.author_id, :viewerId)
                          )
                    ORDER BY c.created_at ASC, c.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM comments c
                    JOIN users u ON u.id = c.author_id
                    WHERE c.post_id = :postId
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(c.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(c.author_id, :viewerId)
                          )
                    """,
            nativeQuery = true
    )
    Page<CommentSummaryProjection> findVisibleCommentsForUser(
            @Param("postId") UUID postId,
            @Param("viewerId") UUID viewerId,
            Pageable pageable
    );

    // Kiểm tra đơn kháng nghị chặn gửi mới theo ràng buộc uq_appeals_entity_decision (OPEN hoặc trùng content_revision + appealed_decision_version)
    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM appeals a
                        WHERE a.entity_type = 'COMMENT'
                          AND a.entity_id = :commentId
                          AND (
                              a.status = 'OPEN'
                              OR (
                                  a.content_revision = :contentRevision
                                  AND a.appealed_decision_version = :decisionVersion
                              )
                          )
                    )
                    """,
            nativeQuery = true
    )
    boolean hasBlockingAppeal(
            @Param("commentId") UUID commentId,
            @Param("contentRevision") int contentRevision,
            @Param("decisionVersion") int decisionVersion
    );

    // Projection tối giản phục vụ ContextBuilderService (giữ nguyên body gốc, không JOIN profiles/JSONB - RULE-P01 / RULE-A06)
    interface CommentContextProjection {
        UUID getId();

        UUID getAuthorId();

        UUID getParentId();

        String getBody();

        String getVisibilityStatus();

        Instant getCreatedAt();
    }

    @Query(
            value = """
                    SELECT c.id AS id,
                           c.author_id AS authorId,
                           c.parent_id AS parentId,
                           c.body AS body,
                           c.visibility_status AS visibilityStatus,
                           c.created_at AS createdAt
                    FROM comments c
                    WHERE c.id = :commentId
                    """,
            nativeQuery = true
    )
    Optional<CommentContextProjection> findContextById(@Param("commentId") UUID commentId);

    // Tận dụng chỉ mục idx_comments_post (post_id, created_at ASC, id ASC) quét ngược lấy tối đa N bình luận gần nhất trước/bằng mục tiêu
    @Query(
            value = """
                    SELECT c.id AS id,
                           c.author_id AS authorId,
                           c.parent_id AS parentId,
                           c.body AS body,
                           c.visibility_status AS visibilityStatus,
                           c.created_at AS createdAt
                    FROM comments c
                    WHERE c.post_id = :postId
                      AND c.id <> :targetCommentId
                      AND c.visibility_status <> 'DELETED_BY_AUTHOR'
                      AND c.created_at <= :targetCreatedAt
                    ORDER BY c.created_at DESC, c.id DESC
                    LIMIT :limit
                    """,
            nativeQuery = true
    )
    List<CommentContextProjection> findRecentContextComments(
            @Param("postId") UUID postId,
            @Param("targetCommentId") UUID targetCommentId,
            @Param("targetCreatedAt") OffsetDateTime targetCreatedAt,
            @Param("limit") int limit
    );

    // Kiểm tra bình luận bị Chủ nhóm ẩn theo nội quy nhóm ở decision_version hiện tại (docs/02 Mục 4.4)
    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM audit_logs al
                        WHERE al.entity_type = 'COMMENT'
                          AND al.entity_id = :commentId
                          AND al.decision_version = :decisionVersion
                          AND al.event_type = 'GROUP_OWNER_COMMENT_HIDDEN'
                    )
                    """,
            nativeQuery = true
    )
    boolean isHiddenByGroupOwner(
            @Param("commentId") UUID commentId,
            @Param("decisionVersion") int decisionVersion
    );
}
