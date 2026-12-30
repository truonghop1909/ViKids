package com.vikids.social.media.repository;

import com.vikids.social.media.entity.MediaFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MediaFileRepository extends JpaRepository<MediaFileEntity, UUID> {

    interface OrphanMediaProjection {
        UUID getId();

        String getStoragePath();
    }

    interface PostMediaContextProjection {
        UUID getPostId();

        UUID getAuthorId();

        String getAuthorStatus();

        String getVisibilityStatus();

        String getReviewStatus();

        UUID getGroupId();

        String getGroupPrivacy();

        String getGroupStatus();
    }

    interface DirectMessageMediaContextProjection {
        UUID getMessageId();

        UUID getConversationId();

        String getConversationType();

        UUID getSenderId();

        String getVisibilityStatus();

        String getReviewStatus();
    }

    List<MediaFileEntity> findByPostIdOrderByCreatedAtAsc(UUID postId);

    List<MediaFileEntity> findByPostIdInOrderByCreatedAtAsc(Collection<UUID> postIds);

    boolean existsByPostId(UUID postId);

    // Khóa hàng theo thứ tự UUID cố định để chống deadlock & TOCTOU ràng buộc single-use media (RULE-S05)
    @Query(
            value = """
                    SELECT *
                    FROM media_files
                    WHERE id IN (:mediaIds)
                    ORDER BY id
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    List<MediaFileEntity> findAllByIdInOrderByIdForUpdate(@Param("mediaIds") Collection<UUID> mediaIds);

    // Gắn ảnh vào bài viết bằng UPDATE có điều kiện single-use ở tầng SQL (chống race giữa 2 request hoặc với direct_messages)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    UPDATE media_files
                    SET post_id = :postId
                    WHERE id = :mediaId
                      AND uploader_id = :uploaderId
                      AND post_id IS NULL
                      AND NOT EXISTS (
                            SELECT 1
                            FROM direct_messages dm
                            WHERE dm.media_id = media_files.id
                          )
                    """,
            nativeQuery = true
    )
    int attachToPostIfAvailable(
            @Param("mediaId") UUID mediaId,
            @Param("uploaderId") UUID uploaderId,
            @Param("postId") UUID postId
    );

    // Kiểm tra ảnh đã được gắn vào tin nhắn direct_messages chưa để bảo toàn ràng buộc single-use (RULE-S05)
    @Query(
            value = """
                    SELECT dm.media_id
                    FROM direct_messages dm
                    WHERE dm.media_id IN (:mediaIds)
                    """,
            nativeQuery = true
    )
    List<UUID> findMediaIdsAttachedToDirectMessages(@Param("mediaIds") Collection<UUID> mediaIds);

    // Tận dụng partial index idx_media_files_orphan_created_at + FOR UPDATE OF mf SKIP LOCKED để bỏ qua hàng đang bị giao dịch khác khóa khi gắn Post/Chat (RULE-S05)
    @Query(
            value = """
                    SELECT mf.id AS id,
                           mf.storage_path AS storagePath
                    FROM media_files mf
                    WHERE mf.post_id IS NULL
                      AND mf.created_at < :cutoff
                      AND NOT EXISTS (
                            SELECT 1
                            FROM direct_messages dm
                            WHERE dm.media_id = mf.id
                          )
                    ORDER BY mf.created_at ASC
                    LIMIT :batchSize
                    FOR UPDATE OF mf SKIP LOCKED
                    """,
            nativeQuery = true
    )
    List<OrphanMediaProjection> findOrphanMediaBefore(
            @Param("cutoff") OffsetDateTime cutoff,
            @Param("batchSize") int batchSize
    );

    // Xóa có điều kiện nguyên tử để chống TOCTOU nếu ảnh vừa được gắn vào bài viết hoặc tin nhắn đúng thời điểm job chạy
    @Modifying
    @Query(
            value = """
                    DELETE FROM media_files
                    WHERE id = :mediaId
                      AND post_id IS NULL
                      AND NOT EXISTS (
                            SELECT 1
                            FROM direct_messages dm
                            WHERE dm.media_id = media_files.id
                          )
                    """,
            nativeQuery = true
    )
    int deleteOrphanByIdIfStillUnattached(@Param("mediaId") UUID mediaId);

    // Nạp tối thiểu ngữ cảnh bài viết & nhóm phục vụ kiểm tra RBAC tải ảnh (RULE-S02)
    @Query(
            value = """
                    SELECT p.id AS postId,
                           p.author_id AS authorId,
                           u.status AS authorStatus,
                           p.visibility_status AS visibilityStatus,
                           p.review_status AS reviewStatus,
                           p.group_id AS groupId,
                           g.privacy AS groupPrivacy,
                           g.status AS groupStatus
                    FROM posts p
                    JOIN users u ON u.id = p.author_id
                    LEFT JOIN groups g ON g.id = p.group_id
                    WHERE p.id = :postId
                    """,
            nativeQuery = true
    )
    Optional<PostMediaContextProjection> findPostMediaContextByPostId(@Param("postId") UUID postId);

    // Nạp ngữ cảnh tin nhắn DIRECT/GROUP gắn ảnh phục vụ RBAC & phân cổng Moderator (RULE-S07)
    @Query(
            value = """
                    SELECT dm.id AS messageId,
                           dm.conversation_id AS conversationId,
                           c.type AS conversationType,
                           dm.sender_id AS senderId,
                           dm.visibility_status AS visibilityStatus,
                           dm.review_status AS reviewStatus
                    FROM direct_messages dm
                    JOIN conversations c ON c.id = dm.conversation_id
                    WHERE dm.media_id = :mediaId
                    LIMIT 1
                    """,
            nativeQuery = true
    )
    Optional<DirectMessageMediaContextProjection> findDirectMessageContextByMediaId(@Param("mediaId") UUID mediaId);

    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM conversation_participants cp
                        WHERE cp.conversation_id = :conversationId
                          AND cp.user_id = :userId
                    )
                    """,
            nativeQuery = true
    )
    boolean isConversationParticipant(
            @Param("conversationId") UUID conversationId,
            @Param("userId") UUID userId
    );

    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM friendships f
                        WHERE f.status = 'BLOCKED'
                          AND f.user_low_id = LEAST(CAST(:userA AS uuid), CAST(:userB AS uuid))
                          AND f.user_high_id = GREATEST(CAST(:userA AS uuid), CAST(:userB AS uuid))
                    )
                    """,
            nativeQuery = true
    )
    boolean isBlockedBetween(@Param("userA") UUID userA, @Param("userB") UUID userB);
}
