package com.vikids.social.post;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PostRepository extends JpaRepository<PostEntity, UUID> {

    // DTO Projection chống N+1: chỉ nạp 4 cột tóm tắt tác giả (id, username, display_name, avatar_url)
    // cùng u.status để kiểm tra tài khoản ACTIVE; tuyệt đối không nạp profiles.interests JSONB, bio hay cover_url (RULE-P01)
    interface PostSummaryProjection {
        UUID getId();

        UUID getAuthorId();

        String getAuthorUsername();

        String getAuthorDisplayName();

        String getAuthorAvatarUrl();

        String getAuthorStatus();

        UUID getSharedPostId();

        UUID getGroupId();

        String getGroupName();

        String getGroupPrivacy();

        String getGroupStatus();

        String getBody();

        int getContentRevision();

        int getDecisionVersion();

        String getVisibilityStatus();

        String getReviewStatus();

        String getRiskTier();

        long getViewCount();

        Instant getCreatedAt();

        Instant getUpdatedAt();
    }

    interface EntityCountProjection {
        UUID getEntityId();

        long getCount();
    }

    // Projection tối giản phục vụ ContextBuilderService (không JOIN profiles/JSONB - RULE-P01)
    interface PostContextProjection {
        UUID getId();

        UUID getAuthorId();

        String getBody();

        String getVisibilityStatus();

        Instant getCreatedAt();
    }

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           p.body AS body,
                           p.visibility_status AS visibilityStatus,
                           p.created_at AS createdAt
                    FROM posts p
                    WHERE p.id = :postId
                    """,
            nativeQuery = true
    )
    Optional<PostContextProjection> findContextById(@Param("postId") UUID postId);

    // Khóa hàng bài viết bằng FOR UPDATE để tuần tự hóa ghi đồng thời (PATCH/DELETE) và phối hợp an toàn với Stale Guard Pha 3 (RULE-A03 / RULE-C01);
    // mọi luồng khóa thực thể đích trước tuyệt đối chỉ cập nhật moderation_jobs ở QUEUED/RETRY_WAIT, không chạm dòng PROCESSING
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PostEntity p WHERE p.id = :postId")
    Optional<PostEntity> findByIdForUpdate(@Param("postId") UUID postId);

    Optional<PostEntity> findByAuthorIdAndCreateKey(UUID authorId, String createKey);

    @Modifying
    @Query("UPDATE PostEntity p SET p.viewCount = p.viewCount + 1 WHERE p.id = :postId")
    int incrementViewCount(@Param("postId") UUID postId);

    @Query("SELECT p.viewCount FROM PostEntity p WHERE p.id = :postId")
    Optional<Long> findViewCountById(@Param("postId") UUID postId);

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.id = :postId
                    """,
            nativeQuery = true
    )
    Optional<PostSummaryProjection> findProjectionById(@Param("postId") UUID postId);

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.id IN (:postIds)
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    List<PostSummaryProjection> findProjectionsByIdIn(@Param("postIds") Collection<UUID> postIds);

    // Feed cho Guest: chỉ bài PUBLISHED/PUBLISHED_FLAGGED ngoài nhóm hoặc nhóm PUBLIC đang ACTIVE (RULE-S02)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findGuestFeed(Pageable pageable);

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                      AND p.body ILIKE :pattern
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                      AND p.body ILIKE :pattern
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findGuestFeedByQuery(@Param("pattern") String pattern, Pageable pageable);

    // Feed cho USER (tab=all): gồm bài ngoài nhóm, bài nhóm PUBLIC ACTIVE, và bài nhóm PRIVATE ACTIVE mà viewer là thành viên APPROVED;
    // ẩn 2 chiều BLOCKED theo RULE-S01/RULE-S02
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserFeedAll(@Param("viewerId") UUID viewerId, Pageable pageable);

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserFeedAllByQuery(
            @Param("viewerId") UUID viewerId,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    // Feed cho USER (tab=friends): nhận tập friendIds đã cache ở tầng Service (đã loại trừ blockedUserIds)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.author_id IN (:authorIds)
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.author_id IN (:authorIds)
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserFeedByAuthors(
            @Param("viewerId") UUID viewerId,
            @Param("authorIds") Collection<UUID> authorIds,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.author_id IN (:authorIds)
                      AND p.body ILIKE :pattern
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.author_id IN (:authorIds)
                      AND p.body ILIKE :pattern
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserFeedByAuthorsAndQuery(
            @Param("viewerId") UUID viewerId,
            @Param("authorIds") Collection<UUID> authorIds,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    // Bài viết trang cá nhân của chính tác giả (dùng idx_posts_author_created): gồm cả bài HELD_FOR_REVIEW/HIDDEN của mình (trừ DELETED_BY_AUTHOR),
    // ẩn nhóm không ACTIVE và chỉ trả bài nhóm PRIVATE khi tác giả vẫn là thành viên APPROVED (RULE-S01/RULE-S02)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status <> 'DELETED_BY_AUTHOR'
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :authorId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status <> 'DELETED_BY_AUTHOR'
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :authorId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findSelfProfilePosts(@Param("authorId") UUID authorId, Pageable pageable);

    // Bài viết trang cá nhân cho Guest: tuyệt đối không lộ nhóm PRIVATE hay nhóm SUSPENDED
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND (p.group_id IS NULL OR (g.status = 'ACTIVE' AND g.privacy = 'PUBLIC'))
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findGuestProfilePosts(@Param("authorId") UUID authorId, Pageable pageable);

    // Bài viết trang cá nhân cho USER khác: mở thêm bài nhóm PRIVATE ACTIVE nếu người xem là thành viên APPROVED
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.author_id = :authorId
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND (
                            p.group_id IS NULL
                            OR (
                                g.status = 'ACTIVE'
                                AND (
                                    g.privacy = 'PUBLIC'
                                    OR EXISTS (
                                        SELECT 1
                                        FROM group_members gm
                                        WHERE gm.group_id = g.id
                                          AND gm.user_id = :viewerId
                                          AND gm.status = 'APPROVED'
                                    )
                                )
                            )
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserProfilePosts(
            @Param("authorId") UUID authorId,
            @Param("viewerId") UUID viewerId,
            Pageable pageable
    );

    // Bảng tin Nhóm cộng đồng cho Guest (chỉ nhóm ACTIVE, dùng idx_posts_group_visibility_created - RULE-S02/P01)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findGuestGroupPosts(@Param("groupId") UUID groupId, Pageable pageable);

    // Tìm kiếm bài viết trong Nhóm cộng đồng cho Guest (dùng idx_posts_group_visibility_created & GIN pg_trgm trên posts.body)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findGuestGroupPostsByQuery(
            @Param("groupId") UUID groupId,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    // Bảng tin Nhóm cộng đồng cho USER: loại trừ bài của tài khoản bị chặn 2 chiều BLOCKED (RULE-S01 / RULE-S02)
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserGroupPosts(
            @Param("groupId") UUID groupId,
            @Param("viewerId") UUID viewerId,
            Pageable pageable
    );

    // Tìm kiếm bài viết trong Nhóm cộng đồng cho USER: dùng GIN pg_trgm trên posts(body) và loại trừ chặn 2 chiều BLOCKED
    @Query(
            value = """
                    SELECT p.id AS id,
                           p.author_id AS authorId,
                           u.username AS authorUsername,
                           pr.display_name AS authorDisplayName,
                           pr.avatar_url AS authorAvatarUrl,
                           u.status AS authorStatus,
                           p.shared_post_id AS sharedPostId,
                           p.group_id AS groupId,
                           g.name AS groupName,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus,
                           p.body AS body,
                           p.content_revision AS contentRevision,
                           p.decision_version AS decisionVersion,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.risk_tier AS riskTier,
                           p.view_count AS viewCount,
                           p.created_at AS createdAt,
                           p.updated_at AS updatedAt
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN profiles pr ON pr.user_id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    ORDER BY p.created_at DESC, p.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM posts p
                    JOIN groups g ON g.id = p.group_id
                    JOIN users u ON u.id = p.author_id
                    WHERE p.group_id = :groupId
                      AND g.status = 'ACTIVE'
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                      AND u.status = 'ACTIVE'
                      AND p.body ILIKE :pattern
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(p.author_id, :viewerId)
                              AND f.user_high_id = GREATEST(p.author_id, :viewerId)
                          )
                    """,
            nativeQuery = true
    )
    Page<PostSummaryProjection> findUserGroupPostsByQuery(
            @Param("groupId") UUID groupId,
            @Param("viewerId") UUID viewerId,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT COUNT(*)
                    FROM comments c
                    WHERE c.post_id = :postId
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                    """,
            nativeQuery = true
    )
    long countVisibleCommentsByPostId(@Param("postId") UUID postId);

    @Query(
            value = """
                    SELECT COUNT(*)
                    FROM posts p
                    WHERE p.shared_post_id = :postId
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                    """,
            nativeQuery = true
    )
    long countVisibleSharesByPostId(@Param("postId") UUID postId);

    // Batch count bình luận công khai theo danh sách postIds (tránh N+1)
    @Query(
            value = """
                    SELECT c.post_id AS entityId, COUNT(*) AS count
                    FROM comments c
                    WHERE c.post_id IN (:postIds)
                      AND c.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                    GROUP BY c.post_id
                    """,
            nativeQuery = true
    )
    List<EntityCountProjection> countVisibleCommentsByPostIds(@Param("postIds") Collection<UUID> postIds);

    // Batch count số lượt chia sẻ công khai theo danh sách postIds (tránh N+1)
    @Query(
            value = """
                    SELECT p.shared_post_id AS entityId, COUNT(*) AS count
                    FROM posts p
                    WHERE p.shared_post_id IN (:postIds)
                      AND p.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                    GROUP BY p.shared_post_id
                    """,
            nativeQuery = true
    )
    List<EntityCountProjection> countVisibleSharesByPostIds(@Param("postIds") Collection<UUID> postIds);

    // Truy vấn nhanh danh sách friendIds (ACCEPTED) & blockedUserIds (BLOCKED 2 chiều) phục vụ cache Spring Cache
    @Query(
            value = """
                    SELECT CASE
                               WHEN f.user_low_id = :userId THEN f.user_high_id
                               ELSE f.user_low_id
                           END
                    FROM friendships f
                    WHERE f.status = :status
                      AND (f.user_low_id = :userId OR f.user_high_id = :userId)
                    """,
            nativeQuery = true
    )
    List<UUID> findRelatedUserIdsByFriendshipStatus(@Param("userId") UUID userId, @Param("status") String status);
}
