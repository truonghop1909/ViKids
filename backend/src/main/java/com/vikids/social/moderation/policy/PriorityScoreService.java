package com.vikids.social.moderation.policy;

import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.moderation.policy.PolicyConfig.PolicySnapshot;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserEntity;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

// Tính và cập nhật điểm ưu tiên hàng chờ theo tác động (docs/02 Mục 5.2) kèm Lớp 5 chống Report Flood & False Report (RULE-S06):
// priority_score = W_tier + min(25 * effective_report_count, 100) + (10 * log2(view_count + 1)) + min(age_minutes * 0.2, 20)
@Service
public class PriorityScoreService {

    private static final long FALSE_REPORT_WINDOW_SECONDS = Duration.ofHours(24).toSeconds();

    private static final String SQL_OPEN_REPORTS_WITH_REPORTER = """
            SELECT r.reporter_id,
                   u.created_at AS reporter_created_at,
                   r.created_at AS report_created_at
            FROM reports r
            JOIN users u ON u.id = r.reporter_id
            WHERE r.entity_type = ?
              AND r.entity_id = ?
              AND r.status = 'OPEN'
            ORDER BY r.created_at ASC
            """;

    private static final String SQL_POST_PRIORITY_INPUT = """
            SELECT review_status, risk_tier, view_count, created_at
            FROM posts
            WHERE id = ?
            """;

    private static final String SQL_UPDATE_POST_PRIORITY = """
            UPDATE posts
            SET priority_score = ?
            WHERE id = ?
              AND review_status IN ('QUEUED', 'UNDER_REVIEW', 'APPEALED')
            """;

    private static final String SQL_QUEUED_COMMENTS_FOR_POST = """
            SELECT id, review_status, risk_tier, created_at
            FROM comments
            WHERE post_id = ?
              AND review_status IN ('QUEUED', 'UNDER_REVIEW', 'APPEALED')
            """;

    private static final String SQL_UPDATE_COMMENT_PRIORITY = """
            UPDATE comments
            SET priority_score = ?
            WHERE id = ?
              AND review_status IN ('QUEUED', 'UNDER_REVIEW', 'APPEALED')
            """;

    public record FalseReportWindowCounter(int count, long resetAtEpochSeconds) {}

    public record OpenReportMetrics(int effectiveReportCount, OffsetDateTime earliestOpenReportCreatedAt) {}

    private record PostPriorityRow(String reviewStatus, String riskTier, long viewCount, OffsetDateTime createdAt) {}

    private record CommentPriorityRow(UUID id, String reviewStatus, String riskTier, OffsetDateTime createdAt) {}

    private final PolicyConfig policyConfig;
    private final PostRepository postRepository;
    private final CacheManager cacheManager;
    private final JdbcTemplate jdbcTemplate;

    public PriorityScoreService(
            PolicyConfig policyConfig,
            PostRepository postRepository,
            CacheManager cacheManager,
            JdbcTemplate jdbcTemplate
    ) {
        this.policyConfig = Objects.requireNonNull(policyConfig, "policyConfig không được null");
        this.postRepository = Objects.requireNonNull(postRepository, "postRepository không được null");
        this.cacheManager = Objects.requireNonNull(cacheManager, "cacheManager không được null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate không được null");
    }

    // =========================================================================
    // Recalculate API cho đủ 5 loại thực thể (POST, COMMENT, DIRECT_MESSAGE, USER, GROUP)
    // =========================================================================

    public double recalculateForPost(PostEntity post) {
        return recalculateForPost(post, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public double recalculateForPost(PostEntity post, OffsetDateTime now) {
        Objects.requireNonNull(post, "post không được null");
        OffsetDateTime effectiveNow = resolveNow(now);
        if (!isQueueActiveReviewStatus(post.getReviewStatus())) {
            post.setPriorityScore(0.0);
            return 0.0;
        }
        PolicySnapshot policy = policyConfig.getActivePolicy();
        OpenReportMetrics metrics = loadOpenReportMetrics(EntityType.POST, post.getId(), effectiveNow, policy);
        double tierWeight = resolveContentTierWeight(post.getRiskTier(), post.getReviewStatus(), policy);
        double score = computePriorityScore(
                tierWeight,
                metrics.effectiveReportCount(),
                post.getViewCount(),
                post.getCreatedAt(),
                effectiveNow,
                policy
        );
        post.setPriorityScore(score);
        return score;
    }

    public double recalculateForComment(CommentEntity comment) {
        return recalculateForComment(comment, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public double recalculateForComment(CommentEntity comment, OffsetDateTime now) {
        Objects.requireNonNull(comment, "comment không được null");
        OffsetDateTime effectiveNow = resolveNow(now);
        if (!isQueueActiveReviewStatus(comment.getReviewStatus())) {
            comment.setPriorityScore(0.0);
            return 0.0;
        }
        PolicySnapshot policy = policyConfig.getActivePolicy();
        // Bình luận kế thừa posts.view_count của bài viết cha (docs/02 Mục 5.2)
        long parentViewCount = postRepository.findViewCountById(comment.getPostId()).orElse(0L);
        OpenReportMetrics metrics = loadOpenReportMetrics(EntityType.COMMENT, comment.getId(), effectiveNow, policy);
        double tierWeight = resolveContentTierWeight(comment.getRiskTier(), comment.getReviewStatus(), policy);
        double score = computePriorityScore(
                tierWeight,
                metrics.effectiveReportCount(),
                parentViewCount,
                comment.getCreatedAt(),
                effectiveNow,
                policy
        );
        comment.setPriorityScore(score);
        return score;
    }

    public double recalculateForDirectMessage(DirectMessageEntity message) {
        return recalculateForDirectMessage(message, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public double recalculateForDirectMessage(DirectMessageEntity message, OffsetDateTime now) {
        Objects.requireNonNull(message, "message không được null");
        OffsetDateTime effectiveNow = resolveNow(now);
        if (!isQueueActiveReviewStatus(message.getReviewStatus())) {
            message.setPriorityScore(0.0);
            return 0.0;
        }
        PolicySnapshot policy = policyConfig.getActivePolicy();
        OpenReportMetrics metrics = loadOpenReportMetrics(EntityType.DIRECT_MESSAGE, message.getId(), effectiveNow, policy);
        double tierWeight = resolveContentTierWeight(message.getRiskTier(), message.getReviewStatus(), policy);
        // DIRECT_MESSAGE dùng view_count = 0 và mốc tuổi COALESCE(MIN(open reports.created_at), dm.created_at)
        OffsetDateTime ageAnchor = metrics.earliestOpenReportCreatedAt() != null
                ? metrics.earliestOpenReportCreatedAt()
                : message.getCreatedAt();
        double score = computePriorityScore(
                tierWeight,
                metrics.effectiveReportCount(),
                0L,
                ageAnchor,
                effectiveNow,
                policy
        );
        message.setPriorityScore(score);
        return score;
    }

    public double recalculateForUser(UserEntity user) {
        return recalculateForUser(user, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public double recalculateForUser(UserEntity user, OffsetDateTime now) {
        Objects.requireNonNull(user, "user không được null");
        OffsetDateTime effectiveNow = resolveNow(now);
        if (!isUserQueueActiveReviewStatus(user.getReviewStatus())) {
            user.setPriorityScore(0.0);
            return 0.0;
        }
        PolicySnapshot policy = policyConfig.getActivePolicy();
        OpenReportMetrics metrics = loadOpenReportMetrics(EntityType.USER, user.getId(), effectiveNow, policy);
        // USER không hỗ trợ bảng appeals: W_tier = 25, view_count = 0, mốc tuổi COALESCE(MIN(open reports.created_at), NOW())
        // Tuyệt đối không dùng users.created_at để tránh thổi phồng tuổi chờ cho tài khoản lập từ lâu (docs/02 Mục 5.2)
        OffsetDateTime ageAnchor = metrics.earliestOpenReportCreatedAt() != null
                ? metrics.earliestOpenReportCreatedAt()
                : effectiveNow;
        double score = computePriorityScore(
                policy.userReportedTierWeight(),
                metrics.effectiveReportCount(),
                0L,
                ageAnchor,
                effectiveNow,
                policy
        );
        user.setPriorityScore(score);
        return score;
    }

    public double recalculateForGroup(GroupEntity group) {
        return recalculateForGroup(group, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public double recalculateForGroup(GroupEntity group, OffsetDateTime now) {
        Objects.requireNonNull(group, "group không được null");
        OffsetDateTime effectiveNow = resolveNow(now);
        if (!isQueueActiveReviewStatus(group.getReviewStatus())) {
            group.setPriorityScore(0.0);
            return 0.0;
        }
        PolicySnapshot policy = policyConfig.getActivePolicy();
        OpenReportMetrics metrics = loadOpenReportMetrics(EntityType.GROUP, group.getId(), effectiveNow, policy);
        double tierWeight = ReviewStatus.APPEALED.name().equals(group.getReviewStatus())
                ? policy.appealedTierWeight()
                : policy.groupReportedTierWeight();
        // GROUP dùng view_count = 0 và mốc tuổi COALESCE(MIN(open reports.created_at), NOW()), tuyệt đối không dùng groups.created_at
        OffsetDateTime ageAnchor = metrics.earliestOpenReportCreatedAt() != null
                ? metrics.earliestOpenReportCreatedAt()
                : effectiveNow;
        double score = computePriorityScore(
                tierWeight,
                metrics.effectiveReportCount(),
                0L,
                ageAnchor,
                effectiveNow,
                policy
        );
        group.setPriorityScore(score);
        return score;
    }

    // Nối vào POST /api/v1/posts/{postId}/view: cập nhật priority_score khi view_count tăng
    // cho bài viết (nếu đang trong hàng chờ) và mọi bình luận con đang trong hàng chờ (kế thừa posts.view_count),
    // đồng thời trả về view_count mới nhất vừa đọc để PostService tái sử dụng trực tiếp
    @Transactional
    public OptionalLong recalculateForPostId(UUID postId) {
        return recalculateForPostId(postId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    @Transactional
    public OptionalLong recalculateForPostId(UUID postId, OffsetDateTime now) {
        if (postId == null) {
            return OptionalLong.empty();
        }
        OffsetDateTime effectiveNow = resolveNow(now);
        List<PostPriorityRow> postRows = jdbcTemplate.query(
                SQL_POST_PRIORITY_INPUT,
                (rs, rowNum) -> new PostPriorityRow(
                        rs.getString("review_status"),
                        rs.getString("risk_tier"),
                        rs.getLong("view_count"),
                        toUtcOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                postId
        );
        if (postRows.isEmpty()) {
            return OptionalLong.empty();
        }

        PostPriorityRow postRow = postRows.getFirst();
        PolicySnapshot policy = policyConfig.getActivePolicy();

        if (isQueueActiveReviewStatus(postRow.reviewStatus())) {
            OpenReportMetrics postMetrics = loadOpenReportMetrics(EntityType.POST, postId, effectiveNow, policy);
            double postScore = computePriorityScore(
                    resolveContentTierWeight(postRow.riskTier(), postRow.reviewStatus(), policy),
                    postMetrics.effectiveReportCount(),
                    postRow.viewCount(),
                    postRow.createdAt(),
                    effectiveNow,
                    policy
            );
            jdbcTemplate.update(SQL_UPDATE_POST_PRIORITY, postScore, postId);
        }

        List<CommentPriorityRow> queuedComments = jdbcTemplate.query(
                SQL_QUEUED_COMMENTS_FOR_POST,
                (rs, rowNum) -> new CommentPriorityRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("review_status"),
                        rs.getString("risk_tier"),
                        toUtcOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                postId
        );
        for (CommentPriorityRow commentRow : queuedComments) {
            OpenReportMetrics commentMetrics = loadOpenReportMetrics(
                    EntityType.COMMENT,
                    commentRow.id(),
                    effectiveNow,
                    policy
            );
            double commentScore = computePriorityScore(
                    resolveContentTierWeight(commentRow.riskTier(), commentRow.reviewStatus(), policy),
                    commentMetrics.effectiveReportCount(),
                    postRow.viewCount(),
                    commentRow.createdAt(),
                    effectiveNow,
                    policy
            );
            jdbcTemplate.update(SQL_UPDATE_COMMENT_PRIORITY, commentScore, commentRow.id());
        }
        return OptionalLong.of(postRow.viewCount());
    }

    // =========================================================================
    // Lớp 5: Tính effective_report_count & theo dõi False Report trên Spring Cache (24h)
    // =========================================================================

    public OpenReportMetrics loadOpenReportMetrics(
            EntityType entityType,
            UUID entityId,
            OffsetDateTime now,
            PolicySnapshot policy
    ) {
        OffsetDateTime effectiveNow = resolveNow(now);
        PolicySnapshot effectivePolicy = policy != null ? policy : policyConfig.getActivePolicy();
        int minAccountAgeHours = effectivePolicy.minReporterAccountAgeHours();
        OffsetDateTime accountAgeCutoff = minAccountAgeHours > 0
                ? effectiveNow.minusHours(minAccountAgeHours)
                : null;

        Set<UUID> eligibleReporters = new HashSet<>();
        OffsetDateTime[] earliestHolder = new OffsetDateTime[1];

        jdbcTemplate.query(
                SQL_OPEN_REPORTS_WITH_REPORTER,
                rs -> {
                    UUID reporterId = rs.getObject("reporter_id", UUID.class);
                    OffsetDateTime reporterCreatedAt = toUtcOffsetDateTime(rs.getTimestamp("reporter_created_at"));
                    OffsetDateTime reportCreatedAt = toUtcOffsetDateTime(rs.getTimestamp("report_created_at"));

                    if (earliestHolder[0] == null
                            || (reportCreatedAt != null && reportCreatedAt.isBefore(earliestHolder[0]))) {
                        earliestHolder[0] = reportCreatedAt;
                    }

                    if (reporterId == null) {
                        return;
                    }
                    // Lọc reporter chưa đủ tuổi tài khoản tối thiểu (Lớp 5 chống nick clone)
                    if (accountAgeCutoff != null
                            && (reporterCreatedAt == null || reporterCreatedAt.isAfter(accountAgeCutoff))) {
                        return;
                    }
                    // Lọc reporter bị hạ trọng số 0 do báo cáo sai >= 5 lần trong 24h (Lớp 5)
                    if (isFalseReporterPenalized(reporterId, effectiveNow)) {
                        return;
                    }
                    eligibleReporters.add(reporterId);
                },
                entityType.name(),
                entityId
        );

        return new OpenReportMetrics(eligibleReporters.size(), earliestHolder[0]);
    }

    public int recordFalseReport(UUID reporterId) {
        return recordFalseReport(reporterId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    @SuppressWarnings("unchecked")
    public int recordFalseReport(UUID reporterId, OffsetDateTime now) {
        if (reporterId == null) {
            return 0;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_FALSE_REPORTS);
        if (cache == null) {
            return 0;
        }
        long nowEpoch = resolveNow(now).toEpochSecond();
        String key = falseReportCacheKey(reporterId);
        int[] updatedCount = new int[1];

        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache).asMap().compute(key, (k, existing) -> {
                FalseReportWindowCounter current = existing instanceof FalseReportWindowCounter c ? c : null;
                if (current == null || current.resetAtEpochSeconds() <= nowEpoch) {
                    updatedCount[0] = 1;
                    return new FalseReportWindowCounter(1, nowEpoch + FALSE_REPORT_WINDOW_SECONDS);
                }
                int next = current.count() + 1;
                updatedCount[0] = next;
                return new FalseReportWindowCounter(next, current.resetAtEpochSeconds());
            });
            return updatedCount[0];
        }

        FalseReportWindowCounter current = cache.get(key, FalseReportWindowCounter.class);
        if (current == null || current.resetAtEpochSeconds() <= nowEpoch) {
            cache.put(key, new FalseReportWindowCounter(1, nowEpoch + FALSE_REPORT_WINDOW_SECONDS));
            return 1;
        }
        int next = current.count() + 1;
        cache.put(key, new FalseReportWindowCounter(next, current.resetAtEpochSeconds()));
        return next;
    }

    public boolean isFalseReporterPenalized(UUID reporterId) {
        return isFalseReporterPenalized(reporterId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public boolean isFalseReporterPenalized(UUID reporterId, OffsetDateTime now) {
        if (reporterId == null) {
            return false;
        }
        return getFalseReportCount(reporterId, now) >= policyConfig.getFalseReportThreshold();
    }

    public int getFalseReportCount(UUID reporterId, OffsetDateTime now) {
        if (reporterId == null) {
            return 0;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_FALSE_REPORTS);
        if (cache == null) {
            return 0;
        }
        long nowEpoch = resolveNow(now).toEpochSecond();
        FalseReportWindowCounter current = cache.get(falseReportCacheKey(reporterId), FalseReportWindowCounter.class);
        if (current == null || current.resetAtEpochSeconds() <= nowEpoch) {
            return 0;
        }
        return current.count();
    }

    // =========================================================================
    // Công thức thuần (dùng chung cho PriorityScoreService & PriorityScoreRefreshJob)
    // =========================================================================

    public double computePriorityScore(
            double tierWeight,
            int effectiveReportCount,
            long viewCount,
            OffsetDateTime ageAnchor,
            OffsetDateTime now,
            PolicySnapshot policy
    ) {
        PolicySnapshot effectivePolicy = policy != null ? policy : policyConfig.getActivePolicy();
        double safeTierWeight = Math.max(0.0, tierWeight);
        double reportScore = Math.min(
                effectivePolicy.reportUnitWeight() * Math.max(effectiveReportCount, 0),
                effectivePolicy.maxReportScore()
        );
        double viewScore = effectivePolicy.viewLogWeight()
                * (Math.log(Math.max(viewCount, 0L) + 1.0) / Math.log(2.0));
        double ageMinutes = 0.0;
        if (ageAnchor != null && now != null && now.isAfter(ageAnchor)) {
            ageMinutes = Duration.between(ageAnchor, now).toMillis() / 60_000.0;
        }
        double ageScore = Math.min(ageMinutes * effectivePolicy.agePerMinute(), effectivePolicy.maxAgeScore());
        return safeTierWeight + reportScore + viewScore + ageScore;
    }

    public double resolveContentTierWeight(String riskTier, String reviewStatus, PolicySnapshot policy) {
        PolicySnapshot effectivePolicy = policy != null ? policy : policyConfig.getActivePolicy();
        double baseWeight = effectivePolicy.tierWeight(parseRiskTier(riskTier));
        if (ReviewStatus.APPEALED.name().equals(reviewStatus)) {
            return Math.max(baseWeight, effectivePolicy.appealedTierWeight());
        }
        return baseWeight;
    }

    public static boolean isQueueActiveReviewStatus(String reviewStatus) {
        return ReviewStatus.QUEUED.name().equals(reviewStatus)
                || ReviewStatus.UNDER_REVIEW.name().equals(reviewStatus)
                || ReviewStatus.APPEALED.name().equals(reviewStatus);
    }

    public static boolean isUserQueueActiveReviewStatus(String reviewStatus) {
        return ReviewStatus.QUEUED.name().equals(reviewStatus)
                || ReviewStatus.UNDER_REVIEW.name().equals(reviewStatus);
    }

    private static RiskTier parseRiskTier(String raw) {
        if (raw == null || raw.isBlank()) {
            return RiskTier.UNKNOWN;
        }
        try {
            return RiskTier.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return RiskTier.UNKNOWN;
        }
    }

    private static String falseReportCacheKey(UUID reporterId) {
        return "false_report:" + reporterId;
    }

    private static OffsetDateTime resolveNow(OffsetDateTime now) {
        return now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
    }

    private static OffsetDateTime toUtcOffsetDateTime(Timestamp timestamp) {
        return timestamp == null ? null : Instant.ofEpochMilli(timestamp.getTime()).atOffset(ZoneOffset.UTC);
    }
}
