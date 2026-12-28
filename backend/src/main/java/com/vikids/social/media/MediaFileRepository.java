package com.vikids.social.media;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface MediaFileRepository extends JpaRepository<MediaFileEntity, UUID> {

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
}
