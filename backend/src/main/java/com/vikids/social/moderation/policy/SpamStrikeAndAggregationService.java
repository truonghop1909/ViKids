package com.vikids.social.moderation.policy;

import com.vikids.social.audit.AuditService;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.RateLimitFilter;
import com.vikids.social.moderation.policy.PolicyConfig.PolicySnapshot;
import com.vikids.social.moderation.service.ModerationAutoAssignService;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedSsePayload;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

// Chống spam Lớp 3 (Strike Cooldown trong Spring Cache) & Lớp 4 (Gom ca >= 5 mục QUEUED về thực thể USER) (RULE-S06 / docs/02 Mục 5.3)
@Service
public class SpamStrikeAndAggregationService {

    public static final String EVENT_USER_ESCALATED_STRIKE = "USER_ESCALATED_STRIKE_THRESHOLD";
    public static final String EVENT_USER_ESCALATED_SPAM_QUEUE = "USER_ESCALATED_SPAM_QUEUE";
    private static final Logger log = LoggerFactory.getLogger(SpamStrikeAndAggregationService.class);
    private static final String SYSTEM_ACTOR_ROLE = "SYSTEM";
    private static final double SCORE_EPSILON = 1e-6;
    private static final double SPAM_BOOST_STEP = 5.0;
    private static final double MAX_SPAM_BOOST = 20.0;

    private static final String SQL_COUNT_USER_QUEUED_CONTENT = """
            SELECT (
                (SELECT COUNT(*) FROM posts WHERE author_id = ? AND review_status = 'QUEUED')
                + (SELECT COUNT(*) FROM comments WHERE author_id = ? AND review_status = 'QUEUED')
                + (SELECT COUNT(*) FROM direct_messages WHERE sender_id = ? AND review_status = 'QUEUED')
            )
            """;

    public record StrikeResult(
            UUID userId,
            int strikesInShortWindow,
            int strikesInLongWindow,
            int cooldownAppliedMinutes,
            boolean escalatedUserToQueue,
            double userPriorityScore
    ) {}

    public record SpamAggregationResult(
            UUID userId,
            int queuedContentCount,
            boolean escalatedUserToQueue,
            double userPriorityScore
    ) {}

    private record StrikeWindowSnapshot(int shortCount, int longCount) {}

    private final PolicyConfig policyConfig;
    private final CacheManager cacheManager;
    private final RateLimitFilter rateLimitFilter;
    private final UserRepository userRepository;
    private final PriorityScoreService priorityScoreService;
    private final AuditService auditService;
    private final ModerationAutoAssignService moderationAutoAssignService;
    private final ModerationRealtimeEventPublisher realtimeEventPublisher;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public SpamStrikeAndAggregationService(
            PolicyConfig policyConfig,
            CacheManager cacheManager,
            RateLimitFilter rateLimitFilter,
            UserRepository userRepository,
            PriorityScoreService priorityScoreService,
            AuditService auditService,
            ModerationAutoAssignService moderationAutoAssignService,
            ModerationRealtimeEventPublisher realtimeEventPublisher,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.policyConfig = Objects.requireNonNull(policyConfig, "policyConfig không được null");
        this.cacheManager = Objects.requireNonNull(cacheManager, "cacheManager không được null");
        this.rateLimitFilter = Objects.requireNonNull(rateLimitFilter, "rateLimitFilter không được null");
        this.userRepository = Objects.requireNonNull(userRepository, "userRepository không được null");
        this.priorityScoreService = Objects.requireNonNull(priorityScoreService, "priorityScoreService không được null");
        this.auditService = Objects.requireNonNull(auditService, "auditService không được null");
        this.moderationAutoAssignService = Objects.requireNonNull(
                moderationAutoAssignService,
                "moderationAutoAssignService không được null"
        );
        this.realtimeEventPublisher = Objects.requireNonNull(
                realtimeEventPublisher,
                "realtimeEventPublisher không được null"
        );
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate không được null");
        this.transactionTemplate = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager không được null")
        );
        // Bắt buộc REQUIRES_NEW vì Lớp 3 & Lớp 4 thường được kích hoạt trong TransactionSynchronization.afterCommit()
        // sau khi Pha 3 đã commit — nếu dùng REQUIRED sẽ tham gia TX đã đóng và gây TransactionRequiredException
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // =========================================================================
    // Lớp 3 — Strike Cooldown trên Spring Cache (3/30p -> 15p; 5/24h -> 2h + QUEUED USER)
    // =========================================================================

    public StrikeResult recordStrike(UUID userId) {
        return recordStrike(userId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public StrikeResult recordStrike(UUID userId, OffsetDateTime now) {
        if (userId == null) {
            return new StrikeResult(null, 0, 0, 0, false, 0.0);
        }
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        PolicySnapshot policy = policyConfig.getActivePolicy();

        StrikeWindowSnapshot counts = appendStrikeTimestampAtomically(userId, effectiveNow, policy);

        if (counts.longCount() >= policy.strikeLongThreshold()) {
            int cooldownMinutes = policy.cooldownLongMinutes();
            rateLimitFilter.setUserCooldown(userId, Duration.ofMinutes(cooldownMinutes));
            EscalationOutcome outcome = escalateUserForStrikeThreshold(
                    userId,
                    counts.shortCount(),
                    counts.longCount(),
                    cooldownMinutes,
                    effectiveNow,
                    policy
            );
            return new StrikeResult(
                    userId,
                    counts.shortCount(),
                    counts.longCount(),
                    cooldownMinutes,
                    outcome.escalated(),
                    outcome.priorityScore()
            );
        }

        if (counts.shortCount() >= policy.strikeShortThreshold()) {
            int cooldownMinutes = policy.cooldownShortMinutes();
            rateLimitFilter.setUserCooldown(userId, Duration.ofMinutes(cooldownMinutes));
            return new StrikeResult(
                    userId,
                    counts.shortCount(),
                    counts.longCount(),
                    cooldownMinutes,
                    false,
                    0.0
            );
        }

        return new StrikeResult(userId, counts.shortCount(), counts.longCount(), 0, false, 0.0);
    }

    // =========================================================================
    // Lớp 4 — Gom ca spam về thực thể USER khi >= 5 mục nội dung đang QUEUED cùng lúc
    // =========================================================================

    public SpamAggregationResult checkAndAggregateSpamUser(UUID userId) {
        return checkAndAggregateSpamUser(userId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    public SpamAggregationResult checkAndAggregateSpamUser(UUID userId, OffsetDateTime now) {
        if (userId == null) {
            return new SpamAggregationResult(null, 0, false, 0.0);
        }
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        PolicySnapshot policy = policyConfig.getActivePolicy();

        Integer rawCount = jdbcTemplate.queryForObject(
                SQL_COUNT_USER_QUEUED_CONTENT,
                Integer.class,
                userId,
                userId,
                userId
        );
        int totalQueued = rawCount != null ? rawCount : 0;
        if (totalQueued < policy.spamQueueAggregationThreshold()) {
            return new SpamAggregationResult(userId, totalQueued, false, 0.0);
        }

        EscalationOutcome outcome = escalateUserForSpamQueue(userId, totalQueued, effectiveNow, policy);
        return new SpamAggregationResult(userId, totalQueued, outcome.escalated(), outcome.priorityScore());
    }

    // =========================================================================
    // Internal transactional escalation & atomic Caffeine strike tracking
    // =========================================================================

    private record EscalationOutcome(boolean escalated, double priorityScore) {}

    private EscalationOutcome escalateUserForStrikeThreshold(
            UUID userId,
            int strikesShortWindow,
            int strikesLongWindow,
            int cooldownMinutes,
            OffsetDateTime now,
            PolicySnapshot policy
    ) {
        EscalationOutcome outcome = transactionTemplate.execute(status -> {
            Optional<UserEntity> userOpt = userRepository.findByIdForUpdate(userId);
            if (userOpt.isEmpty()) {
                return new EscalationOutcome(false, 0.0);
            }
            UserEntity user = userOpt.get();
            if (!UserStatus.ACTIVE.name().equals(user.getStatus())) {
                return new EscalationOutcome(false, user.getPriorityScore());
            }

            String previousReviewStatus = user.getReviewStatus();
            // Nếu tài khoản đang được Moderator thẩm định (UNDER_REVIEW), không ghi đè/không spam audit_logs/không gọi lại tryAutoAssign
            if (ReviewStatus.UNDER_REVIEW.name().equals(previousReviewStatus)) {
                return new EscalationOutcome(false, user.getPriorityScore());
            }

            boolean wasQueued = ReviewStatus.QUEUED.name().equals(previousReviewStatus);
            double existingScore = user.getPriorityScore();

            user.setReviewStatus(ReviewStatus.QUEUED.name());
            double computedScore = priorityScoreService.recalculateForUser(user, now);
            // Bảo toàn điểm cộng ưu tiên đã có (ví dụ Lớp 4) nếu USER đã nằm trong QUEUED
            double finalScore = wasQueued ? Math.max(existingScore, computedScore) : computedScore;
            user.setPriorityScore(finalScore);

            boolean newlyQueued = !wasQueued;
            boolean scoreChanged = Math.abs(finalScore - existingScore) >= SCORE_EPSILON;
            boolean firstStrikeThresholdCrossing = strikesLongWindow == policy.strikeLongThreshold();
            if (!newlyQueued && !scoreChanged && !firstStrikeThresholdCrossing) {
                return new EscalationOutcome(false, finalScore);
            }

            if (newlyQueued || scoreChanged) {
                userRepository.save(user);
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("strikesShortWindow", strikesShortWindow);
            details.put("strikesLongWindow", strikesLongWindow);
            details.put("cooldownMinutes", cooldownMinutes);
            details.put("previousReviewStatus", previousReviewStatus);
            details.put("reviewStatus", user.getReviewStatus());
            details.put("priorityScore", finalScore);

            auditService.record(
                    EntityType.USER.name(),
                    userId,
                    0,
                    null,
                    null,
                    SYSTEM_ACTOR_ROLE,
                    EVENT_USER_ESCALATED_STRIKE,
                    "Tài khoản vi phạm liên tiếp " + strikesLongWindow + " lần trong "
                            + policy.strikeLongWindowHours() + " giờ; áp dụng cooldown " + cooldownMinutes
                            + " phút và đẩy lên hàng chờ kiểm duyệt",
                    null,
                    null,
                    policy.policyVersion(),
                    details
            );

            if (newlyQueued || scoreChanged) {
                realtimeEventPublisher.publishQueueItemUpdated(new QueueItemUpdatedSsePayload(
                        EntityType.USER.name(),
                        userId,
                        ReviewStatus.QUEUED.name(),
                        null,
                        finalScore,
                        null,
                        now
                ));
                triggerAutoAssignAfterCommit(userId, finalScore);
            }
            return new EscalationOutcome(true, finalScore);
        });
        return outcome != null ? outcome : new EscalationOutcome(false, 0.0);
    }

    private EscalationOutcome escalateUserForSpamQueue(
            UUID userId,
            int queuedContentCount,
            OffsetDateTime now,
            PolicySnapshot policy
    ) {
        EscalationOutcome outcome = transactionTemplate.execute(status -> {
            Optional<UserEntity> userOpt = userRepository.findByIdForUpdate(userId);
            if (userOpt.isEmpty()) {
                return new EscalationOutcome(false, 0.0);
            }
            UserEntity user = userOpt.get();
            if (!UserStatus.ACTIVE.name().equals(user.getStatus())) {
                return new EscalationOutcome(false, user.getPriorityScore());
            }

            String previousReviewStatus = user.getReviewStatus();
            // Nếu tài khoản đang được Moderator thẩm định (UNDER_REVIEW), không ghi đè/không spam audit_logs/không gọi lại tryAutoAssign
            if (ReviewStatus.UNDER_REVIEW.name().equals(previousReviewStatus)) {
                return new EscalationOutcome(false, user.getPriorityScore());
            }

            boolean wasQueued = ReviewStatus.QUEUED.name().equals(previousReviewStatus);
            double existingScore = user.getPriorityScore();

            user.setReviewStatus(ReviewStatus.QUEUED.name());
            double baseScore = priorityScoreService.recalculateForUser(user, now);
            // Nâng ưu tiên hợp lý có trần (+5 mỗi mục vượt ngưỡng, tối đa +20) để không lấn át chuẩn HIGH/CRITICAL
            int extraItems = Math.max(1, queuedContentCount - policy.spamQueueAggregationThreshold() + 1);
            double spamBoost = Math.min(extraItems * SPAM_BOOST_STEP, MAX_SPAM_BOOST);
            double finalScore = Math.max(existingScore, baseScore + spamBoost);
            user.setPriorityScore(finalScore);

            boolean newlyQueued = !wasQueued;
            boolean scoreChanged = Math.abs(finalScore - existingScore) >= SCORE_EPSILON;
            if (!newlyQueued && !scoreChanged) {
                return new EscalationOutcome(false, finalScore);
            }

            userRepository.save(user);

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("queuedContentCount", queuedContentCount);
            details.put("spamThreshold", policy.spamQueueAggregationThreshold());
            details.put("previousReviewStatus", previousReviewStatus);
            details.put("reviewStatus", user.getReviewStatus());
            details.put("priorityScore", finalScore);

            auditService.record(
                    EntityType.USER.name(),
                    userId,
                    0,
                    null,
                    null,
                    SYSTEM_ACTOR_ROLE,
                    EVENT_USER_ESCALATED_SPAM_QUEUE,
                    "Tài khoản có " + queuedContentCount
                            + " mục nội dung đang QUEUED cùng lúc; tự động gom ca về thực thể USER để kiểm duyệt",
                    null,
                    null,
                    policy.policyVersion(),
                    details
            );

            realtimeEventPublisher.publishQueueItemUpdated(new QueueItemUpdatedSsePayload(
                    EntityType.USER.name(),
                    userId,
                    ReviewStatus.QUEUED.name(),
                    null,
                    finalScore,
                    null,
                    now
            ));
            triggerAutoAssignAfterCommit(userId, finalScore);
            return new EscalationOutcome(true, finalScore);
        });
        return outcome != null ? outcome : new EscalationOutcome(false, 0.0);
    }

    @SuppressWarnings("unchecked")
    private StrikeWindowSnapshot appendStrikeTimestampAtomically(
            UUID userId,
            OffsetDateTime now,
            PolicySnapshot policy
    ) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_SPAM_STRIKES);
        if (cache == null) {
            return new StrikeWindowSnapshot(1, 1);
        }
        String key = "strike:" + userId;
        long nowEpoch = now.toEpochSecond();
        long shortCutoff = nowEpoch - Duration.ofMinutes(policy.strikeShortWindowMinutes()).toSeconds();
        long longCutoff = nowEpoch - Duration.ofHours(policy.strikeLongWindowHours()).toSeconds();
        StrikeWindowSnapshot[] holder = new StrikeWindowSnapshot[1];

        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache).asMap().compute(key, (k, existing) -> {
                List<Long> pruned = pruneAndAppend(existing, nowEpoch, longCutoff);
                holder[0] = countWindowStrikes(pruned, shortCutoff);
                return pruned;
            });
            return holder[0];
        }

        Object existing = cache.get(key) != null ? cache.get(key).get() : null;
        List<Long> pruned = pruneAndAppend(existing, nowEpoch, longCutoff);
        cache.put(key, pruned);
        return countWindowStrikes(pruned, shortCutoff);
    }

    private static List<Long> pruneAndAppend(Object existing, long nowEpoch, long longCutoff) {
        List<Long> updated = new ArrayList<>();
        if (existing instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Long ts && ts >= longCutoff) {
                    updated.add(ts);
                }
            }
        }
        updated.add(nowEpoch);
        return List.copyOf(updated);
    }

    private static StrikeWindowSnapshot countWindowStrikes(List<Long> timestamps, long shortCutoff) {
        int shortCount = 0;
        for (long ts : timestamps) {
            if (ts >= shortCutoff) {
                shortCount++;
            }
        }
        return new StrikeWindowSnapshot(shortCount, timestamps.size());
    }

    private void triggerAutoAssignAfterCommit(UUID userId, double priorityScore) {
        Runnable trigger = () -> {
            try {
                moderationAutoAssignService.tryAutoAssign(EntityType.USER, userId, priorityScore);
            } catch (Exception ex) {
                log.warn("Lỗi sau commit khi kích hoạt auto-assign cho USER {}", userId, ex);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    trigger.run();
                }
            });
        } else {
            trigger.run();
        }
    }
}
