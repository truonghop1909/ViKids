package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.DirectMessageEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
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

    // Khóa hàng tin nhắn khi ModerationWorker chốt kết quả Pha 3 hoặc fallback FAILED_PERMANENTLY (RULE-A03)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT dm FROM DirectMessageEntity dm WHERE dm.id = :messageId")
    Optional<DirectMessageEntity> findByIdForUpdate(@Param("messageId") UUID messageId);

    // Lấy mốc tạo báo cáo OPEN sớm nhất để tính age_minutes cho DIRECT_MESSAGE theo docs/02 Mục 5.2 (tận dụng idx_reports_entity_status)
    @Query(
            value = """
                    SELECT MIN(r.created_at)
                    FROM reports r
                    WHERE r.entity_type = 'DIRECT_MESSAGE'
                      AND r.entity_id = :messageId
                      AND r.status = 'OPEN'
                    """,
            nativeQuery = true
    )
    Optional<Instant> findEarliestOpenReportCreatedAt(@Param("messageId") UUID messageId);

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

    // Projection tối giản phục vụ ContextBuilderService (giữ nguyên body gốc, không JOIN profiles/JSONB - RULE-P01 / RULE-A06)
    interface DirectMessageContextProjection {
        UUID getId();

        UUID getSenderId();

        String getBody();

        UUID getMediaId();

        Instant getCreatedAt();
    }

    // Chốt cứng cổng riêng tư RULE-S07: chỉ mở cửa sổ 10 tin nhắn gần nhất khi có bản ghi reports hoặc appeals cho DIRECT_MESSAGE
    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM reports r
                        WHERE r.entity_type = 'DIRECT_MESSAGE'
                          AND r.entity_id = :messageId
                    ) OR EXISTS (
                        SELECT 1
                        FROM appeals a
                        WHERE a.entity_type = 'DIRECT_MESSAGE'
                          AND a.entity_id = :messageId
                    )
                    """,
            nativeQuery = true
    )
    boolean existsReportOrAppealForDirectMessage(@Param("messageId") UUID messageId);

    // Tận dụng chỉ mục idx_dm_conversation_created (conversation_id, created_at DESC, id DESC) lấy tối đa N tin nhắn gần nhất trước/bằng mục tiêu
    @Query(
            value = """
                    SELECT dm.id AS id,
                           dm.sender_id AS senderId,
                           dm.body AS body,
                           dm.media_id AS mediaId,
                           dm.created_at AS createdAt
                    FROM direct_messages dm
                    WHERE dm.conversation_id = :conversationId
                      AND dm.id <> :targetMessageId
                      AND dm.visibility_status <> 'DELETED_BY_AUTHOR'
                      AND dm.created_at <= :targetCreatedAt
                    ORDER BY dm.created_at DESC, dm.id DESC
                    LIMIT :limit
                    """,
            nativeQuery = true
    )
    List<DirectMessageContextProjection> findRecentContextMessages(
            @Param("conversationId") UUID conversationId,
            @Param("targetMessageId") UUID targetMessageId,
            @Param("targetCreatedAt") OffsetDateTime targetCreatedAt,
            @Param("limit") int limit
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
