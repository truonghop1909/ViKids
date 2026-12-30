package com.vikids.social.moderation.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
public class MyModerationRepository {

    public record ModerationItemRow(
            String entityType,
            UUID entityId,
            UUID postId,
            UUID groupId,
            UUID conversationId,
            String rawBody,
            boolean hasMedia,
            boolean sharedPost,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            boolean hasBlockingAppeal,
            boolean hiddenByGroupOwner,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    // Tổng hợp tất cả 3 nguồn (posts kể cả bài trong nhóm, comments, direct_messages 1-1 & nhóm chat) của chính người gửi (docs/04)
    private static final String ITEMS_SQL = """
            SELECT u.entity_type,
                   u.entity_id,
                   u.post_id,
                   u.group_id,
                   u.conversation_id,
                   u.raw_body,
                   CASE
                       WHEN u.entity_type = 'POST' THEN EXISTS (
                           SELECT 1
                           FROM media_files mf
                           WHERE mf.post_id = u.entity_id
                       )
                       ELSE u.has_media
                   END AS has_media,
                   u.is_shared_post,
                   u.visibility_status,
                   u.review_status,
                   u.risk_tier,
                   EXISTS (
                       SELECT 1
                       FROM appeals a
                       WHERE a.entity_type = u.entity_type
                         AND a.entity_id = u.entity_id
                         AND (
                             a.status = 'OPEN'
                             OR (
                                 a.content_revision = u.content_revision
                                 AND a.appealed_decision_version = u.decision_version
                             )
                         )
                   ) AS has_blocking_appeal,
                   EXISTS (
                       SELECT 1
                       FROM audit_logs al
                       WHERE al.entity_type = u.entity_type
                         AND al.entity_id = u.entity_id
                         AND al.decision_version = u.decision_version
                         AND al.event_type IN ('GROUP_OWNER_POST_HIDDEN', 'GROUP_OWNER_COMMENT_HIDDEN')
                   ) AS hidden_by_group_owner,
                   u.created_at,
                   u.updated_at
            FROM (
                SELECT 'POST' AS entity_type,
                       p.id AS entity_id,
                       NULL::uuid AS post_id,
                       p.group_id AS group_id,
                       NULL::uuid AS conversation_id,
                       p.body AS raw_body,
                       FALSE AS has_media,
                       (p.shared_post_id IS NOT NULL) AS is_shared_post,
                       p.content_revision AS content_revision,
                       p.decision_version AS decision_version,
                       p.visibility_status AS visibility_status,
                       p.review_status AS review_status,
                       p.risk_tier AS risk_tier,
                       p.created_at AS created_at,
                       p.updated_at AS updated_at
                FROM posts p
                WHERE p.author_id = :userId
                  AND p.visibility_status IN (:statuses)

                UNION ALL

                SELECT 'COMMENT' AS entity_type,
                       c.id AS entity_id,
                       c.post_id AS post_id,
                       NULL::uuid AS group_id,
                       NULL::uuid AS conversation_id,
                       c.body AS raw_body,
                       FALSE AS has_media,
                       FALSE AS is_shared_post,
                       c.content_revision AS content_revision,
                       c.decision_version AS decision_version,
                       c.visibility_status AS visibility_status,
                       c.review_status AS review_status,
                       c.risk_tier AS risk_tier,
                       c.created_at AS created_at,
                       c.updated_at AS updated_at
                FROM comments c
                WHERE c.author_id = :userId
                  AND c.visibility_status IN (:statuses)

                UNION ALL

                SELECT 'DIRECT_MESSAGE' AS entity_type,
                       dm.id AS entity_id,
                       NULL::uuid AS post_id,
                       NULL::uuid AS group_id,
                       dm.conversation_id AS conversation_id,
                       dm.body AS raw_body,
                       (dm.media_id IS NOT NULL) AS has_media,
                       FALSE AS is_shared_post,
                       dm.content_revision AS content_revision,
                       dm.decision_version AS decision_version,
                       dm.visibility_status AS visibility_status,
                       dm.review_status AS review_status,
                       dm.risk_tier AS risk_tier,
                       dm.created_at AS created_at,
                       dm.created_at AS updated_at
                FROM direct_messages dm
                WHERE dm.sender_id = :userId
                  AND dm.visibility_status IN (:statuses)

                ORDER BY created_at DESC, entity_id DESC
                LIMIT :limit OFFSET :offset
            ) u
            ORDER BY u.created_at DESC, u.entity_id DESC
            """;

    private static final String COUNT_SQL = """
            SELECT
                (SELECT COUNT(*) FROM posts p WHERE p.author_id = :userId AND p.visibility_status IN (:statuses))
              + (SELECT COUNT(*) FROM comments c WHERE c.author_id = :userId AND c.visibility_status IN (:statuses))
              + (SELECT COUNT(*) FROM direct_messages dm WHERE dm.sender_id = :userId AND dm.visibility_status IN (:statuses))
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public MyModerationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<ModerationItemRow> findModerationItems(
            UUID userId,
            List<String> visibilityStatuses,
            int limit,
            long offset
    ) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("statuses", visibilityStatuses)
                .addValue("limit", limit)
                .addValue("offset", offset);

        return jdbcTemplate.query(ITEMS_SQL, params, (rs, rowNum) -> {
            OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
            OffsetDateTime updatedAt = rs.getObject("updated_at", OffsetDateTime.class);
            return new ModerationItemRow(
                    rs.getString("entity_type"),
                    rs.getObject("entity_id", UUID.class),
                    rs.getObject("post_id", UUID.class),
                    rs.getObject("group_id", UUID.class),
                    rs.getObject("conversation_id", UUID.class),
                    rs.getString("raw_body"),
                    rs.getBoolean("has_media"),
                    rs.getBoolean("is_shared_post"),
                    rs.getString("visibility_status"),
                    rs.getString("review_status"),
                    rs.getString("risk_tier"),
                    rs.getBoolean("has_blocking_appeal"),
                    rs.getBoolean("hidden_by_group_owner"),
                    createdAt != null ? createdAt.withOffsetSameInstant(ZoneOffset.UTC) : null,
                    updatedAt != null ? updatedAt.withOffsetSameInstant(ZoneOffset.UTC) : null
            );
        });
    }

    public long countModerationItems(UUID userId, List<String> visibilityStatuses) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("statuses", visibilityStatuses);
        Long total = jdbcTemplate.queryForObject(COUNT_SQL, params, Long.class);
        return total != null ? total : 0L;
    }
}
