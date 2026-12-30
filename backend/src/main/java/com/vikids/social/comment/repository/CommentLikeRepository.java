package com.vikids.social.comment.repository;

import com.vikids.social.comment.entity.CommentLikeEntity;
import com.vikids.social.comment.entity.CommentLikeId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface CommentLikeRepository extends JpaRepository<CommentLikeEntity, CommentLikeId> {

    interface CommentCountProjection {
        UUID getCommentId();

        long getCount();
    }

    long countByIdCommentId(UUID commentId);

    boolean existsByIdCommentIdAndIdUserId(UUID commentId, UUID userId);

    @Query("""
            SELECT cl.id.commentId AS commentId, COUNT(cl) AS count
            FROM CommentLikeEntity cl
            WHERE cl.id.commentId IN :commentIds
            GROUP BY cl.id.commentId
            """)
    List<CommentCountProjection> countByCommentIds(@Param("commentIds") Collection<UUID> commentIds);

    @Query("""
            SELECT cl.id.commentId
            FROM CommentLikeEntity cl
            WHERE cl.id.userId = :userId
              AND cl.id.commentId IN :commentIds
            """)
    List<UUID> findLikedCommentIdsByUser(@Param("userId") UUID userId, @Param("commentIds") Collection<UUID> commentIds);

    // Chèn idempotent không phát sinh lỗi khóa trùng khi người dùng bấm thả tim lặp lại
    @Modifying
    @Query(
            value = """
                    INSERT INTO comment_likes (comment_id, user_id, created_at)
                    VALUES (:commentId, :userId, :createdAt)
                    ON CONFLICT (comment_id, user_id) DO NOTHING
                    """,
            nativeQuery = true
    )
    int insertIfNotExists(
            @Param("commentId") UUID commentId,
            @Param("userId") UUID userId,
            @Param("createdAt") OffsetDateTime createdAt
    );

    @Modifying
    @Query("DELETE FROM CommentLikeEntity cl WHERE cl.id.commentId = :commentId AND cl.id.userId = :userId")
    int deleteByCommentIdAndUserId(@Param("commentId") UUID commentId, @Param("userId") UUID userId);
}
