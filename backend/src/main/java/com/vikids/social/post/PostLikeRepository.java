package com.vikids.social.post;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PostLikeRepository extends JpaRepository<PostLikeEntity, PostLikeId> {

    interface PostCountProjection {
        UUID getPostId();

        long getCount();
    }

    long countByIdPostId(UUID postId);

    boolean existsByIdPostIdAndIdUserId(UUID postId, UUID userId);

    @Query("""
            SELECT pl.id.postId AS postId, COUNT(pl) AS count
            FROM PostLikeEntity pl
            WHERE pl.id.postId IN :postIds
            GROUP BY pl.id.postId
            """)
    List<PostCountProjection> countByPostIds(@Param("postIds") Collection<UUID> postIds);

    @Query("""
            SELECT pl.id.postId
            FROM PostLikeEntity pl
            WHERE pl.id.userId = :userId
              AND pl.id.postId IN :postIds
            """)
    List<UUID> findLikedPostIdsByUser(@Param("userId") UUID userId, @Param("postIds") Collection<UUID> postIds);

    // Chèn idempotent không phát sinh lỗi khóa trùng khi người dùng bấm thả tim lặp lại
    @Modifying
    @Query(
            value = """
                    INSERT INTO post_likes (post_id, user_id, created_at)
                    VALUES (:postId, :userId, :createdAt)
                    ON CONFLICT (post_id, user_id) DO NOTHING
                    """,
            nativeQuery = true
    )
    int insertIfNotExists(
            @Param("postId") UUID postId,
            @Param("userId") UUID userId,
            @Param("createdAt") OffsetDateTime createdAt
    );

    @Modifying
    @Query("DELETE FROM PostLikeEntity pl WHERE pl.id.postId = :postId AND pl.id.userId = :userId")
    int deleteByPostIdAndUserId(@Param("postId") UUID postId, @Param("userId") UUID userId);

    Optional<PostLikeEntity> findByIdPostIdAndIdUserId(UUID postId, UUID userId);
}
