package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.ConversationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversationRepository extends JpaRepository<ConversationEntity, UUID> {

    interface UserConversationProjection {
        UUID getId();

        String getType();

        String getName();

        String getAvatarUrl();

        UUID getCreatedBy();

        String getMyRoleCode();

        Instant getLastReadAt();

        Instant getLastMessageAt();

        Instant getCreatedAt();
    }

    interface UnreadCountProjection {
        UUID getConversationId();

        long getUnreadCount();
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ConversationEntity c WHERE c.id = :conversationId")
    Optional<ConversationEntity> findByIdForUpdate(@Param("conversationId") UUID conversationId);

    // Khóa advisory mức transaction theo cặp UUID chuẩn hóa để chống race condition tạo trùng 2 phòng DIRECT cho cùng 1 cặp bạn bè
    @Query(
            value = "SELECT pg_advisory_xact_lock(hashtextextended(:pairKey, 0))",
            nativeQuery = true
    )
    void acquireDirectPairLock(@Param("pairKey") String pairKey);

    // Tìm phòng DIRECT sẵn có chứa đúng cặp (userA, userB)
    @Query(
            value = """
                    SELECT c.id
                    FROM conversations c
                    JOIN conversation_participants cp1
                      ON cp1.conversation_id = c.id AND cp1.user_id = :userA
                    JOIN conversation_participants cp2
                      ON cp2.conversation_id = c.id AND cp2.user_id = :userB
                    WHERE c.type = 'DIRECT'
                    ORDER BY c.created_at ASC, c.id ASC
                    LIMIT 1
                    """,
            nativeQuery = true
    )
    Optional<UUID> findDirectConversationIdBetween(
            @Param("userA") UUID userA,
            @Param("userB") UUID userB
    );

    // Danh sách hội thoại của người dùng sắp theo hoạt động mới nhất (COALESCE(last_message_at, created_at) DESC)
    @Query(
            value = """
                    SELECT c.id AS id,
                           c.type AS type,
                           c.name AS name,
                           c.avatar_url AS avatarUrl,
                           c.created_by AS createdBy,
                           cp.role_code AS myRoleCode,
                           cp.last_read_at AS lastReadAt,
                           c.last_message_at AS lastMessageAt,
                           c.created_at AS createdAt
                    FROM conversation_participants cp
                    JOIN conversations c ON c.id = cp.conversation_id
                    WHERE cp.user_id = :userId
                    ORDER BY COALESCE(c.last_message_at, c.created_at) DESC, c.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM conversation_participants cp
                    WHERE cp.user_id = :userId
                    """,
            nativeQuery = true
    )
    Page<UserConversationProjection> findUserConversations(
            @Param("userId") UUID userId,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT c.id AS id,
                           c.type AS type,
                           c.name AS name,
                           c.avatar_url AS avatarUrl,
                           c.created_by AS createdBy,
                           cp.role_code AS myRoleCode,
                           cp.last_read_at AS lastReadAt,
                           c.last_message_at AS lastMessageAt,
                           c.created_at AS createdAt
                    FROM conversation_participants cp
                    JOIN conversations c ON c.id = cp.conversation_id
                    WHERE cp.user_id = :userId
                      AND c.id = :conversationId
                    """,
            nativeQuery = true
    )
    Optional<UserConversationProjection> findUserConversationById(
            @Param("userId") UUID userId,
            @Param("conversationId") UUID conversationId
    );

    // Batch đếm unreadCount từ conversation_participants.last_read_at cho cả trang hội thoại trong 1 truy vấn:
    // chỉ đếm tin của người khác đang PUBLISHED/PUBLISHED_FLAGGED và không thuộc thành viên bị BLOCKED 2 chiều (RULE-S07 / RULE-P01)
    @Query(
            value = """
                    SELECT cp.conversation_id AS conversationId,
                           COUNT(dm.id) AS unreadCount
                    FROM conversation_participants cp
                    JOIN direct_messages dm
                      ON dm.conversation_id = cp.conversation_id
                     AND dm.sender_id <> :userId
                     AND (cp.last_read_at IS NULL OR dm.created_at > cp.last_read_at)
                     AND dm.visibility_status IN ('PUBLISHED', 'PUBLISHED_FLAGGED')
                     AND NOT EXISTS (
                           SELECT 1
                           FROM friendships f
                           WHERE f.status = 'BLOCKED'
                             AND f.user_low_id = LEAST(dm.sender_id, :userId)
                             AND f.user_high_id = GREATEST(dm.sender_id, :userId)
                         )
                    WHERE cp.user_id = :userId
                      AND cp.conversation_id IN (:conversationIds)
                    GROUP BY cp.conversation_id
                    """,
            nativeQuery = true
    )
    List<UnreadCountProjection> countUnreadByConversationIds(
            @Param("userId") UUID userId,
            @Param("conversationIds") Collection<UUID> conversationIds
    );

    // Cập nhật nguyên tử mốc hoạt động mới nhất của hội thoại khi có tin nhắn mới
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    UPDATE conversations
                    SET last_message_at = GREATEST(COALESCE(last_message_at, :messageTime), :messageTime)
                    WHERE id = :conversationId
                    """,
            nativeQuery = true
    )
    int touchLastMessageAt(
            @Param("conversationId") UUID conversationId,
            @Param("messageTime") OffsetDateTime messageTime
    );
}
