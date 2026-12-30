package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.DirectMessageEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DirectMessageRepository extends JpaRepository<DirectMessageEntity, UUID> {

    // DTO Projection chống N+1: nạp sẵn 4 cột sender summary (id, username, display_name, avatar_url)
    // và metadata media trong 1 truy vấn; tuyệt đối không nạp profiles.interests JSONB (RULE-P01)
    interface DirectMessageRowProjection {
        UUID getId();

        UUID getConversationId();

        UUID getSenderId();

        String getSenderUsername();

        String getSenderDisplayName();

        String getSenderAvatarUrl();

        String getBody();

        UUID getMediaId();

        String getMediaType();

        String getMediaMimeType();

        int getContentRevision();

        int getDecisionVersion();

        String getVisibilityStatus();

        String getReviewStatus();

        String getRiskTier();

        Instant getCreatedAt();
    }

    Optional<DirectMessageEntity> findBySenderIdAndCreateKey(UUID senderId, String createKey);

    @Query(
            value = """
                    SELECT dm.id AS id,
                           dm.conversation_id AS conversationId,
                           dm.sender_id AS senderId,
                           u.username AS senderUsername,
                           p.display_name AS senderDisplayName,
                           p.avatar_url AS senderAvatarUrl,
                           dm.body AS body,
                           dm.media_id AS mediaId,
                           mf.media_type AS mediaType,
                           mf.mime_type AS mediaMimeType,
                           dm.content_revision AS contentRevision,
                           dm.decision_version AS decisionVersion,
                           dm.visibility_status AS visibilityStatus,
                           dm.review_status AS reviewStatus,
                           dm.risk_tier AS riskTier,
                           dm.created_at AS createdAt
                    FROM direct_messages dm
                    JOIN users u ON u.id = dm.sender_id
                    LEFT JOIN profiles p ON p.user_id = dm.sender_id
                    LEFT JOIN media_files mf ON mf.id = dm.media_id
                    WHERE dm.id = :messageId
                    """,
            nativeQuery = true
    )
    Optional<DirectMessageRowProjection> findProjectionById(@Param("messageId") UUID messageId);

    // Lịch sử tin nhắn theo chỉ mục idx_dm_conversation_created (conversation_id, created_at DESC, id DESC)
    @Query(
            value = """
                    SELECT dm.id AS id,
                           dm.conversation_id AS conversationId,
                           dm.sender_id AS senderId,
                           u.username AS senderUsername,
                           p.display_name AS senderDisplayName,
                           p.avatar_url AS senderAvatarUrl,
                           dm.body AS body,
                           dm.media_id AS mediaId,
                           mf.media_type AS mediaType,
                           mf.mime_type AS mediaMimeType,
                           dm.content_revision AS contentRevision,
                           dm.decision_version AS decisionVersion,
                           dm.visibility_status AS visibilityStatus,
                           dm.review_status AS reviewStatus,
                           dm.risk_tier AS riskTier,
                           dm.created_at AS createdAt
                    FROM direct_messages dm
                    JOIN users u ON u.id = dm.sender_id
                    LEFT JOIN profiles p ON p.user_id = dm.sender_id
                    LEFT JOIN media_files mf ON mf.id = dm.media_id
                    WHERE dm.conversation_id = :conversationId
                    ORDER BY dm.created_at DESC, dm.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM direct_messages dm
                    WHERE dm.conversation_id = :conversationId
                    """,
            nativeQuery = true
    )
    Page<DirectMessageRowProjection> findConversationMessages(
            @Param("conversationId") UUID conversationId,
            Pageable pageable
    );

    // Batch lấy tin nhắn mới nhất của từng hội thoại bằng DISTINCT ON + idx_dm_conversation_created (chống N+1 cho lastMessagePreview - RULE-P01)
    @Query(
            value = """
                    SELECT DISTINCT ON (dm.conversation_id)
                           dm.id AS id,
                           dm.conversation_id AS conversationId,
                           dm.sender_id AS senderId,
                           u.username AS senderUsername,
                           p.display_name AS senderDisplayName,
                           p.avatar_url AS senderAvatarUrl,
                           dm.body AS body,
                           dm.media_id AS mediaId,
                           mf.media_type AS mediaType,
                           mf.mime_type AS mediaMimeType,
                           dm.content_revision AS contentRevision,
                           dm.decision_version AS decisionVersion,
                           dm.visibility_status AS visibilityStatus,
                           dm.review_status AS reviewStatus,
                           dm.risk_tier AS riskTier,
                           dm.created_at AS createdAt
                    FROM direct_messages dm
                    JOIN users u ON u.id = dm.sender_id
                    LEFT JOIN profiles p ON p.user_id = dm.sender_id
                    LEFT JOIN media_files mf ON mf.id = dm.media_id
                    WHERE dm.conversation_id IN (:conversationIds)
                      AND dm.visibility_status <> 'DELETED_BY_AUTHOR'
                    ORDER BY dm.conversation_id, dm.created_at DESC, dm.id DESC
                    """,
            nativeQuery = true
    )
    List<DirectMessageRowProjection> findLatestMessagesByConversationIds(
            @Param("conversationIds") Collection<UUID> conversationIds
    );

    // Batch kiểm tra các tin nhắn của người gửi đã có kháng nghị chặn gửi mới chưa (OPEN hoặc trùng content_revision + appealed_decision_version)
    @Query(
            value = """
                    SELECT dm.id
                    FROM direct_messages dm
                    WHERE dm.id IN (:messageIds)
                      AND EXISTS (
                            SELECT 1
                            FROM appeals a
                            WHERE a.entity_type = 'DIRECT_MESSAGE'
                              AND a.entity_id = dm.id
                              AND (
                                  a.status = 'OPEN'
                                  OR (
                                      a.content_revision = dm.content_revision
                                      AND a.appealed_decision_version = dm.decision_version
                                  )
                              )
                          )
                    """,
            nativeQuery = true
    )
    List<UUID> findMessageIdsWithBlockingAppeal(@Param("messageIds") Collection<UUID> messageIds);
}
