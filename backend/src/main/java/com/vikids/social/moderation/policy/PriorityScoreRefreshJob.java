package com.vikids.social.moderation.policy;

import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.policy.PolicyConfig.PolicySnapshot;
import com.vikids.social.moderation.policy.PriorityScoreService.OpenReportMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

// Tác vụ nền nhẹ (@Scheduled mỗi 5 phút) chống đóng băng age_minutes cho các mục đang QUEUED/APPEALED
// trên cả 5 bảng (posts, comments, direct_messages, users, groups); nới cửa sổ đệm tối thiểu ageCap + 15 phút
// để mục vừa vượt mốc 100 phút giữa 2 chu kỳ vẫn chạm đúng trần 20.0 (docs/02 Mục 5.2)
@Component
public class PriorityScoreRefreshJob {

    private static final Logger log = LoggerFactory.getLogger(PriorityScoreRefreshJob.class);
    private static final double SCORE_EPSILON = 1e-6;
    private static final int DEFAULT_BATCH_SIZE = 200;
    private static final long MIN_AGE_WINDOW_BUFFER_MINUTES = 15L;
    private static final long DEFAULT_REFRESH_DELAY_MS = 300_000L;

    private static final String SQL_FIND_AGING_POSTS = """
            SELECT id, review_status, risk_tier, view_count, priority_score, created_at
            FROM posts
            WHERE review_status IN ('QUEUED', 'APPEALED')
              AND created_at > ?
            ORDER BY priority_score DESC, created_at ASC
            LIMIT ?
            """;

    private static final String SQL_FIND_AGING_COMMENTS = """
            SELECT c.id, c.review_status, c.risk_tier, p.view_count, c.priority_score, c.created_at
            FROM comments c
            JOIN posts p ON p.id = c.post_id
            WHERE c.review_status IN ('QUEUED', 'APPEALED')
              AND c.created_at > ?
            ORDER BY c.priority_score DESC, c.created_at ASC
            LIMIT ?
            """;

    private static final String SQL_FIND_AGING_DIRECT_MESSAGES = """
            SELECT dm.id, dm.review_status, dm.risk_tier, dm.priority_score, dm.created_at
            FROM direct_messages dm
            LEFT JOIN LATERAL (
                SELECT MIN(r.created_at) AS earliest_report_at
                FROM reports r
                WHERE r.entity_type = 'DIRECT_MESSAGE'
                  AND r.entity_id = dm.id
                  AND r.status = 'OPEN'
            ) rep ON TRUE
            WHERE dm.review_status IN ('QUEUED', 'APPEALED')
              AND COALESCE(rep.earliest_report_at, dm.created_at) > ?
            ORDER BY dm.priority_score DESC, COALESCE(rep.earliest_report_at, dm.created_at) ASC
            LIMIT ?
            """;

    private static final String SQL_FIND_AGING_USERS = """
            SELECT u.id, u.review_status, u.priority_score
            FROM users u
            JOIN LATERAL (
                SELECT MIN(r.created_at) AS earliest_report_at
                FROM reports r
                WHERE r.entity_type = 'USER'
                  AND r.entity_id = u.id
                  AND r.status = 'OPEN'
            ) rep ON rep.earliest_report_at IS NOT NULL
                 AND rep.earliest_report_at > ?
            WHERE u.review_status = 'QUEUED'
            ORDER BY u.priority_score DESC, rep.earliest_report_at ASC
            LIMIT ?
            """;

    private static final String SQL_FIND_AGING_GROUPS = """
            SELECT g.id, g.review_status, g.priority_score
            FROM groups g
            JOIN LATERAL (
                SELECT MIN(r.created_at) AS earliest_report_at
                FROM reports r
                WHERE r.entity_type = 'GROUP'
                  AND r.entity_id = g.id
                  AND r.status = 'OPEN'
            ) rep ON rep.earliest_report_at IS NOT NULL
                 AND rep.earliest_report_at > ?
            WHERE g.review_status IN ('QUEUED', 'APPEALED')
            ORDER BY g.priority_score DESC, rep.earliest_report_at ASC
            LIMIT ?
            """;

    private static final String SQL_UPDATE_POST_SCORE =
            "UPDATE posts SET priority_score = ? WHERE id = ? AND review_status IN ('QUEUED', 'APPEALED')";
    private static final String SQL_UPDATE_COMMENT_SCORE =
            "UPDATE comments SET priority_score = ? WHERE id = ? AND review_status IN ('QUEUED', 'APPEALED')";
    private static final String SQL_UPDATE_DM_SCORE =
            "UPDATE direct_messages SET priority_score = ? WHERE id = ? AND review_status IN ('QUEUED', 'APPEALED')";
    private static final String SQL_UPDATE_USER_SCORE =
            "UPDATE users SET priority_score = ? WHERE id = ? AND review_status = 'QUEUED'";
    private static final String SQL_UPDATE_GROUP_SCORE =
            "UPDATE groups SET priority_score = ? WHERE id = ? AND review_status IN ('QUEUED', 'APPEALED')";

    private record ContentAgingRow(
            UUID id,
            String reviewStatus,
            String riskTier,
            long viewCount,
            double currentScore,
            OffsetDateTime createdAt
    ) {}

    private record EntityAgingRow(UUID id, String reviewStatus, double currentScore) {}

    private final PriorityScoreService priorityScoreService;
    private final PolicyConfig policyConfig;
    private final ViKidsProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public PriorityScoreRefreshJob(
            PriorityScoreService priorityScoreService,
            PolicyConfig policyConfig,
            ViKidsProperties properties,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.priorityScoreService = Objects.requireNonNull(priorityScoreService, "priorityScoreService không được null");
        this.policyConfig = Objects.requireNonNull(policyConfig, "policyConfig không được null");
        this.properties = Objects.requireNonNull(properties, "properties không được null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate không được null");
        this.transactionTemplate = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager không được null")
        );
    }

    @Scheduled(fixedDelayString = "${vikids.policy.priority-refresh-delay-ms:300000}")
    public void scheduledRefresh() {
        if (!isRefreshEnabled()) {
            return;
        }
        try {
            int updated = refreshAgingScores(OffsetDateTime.now(ZoneOffset.UTC));
            if (updated > 0) {
                log.debug("PriorityScoreRefreshJob đã cập nhật lại priority_score cho {} mục hàng chờ", updated);
            }
        } catch (RuntimeException ex) {
            log.error("Lỗi không mong muốn khi chạy PriorityScoreRefreshJob", ex);
        }
    }

    public int refreshAgingScores(OffsetDateTime now) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        PolicySnapshot policy = policyConfig.getActivePolicy();
        long ageCapMinutes = resolveAgeCapMinutes(policy);
        long lookbackMinutes = ageCapMinutes + resolveAgeWindowBufferMinutes();
        OffsetDateTime cutoff = effectiveNow.minusMinutes(lookbackMinutes);
        int batchSize = resolveBatchSize();

        int totalUpdated = 0;
        totalUpdated += executeInShortTx(() -> refreshPosts(effectiveNow, cutoff, batchSize, policy));
        totalUpdated += executeInShortTx(() -> refreshComments(effectiveNow, cutoff, batchSize, policy));
        totalUpdated += executeInShortTx(() -> refreshDirectMessages(effectiveNow, cutoff, batchSize, policy));
        totalUpdated += executeInShortTx(() -> refreshUsers(effectiveNow, cutoff, batchSize, policy));
        totalUpdated += executeInShortTx(() -> refreshGroups(effectiveNow, cutoff, batchSize, policy));
        return totalUpdated;
    }

    private int refreshPosts(OffsetDateTime now, OffsetDateTime cutoff, int batchSize, PolicySnapshot policy) {
        List<ContentAgingRow> rows = jdbcTemplate.query(
                SQL_FIND_AGING_POSTS,
                (rs, rowNum) -> new ContentAgingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getString("risk_tier"),
                        rs.getLong("view_count"),
                        rs.getDouble("priority_score"),
                        toUtcOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                Timestamp.from(cutoff.toInstant()),
                batchSize
        );
        int updated = 0;
        for (ContentAgingRow row : rows) {
            OpenReportMetrics metrics = priorityScoreService.loadOpenReportMetrics(EntityType.POST, row.id(), now, policy);
            double newScore = priorityScoreService.computePriorityScore(
                    priorityScoreService.resolveContentTierWeight(row.riskTier(), row.reviewStatus(), policy),
                    metrics.effectiveReportCount(),
                    row.viewCount(),
                    row.createdAt(),
                    now,
                    policy
            );
            if (Math.abs(newScore - row.currentScore()) >= SCORE_EPSILON) {
                if (jdbcTemplate.update(SQL_UPDATE_POST_SCORE, newScore, row.id()) > 0) {
                    updated++;
                }
            }
        }
        return updated;
    }

    private int refreshComments(OffsetDateTime now, OffsetDateTime cutoff, int batchSize, PolicySnapshot policy) {
        List<ContentAgingRow> rows = jdbcTemplate.query(
                SQL_FIND_AGING_COMMENTS,
                (rs, rowNum) -> new ContentAgingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getString("risk_tier"),
                        rs.getLong("view_count"),
                        rs.getDouble("priority_score"),
                        toUtcOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                Timestamp.from(cutoff.toInstant()),
                batchSize
        );
        int updated = 0;
        for (ContentAgingRow row : rows) {
            OpenReportMetrics metrics = priorityScoreService.loadOpenReportMetrics(EntityType.COMMENT, row.id(), now, policy);
            double newScore = priorityScoreService.computePriorityScore(
                    priorityScoreService.resolveContentTierWeight(row.riskTier(), row.reviewStatus(), policy),
                    metrics.effectiveReportCount(),
                    row.viewCount(),
                    row.createdAt(),
                    now,
                    policy
            );
            if (Math.abs(newScore - row.currentScore()) >= SCORE_EPSILON) {
                if (jdbcTemplate.update(SQL_UPDATE_COMMENT_SCORE, newScore, row.id()) > 0) {
                    updated++;
                }
            }
        }
        return updated;
    }

    private int refreshDirectMessages(OffsetDateTime now, OffsetDateTime cutoff, int batchSize, PolicySnapshot policy) {
        List<ContentAgingRow> rows = jdbcTemplate.query(
                SQL_FIND_AGING_DIRECT_MESSAGES,
                (rs, rowNum) -> new ContentAgingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getString("risk_tier"),
                        0L,
                        rs.getDouble("priority_score"),
                        toUtcOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                Timestamp.from(cutoff.toInstant()),
                batchSize
        );
        int updated = 0;
        for (ContentAgingRow row : rows) {
            OpenReportMetrics metrics = priorityScoreService.loadOpenReportMetrics(
                    EntityType.DIRECT_MESSAGE,
                    row.id(),
                    now,
                    policy
            );
            OffsetDateTime ageAnchor = metrics.earliestOpenReportCreatedAt() != null
                    ? metrics.earliestOpenReportCreatedAt()
                    : row.createdAt();
            double newScore = priorityScoreService.computePriorityScore(
                    priorityScoreService.resolveContentTierWeight(row.riskTier(), row.reviewStatus(), policy),
                    metrics.effectiveReportCount(),
                    0L,
                    ageAnchor,
                    now,
                    policy
            );
            if (Math.abs(newScore - row.currentScore()) >= SCORE_EPSILON) {
                if (jdbcTemplate.update(SQL_UPDATE_DM_SCORE, newScore, row.id()) > 0) {
                    updated++;
                }
            }
        }
        return updated;
    }

    private int refreshUsers(OffsetDateTime now, OffsetDateTime cutoff, int batchSize, PolicySnapshot policy) {
        Timestamp cutoffTs = Timestamp.from(cutoff.toInstant());
        List<EntityAgingRow> rows = jdbcTemplate.query(
                SQL_FIND_AGING_USERS,
                (rs, rowNum) -> new EntityAgingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getDouble("priority_score")
                ),
                cutoffTs,
                batchSize
        );
        int updated = 0;
        for (EntityAgingRow row : rows) {
            OpenReportMetrics metrics = priorityScoreService.loadOpenReportMetrics(EntityType.USER, row.id(), now, policy);
            if (metrics.earliestOpenReportCreatedAt() == null) {
                continue;
            }
            double computedScore = priorityScoreService.computePriorityScore(
                    policy.userReportedTierWeight(),
                    metrics.effectiveReportCount(),
                    0L,
                    metrics.earliestOpenReportCreatedAt(),
                    now,
                    policy
            );
            // Luôn bảo toàn điểm cộng gom ca spam Lớp 4 kể cả khi USER đã có báo cáo OPEN
            double effectiveScore = Math.max(row.currentScore(), computedScore);
            if (Math.abs(effectiveScore - row.currentScore()) >= SCORE_EPSILON) {
                if (jdbcTemplate.update(SQL_UPDATE_USER_SCORE, effectiveScore, row.id()) > 0) {
                    updated++;
                }
            }
        }
        return updated;
    }

    private int refreshGroups(OffsetDateTime now, OffsetDateTime cutoff, int batchSize, PolicySnapshot policy) {
        Timestamp cutoffTs = Timestamp.from(cutoff.toInstant());
        List<EntityAgingRow> rows = jdbcTemplate.query(
                SQL_FIND_AGING_GROUPS,
                (rs, rowNum) -> new EntityAgingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getDouble("priority_score")
                ),
                cutoffTs,
                batchSize
        );
        int updated = 0;
        for (EntityAgingRow row : rows) {
            OpenReportMetrics metrics = priorityScoreService.loadOpenReportMetrics(EntityType.GROUP, row.id(), now, policy);
            if (metrics.earliestOpenReportCreatedAt() == null) {
                continue;
            }
            double tierWeight = ReviewStatus.APPEALED.name().equals(row.reviewStatus())
                    ? policy.appealedTierWeight()
                    : policy.groupReportedTierWeight();
            double newScore = priorityScoreService.computePriorityScore(
                    tierWeight,
                    metrics.effectiveReportCount(),
                    0L,
                    metrics.earliestOpenReportCreatedAt(),
                    now,
                    policy
            );
            if (Math.abs(newScore - row.currentScore()) >= SCORE_EPSILON) {
                if (jdbcTemplate.update(SQL_UPDATE_GROUP_SCORE, newScore, row.id()) > 0) {
                    updated++;
                }
            }
        }
        return updated;
    }

    private int executeInShortTx(java.util.function.IntSupplier action) {
        Integer result = transactionTemplate.execute(status -> action.getAsInt());
        return result != null ? result : 0;
    }

    private boolean isRefreshEnabled() {
        return properties.policy() != null && properties.policy().priorityRefreshEnabled();
    }

    private int resolveBatchSize() {
        return properties.policy() != null && properties.policy().priorityRefreshBatchSize() > 0
                ? properties.policy().priorityRefreshBatchSize()
                : DEFAULT_BATCH_SIZE;
    }

    private long resolveAgeWindowBufferMinutes() {
        long delayMs = properties.policy() != null && properties.policy().priorityRefreshDelayMs() > 0
                ? properties.policy().priorityRefreshDelayMs()
                : DEFAULT_REFRESH_DELAY_MS;
        long delayMinutes = Math.max(1L, Math.ceilDiv(delayMs, 60_000L));
        return Math.max(MIN_AGE_WINDOW_BUFFER_MINUTES, delayMinutes * 3L);
    }

    private static long resolveAgeCapMinutes(PolicySnapshot policy) {
        if (policy.agePerMinute() <= 0.0 || policy.maxAgeScore() <= 0.0) {
            return 100L;
        }
        return Math.max(1L, Math.round(policy.maxAgeScore() / policy.agePerMinute()));
    }

    private static OffsetDateTime toUtcOffsetDateTime(Timestamp timestamp) {
        return timestamp == null ? null : Instant.ofEpochMilli(timestamp.getTime()).atOffset(ZoneOffset.UTC);
    }
}
