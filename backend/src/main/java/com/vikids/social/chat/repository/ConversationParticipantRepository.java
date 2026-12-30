package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.entity.ConversationParticipantId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversationParticipantRepository
        extends JpaRepository<ConversationParticipantEntity, ConversationParticipantId> {

    // DTO Projection chống N+1: chỉ nạp 4 cột tóm tắt user (id, username, display_name, avatar_url)
    // kèm role_code & joined_at; tuyệt đối không nạp profiles.interests JSONB, bio hay cover_url (RULE-P01)
    interface ConversationMemberProjection {
        UUID getUserId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();

        String getRoleCode();

        Instant getJoinedAt();
    }

    interface ConversationMemberCountProjection {
        UUID getConversationId();

        long getMemberCount();
    }

    interface PreviewParticipantProjection {
        UUID getConversationId();

        UUID getUserId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();
    }

    Optional<ConversationParticipantEntity> findByIdConversationIdAndIdUserId(UUID conversationId, UUID userId);

    boolean existsByIdConversationIdAndIdUserId(UUID conversationId, UUID userId);

    long countByIdConversationId(UUID conversationId);

    @Query("""
            SELECT cp.id.userId
            FROM ConversationParticipantEntity cp
            WHERE cp.id.conversationId = :conversationId
            """)
    List<UUID> findUserIdsByConversationId(@Param("conversationId") UUID conversationId);

    // Khóa hàng tất cả thành viên hiện tại theo thứ tự tham gia sớm nhất (ORDER BY joined_at ASC, user_id ASC)
    // để chuyển role_code = 'OWNER' an toàn khi chủ nhóm rời đi (docs/02 Mục 4.3)
    @Query(
            value = """
                    SELECT *
                    FROM conversation_participants cp
                    WHERE cp.conversation_id = :conversationId
                    ORDER BY cp.joined_at ASC, cp.user_id ASC
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    List<ConversationParticipantEntity> findAllByConversationIdOrderByJoinedAtAscForUpdate(
            @Param("conversationId") UUID conversationId
    );

    // Batch đếm tổng số thành viên cho danh sách hội thoại trong 1 truy vấn (chống N+1 - RULE-P01)
    @Query(
            value = """
                    SELECT cp.conversation_id AS conversationId,
                           COUNT(*) AS memberCount
                    FROM conversation_participants cp
                    WHERE cp.conversation_id IN (:conversationIds)
                    GROUP BY cp.conversation_id
                    """,
            nativeQuery = true
    )
    List<ConversationMemberCountProjection> countMembersByConversationIds(
            @Param("conversationIds") Collection<UUID> conversationIds
    );

    // Batch lấy tối đa previewLimit (3-4) thành viên đại diện cho mỗi hội thoại bằng ROW_NUMBER() (ưu tiên người khác trước viewer)
    // và chỉ nạp 4 cột user summary (chống N+1 & không trả toàn bộ mảng thành viên nhóm đông người - RULE-P01)
    @Query(
            value = """
                    WITH ranked AS (
                        SELECT cp.conversation_id AS conversation_id,
                               u.id AS user_id,
                               u.username AS username,
                               p.display_name AS display_name,
                               p.avatar_url AS avatar_url,
                               ROW_NUMBER() OVER (
                                   PARTITION BY cp.conversation_id
                                   ORDER BY CASE WHEN cp.user_id = :viewerId THEN 1 ELSE 0 END ASC,
                                            cp.joined_at ASC,
                                            cp.user_id ASC
                               ) AS rn
                        FROM conversation_participants cp
                        JOIN users u ON u.id = cp.user_id
                        LEFT JOIN profiles p ON p.user_id = u.id
                        WHERE cp.conversation_id IN (:conversationIds)
                    )
                    SELECT r.conversation_id AS conversationId,
                           r.user_id AS userId,
                           r.username AS username,
                           r.display_name AS displayName,
                           r.avatar_url AS avatarUrl
                    FROM ranked r
                    WHERE r.rn <= :previewLimit
                    ORDER BY r.conversation_id, r.rn ASC
                    """,
            nativeQuery = true
    )
    List<PreviewParticipantProjection> findPreviewParticipantsByConversationIds(
            @Param("conversationIds") Collection<UUID> conversationIds,
            @Param("viewerId") UUID viewerId,
            @Param("previewLimit") int previewLimit
    );

    // Phân trang thành viên hội thoại khi không có từ khóa tìm kiếm q (khai thác idx_conv_part_joined)
    @Query(
            value = """
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           cp.role_code AS roleCode,
                           cp.joined_at AS joinedAt
                    FROM conversation_participants cp
                    JOIN users u ON u.id = cp.user_id
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE cp.conversation_id = :conversationId
                    ORDER BY CASE WHEN cp.role_code = 'OWNER' THEN 0 ELSE 1 END ASC,
                             cp.joined_at ASC,
                             u.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM conversation_participants cp
                    WHERE cp.conversation_id = :conversationId
                    """,
            nativeQuery = true
    )
    Page<ConversationMemberProjection> findMembersWithoutQuery(
            @Param("conversationId") UUID conversationId,
            Pageable pageable
    );

    // Tìm kiếm thành viên hội thoại theo từ khóa q bằng CTE UNION tách biệt (không dùng COALESCE) để PostgreSQL
    // khai thác đồng thời 2 GIN index pg_trgm: idx_users_username_trgm & idx_profiles_display_name_trgm (RULE-P01)
    @Query(
            value = """
                    WITH matched_users AS (
                        SELECT u2.id AS user_id
                        FROM users u2
                        WHERE u2.username ILIKE :pattern
                        UNION
                        SELECT p2.user_id AS user_id
                        FROM profiles p2
                        WHERE p2.display_name ILIKE :pattern
                    )
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           cp.role_code AS roleCode,
                           cp.joined_at AS joinedAt
                    FROM conversation_participants cp
                    JOIN matched_users mu ON mu.user_id = cp.user_id
                    JOIN users u ON u.id = cp.user_id
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE cp.conversation_id = :conversationId
                    ORDER BY CASE WHEN cp.role_code = 'OWNER' THEN 0 ELSE 1 END ASC,
                             cp.joined_at ASC,
                             u.id ASC
                    """,
            countQuery = """
                    WITH matched_users AS (
                        SELECT u2.id AS user_id
                        FROM users u2
                        WHERE u2.username ILIKE :pattern
                        UNION
                        SELECT p2.user_id AS user_id
                        FROM profiles p2
                        WHERE p2.display_name ILIKE :pattern
                    )
                    SELECT COUNT(*)
                    FROM conversation_participants cp
                    JOIN matched_users mu ON mu.user_id = cp.user_id
                    WHERE cp.conversation_id = :conversationId
                    """,
            nativeQuery = true
    )
    Page<ConversationMemberProjection> searchMembersByPattern(
            @Param("conversationId") UUID conversationId,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    // Cập nhật mốc đã đọc đơn điệu tăng (không bao giờ lùi last_read_at về quá khứ)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    UPDATE conversation_participants
                    SET last_read_at = GREATEST(COALESCE(last_read_at, :readAt), :readAt)
                    WHERE conversation_id = :conversationId
                      AND user_id = :userId
                    """,
            nativeQuery = true
    )
    int markReadUpTo(
            @Param("conversationId") UUID conversationId,
            @Param("userId") UUID userId,
            @Param("readAt") OffsetDateTime readAt
    );

    // Lọc danh sách người nhận sự kiện SSE hợp lệ trong phòng chat: thành viên hiện tại đang ACTIVE,
    // trừ người gửi và trừ người có quan hệ BLOCKED 2 chiều với người gửi (RULE-S07)
    @Query(
            value = """
                    SELECT cp.user_id
                    FROM conversation_participants cp
                    JOIN users u ON u.id = cp.user_id
                    WHERE cp.conversation_id = :conversationId
                      AND cp.user_id <> :senderId
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(cp.user_id, :senderId)
                              AND f.user_high_id = GREATEST(cp.user_id, :senderId)
                          )
                    """,
            nativeQuery = true
    )
    List<UUID> findEligibleRealtimeRecipientIds(
            @Param("conversationId") UUID conversationId,
            @Param("senderId") UUID senderId
    );
}
