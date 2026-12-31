package com.vikids.social.moderation;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.vikids.social.audit.AuditService;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.RateLimitFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.moderation.policy.PolicyConfig;
import com.vikids.social.moderation.policy.PriorityScoreRefreshJob;
import com.vikids.social.moderation.policy.PriorityScoreService;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService.SpamAggregationResult;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService.StrikeResult;
import com.vikids.social.moderation.service.ModerationAutoAssignService;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedSsePayload;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PriorityScoreAndSpamUnitTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 31, 12, 0, 0, 0, ZoneOffset.UTC);

    private PolicyConfig policyConfig;
    private CacheManager cacheManager;
    private PostRepository postRepository;
    private UserRepository userRepository;
    private JdbcTemplate jdbcTemplate;
    private RateLimitFilter rateLimitFilter;
    private AuditService auditService;
    private ModerationAutoAssignService autoAssignService;
    private ModerationRealtimeEventPublisher realtimeEventPublisher;
    private PlatformTransactionManager transactionManager;

    private PriorityScoreService priorityScoreService;
    private SpamStrikeAndAggregationService spamService;

    private record FakeReportRow(UUID reporterId, OffsetDateTime reporterCreatedAt, OffsetDateTime reportCreatedAt) {}

    @BeforeEach
    void setUp() {
        policyConfig = new PolicyConfig();
        SimpleCacheManager simpleCacheManager = new SimpleCacheManager();
        simpleCacheManager.setCaches(List.of(
                new CaffeineCache(CacheConfig.CACHE_FALSE_REPORTS, Caffeine.newBuilder().maximumSize(1000).build()),
                new CaffeineCache(CacheConfig.CACHE_SPAM_STRIKES, Caffeine.newBuilder().maximumSize(1000).build()),
                new CaffeineCache(CacheConfig.CACHE_SPAM_COOLDOWNS, Caffeine.newBuilder().maximumSize(1000).build())
        ));
        simpleCacheManager.initializeCaches();
        cacheManager = simpleCacheManager;

        postRepository = mock(PostRepository.class);
        userRepository = mock(UserRepository.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        rateLimitFilter = mock(RateLimitFilter.class);
        auditService = mock(AuditService.class);
        autoAssignService = mock(ModerationAutoAssignService.class);
        realtimeEventPublisher = mock(ModerationRealtimeEventPublisher.class);

        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());

        priorityScoreService = new PriorityScoreService(policyConfig, postRepository, cacheManager, jdbcTemplate);
        spamService = new SpamStrikeAndAggregationService(
                policyConfig,
                cacheManager,
                rateLimitFilter,
                userRepository,
                priorityScoreService,
                auditService,
                autoAssignService,
                realtimeEventPublisher,
                jdbcTemplate,
                transactionManager
        );
    }

    @Nested
    @DisplayName("PriorityScoreService — Đủ 5 thực thể & Lớp 5 chống Report Flood / False Report")
    class PriorityScoreTests {

        @Test
        void postScore_combinesTierReportCapViewLogAndAgeCap() {
            UUID postId = UUID.randomUUID();
            PostEntity post = new PostEntity(postId, UUID.randomUUID(), null, null, "test", null, null, NOW.minusMinutes(50));
            post.setRiskTier(RiskTier.HIGH.name());
            post.setReviewStatus(ReviewStatus.QUEUED.name());
            post.setViewCount(63L); // log2(64) = 6 -> 60.0

            // 6 reporter đủ tuổi (>24h) -> trần 100 điểm thay vì 150
            List<FakeReportRow> reports = List.of(
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(10)),
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(9)),
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(8)),
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(7)),
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(6)),
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(5))
            );
            stubOpenReports(EntityType.POST, postId, reports);

            double score = priorityScoreService.recalculateForPost(post, NOW);

            // W_tier(60) + min(25*6, 100)=100 + 10*log2(64)=60 + min(50*0.2, 20)=10 => 230.0
            assertThat(score).isCloseTo(230.0, within(0.001));
            assertThat(post.getPriorityScore()).isCloseTo(230.0, within(0.001));
        }

        @Test
        void postAppealed_usesHigherAppealedTierWeight70OverReview25() {
            UUID postId = UUID.randomUUID();
            PostEntity post = new PostEntity(postId, UUID.randomUUID(), null, null, "test", null, null, NOW.minusMinutes(150));
            post.setRiskTier(RiskTier.REVIEW.name());
            post.setReviewStatus(ReviewStatus.APPEALED.name());
            post.setViewCount(0L);
            stubOpenReports(EntityType.POST, postId, List.of());

            double score = priorityScoreService.recalculateForPost(post, NOW);

            // max(REVIEW=25, APPEALED=70)=70 + 0 + 0 + min(150*0.2, 20)=20 => 90.0
            assertThat(score).isCloseTo(90.0, within(0.001));
        }

        @Test
        void effectiveReportCount_excludesYoungAccountsAndPenalizedFalseReporters() {
            UUID postId = UUID.randomUUID();
            PostEntity post = new PostEntity(postId, UUID.randomUUID(), null, null, "test", null, null, NOW);
            post.setRiskTier(RiskTier.REVIEW.name());
            post.setReviewStatus(ReviewStatus.QUEUED.name());

            UUID validReporter = UUID.randomUUID();
            UUID youngCloneReporter = UUID.randomUUID();
            UUID falseReporter = UUID.randomUUID();

            for (int i = 0; i < 5; i++) {
                priorityScoreService.recordFalseReport(falseReporter, NOW.minusMinutes(10));
            }
            assertThat(priorityScoreService.isFalseReporterPenalized(falseReporter, NOW)).isTrue();

            stubOpenReports(EntityType.POST, postId, List.of(
                    new FakeReportRow(validReporter, NOW.minusHours(48), NOW.minusMinutes(5)),
                    new FakeReportRow(youngCloneReporter, NOW.minusHours(3), NOW.minusMinutes(4)),
                    new FakeReportRow(falseReporter, NOW.minusDays(10), NOW.minusMinutes(3))
            ));

            double score = priorityScoreService.recalculateForPost(post, NOW);

            // Chỉ 1 báo cáo hợp lệ: W_tier(25) + 25*1 + 0 + 0 = 50.0
            assertThat(score).isCloseTo(50.0, within(0.001));
        }

        @Test
        void commentScore_inheritsParentPostViewCount() {
            UUID postId = UUID.randomUUID();
            UUID commentId = UUID.randomUUID();
            CommentEntity comment = new CommentEntity(
                    commentId, postId, null, UUID.randomUUID(), "cmt", 0, null, null, NOW.minusMinutes(10)
            );
            comment.setRiskTier(RiskTier.HIGH.name());
            comment.setReviewStatus(ReviewStatus.QUEUED.name());

            when(postRepository.findViewCountById(postId)).thenReturn(Optional.of(15L)); // log2(16) = 4 -> 40.0
            stubOpenReports(EntityType.COMMENT, commentId, List.of());

            double score = priorityScoreService.recalculateForComment(comment, NOW);

            // W_tier(60) + 0 + 40 + 2 = 102.0
            assertThat(score).isCloseTo(102.0, within(0.001));
        }

        @Test
        void directMessageScore_usesZeroViewsAndEarliestOpenReportAnchor() {
            UUID dmId = UUID.randomUUID();
            // Tin nhắn cũ 30 ngày nhưng mới bị báo cáo 20 phút trước -> tuổi tính theo report (20p), không bị thổi lên trần 20 điểm
            DirectMessageEntity dm = new DirectMessageEntity(
                    dmId, UUID.randomUUID(), UUID.randomUUID(), null, "dm", null, null, NOW.minusDays(30)
            );
            dm.setRiskTier(RiskTier.HIGH.name());
            dm.setReviewStatus(ReviewStatus.QUEUED.name());

            stubOpenReports(EntityType.DIRECT_MESSAGE, dmId, List.of(
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(5), NOW.minusMinutes(20))
            ));

            double score = priorityScoreService.recalculateForDirectMessage(dm, NOW);

            // W_tier(60) + 25*1 + 0 + (20*0.2=4) = 89.0
            assertThat(score).isCloseTo(89.0, within(0.001));
        }

        @Test
        void userScore_neverUsesUserCreatedAt_usesEarliestOpenReportOrNow() {
            UUID userId = UUID.randomUUID();
            // Tài khoản lập 1 năm trước, bị đẩy QUEUED không có report OPEN -> age_minutes = 0 (không ăn trần 20 điểm)
            UserEntity user = new UserEntity(userId, "olduser", "old@vikids.local", "hash", NOW.minusDays(365));
            user.setReviewStatus(ReviewStatus.QUEUED.name());
            stubOpenReports(EntityType.USER, userId, List.of());

            double scoreWithoutReports = priorityScoreService.recalculateForUser(user, NOW);
            assertThat(scoreWithoutReports).isCloseTo(25.0, within(0.001));

            // Khi có báo cáo OPEN cách đây 30 phút -> W_tier(25) + 25*1 + 0 + 30*0.2(6) = 56.0
            stubOpenReports(EntityType.USER, userId, List.of(
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(10), NOW.minusMinutes(30))
            ));
            double scoreWithReport = priorityScoreService.recalculateForUser(user, NOW);
            assertThat(scoreWithReport).isCloseTo(56.0, within(0.001));
        }

        @Test
        void groupScore_uses25WhenQueuedAnd70WhenAppealed_neverUsesGroupCreatedAt() {
            UUID groupId = UUID.randomUUID();
            GroupEntity group = new GroupEntity(
                    groupId, "CLB", "desc", null, GroupPrivacy.PUBLIC.name(), UUID.randomUUID(), NOW.minusDays(180)
            );
            group.setReviewStatus(ReviewStatus.QUEUED.name());
            stubOpenReports(EntityType.GROUP, groupId, List.of(
                    new FakeReportRow(UUID.randomUUID(), NOW.minusDays(3), NOW.minusMinutes(10))
            ));

            double queuedScore = priorityScoreService.recalculateForGroup(group, NOW);
            // W_tier(25) + 25 + 0 + 10*0.2(2) = 52.0
            assertThat(queuedScore).isCloseTo(52.0, within(0.001));

            group.setReviewStatus(ReviewStatus.APPEALED.name());
            double appealedScore = priorityScoreService.recalculateForGroup(group, NOW);
            // W_tier(70) + 25 + 0 + 2 = 97.0
            assertThat(appealedScore).isCloseTo(97.0, within(0.001));
        }

        @Test
        void refreshJob_skipsWhenDisabledByProperty() {
            ViKidsProperties disabledProps = new ViKidsProperties(
                    new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                    new ViKidsProperties.Ai("http://127.0.0.1:8000", "tok", 3000, 15000),
                    new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                    new ViKidsProperties.Jwt("secret", 86400),
                    new ViKidsProperties.Security(5, 15),
                    new ViKidsProperties.RateLimit(true, 5, 3),
                    new ViKidsProperties.ProfanityMask(true),
                    new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *"),
                    new ViKidsProperties.Policy(false, 300_000L, 200)
            );
            PriorityScoreRefreshJob job = new PriorityScoreRefreshJob(
                    priorityScoreService, policyConfig, disabledProps, jdbcTemplate, transactionManager
            );

            job.scheduledRefresh();
            verify(jdbcTemplate, never()).query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), any(), any());
        }

        @Test
        void recalculateForPostId_returnsLatestViewCount() throws Exception {
            UUID postId = UUID.randomUUID();
            when(jdbcTemplate.query(
                    contains("FROM posts"),
                    ArgumentMatchers.<RowMapper<Object>>any(),
                    eq(postId)
            )).thenAnswer(inv -> {
                RowMapper<Object> mapper = inv.getArgument(1);
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString("review_status")).thenReturn(ReviewStatus.NOT_REQUIRED.name());
                when(rs.getString("risk_tier")).thenReturn(RiskTier.LOW.name());
                when(rs.getLong("view_count")).thenReturn(42L);
                when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(NOW.toInstant()));
                return List.of(mapper.mapRow(rs, 0));
            });
            when(jdbcTemplate.query(
                    contains("FROM comments"),
                    ArgumentMatchers.<RowMapper<Object>>any(),
                    eq(postId)
            )).thenReturn(List.of());

            OptionalLong latestViewCount = priorityScoreService.recalculateForPostId(postId, NOW);
            assertThat(latestViewCount).isPresent();
            assertThat(latestViewCount.getAsLong()).isEqualTo(42L);
        }

        @Test
        void refreshJob_usesReviewStatusGuardAndDoesNotCountConcurrentlyResolvedRows() throws Exception {
            UUID postId = UUID.randomUUID();
            ViKidsProperties enabledProps = new ViKidsProperties(
                    new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                    new ViKidsProperties.Ai("http://127.0.0.1:8000", "tok", 3000, 15000),
                    new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                    new ViKidsProperties.Jwt("secret", 86400),
                    new ViKidsProperties.Security(5, 15),
                    new ViKidsProperties.RateLimit(true, 5, 3),
                    new ViKidsProperties.ProfanityMask(true),
                    new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *"),
                    new ViKidsProperties.Policy(true, 300_000L, 200)
            );
            PriorityScoreRefreshJob job = new PriorityScoreRefreshJob(
                    priorityScoreService, policyConfig, enabledProps, jdbcTemplate, transactionManager
            );

            when(jdbcTemplate.query(
                    anyString(),
                    ArgumentMatchers.<RowMapper<Object>>any(),
                    any(Timestamp.class),
                    eq(200)
            )).thenAnswer(inv -> {
                String sql = inv.getArgument(0);
                if (!sql.contains("FROM posts")) {
                    return List.of();
                }
                RowMapper<Object> mapper = inv.getArgument(1);
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(postId);
                when(rs.getString("review_status")).thenReturn(ReviewStatus.QUEUED.name());
                when(rs.getString("risk_tier")).thenReturn(RiskTier.REVIEW.name());
                when(rs.getLong("view_count")).thenReturn(0L);
                when(rs.getDouble("priority_score")).thenReturn(25.0);
                when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(NOW.minusMinutes(30).toInstant()));
                return List.of(mapper.mapRow(rs, 0));
            });
            stubOpenReports(EntityType.POST, postId, List.of());
            // Mô phỏng Moderator vừa chốt RESOLVED song song -> UPDATE có rào review_status trả về 0 dòng
            when(jdbcTemplate.update(contains("AND review_status IN ('QUEUED', 'APPEALED')"), anyDouble(), eq(postId)))
                    .thenReturn(0);

            int updated = job.refreshAgingScores(NOW);

            assertThat(updated).isZero();
            verify(jdbcTemplate).update(
                    contains("UPDATE posts SET priority_score = ? WHERE id = ? AND review_status IN ('QUEUED', 'APPEALED')"),
                    anyDouble(),
                    eq(postId)
            );
        }
    }

    @Nested
    @DisplayName("SpamStrikeAndAggregationService — Lớp 3 (Strike Cooldown) & Lớp 4 (Gom ca spam USER)")
    class SpamLayer3And4Tests {

        @Test
        void layer3_threeStrikesWithin30Minutes_applies15MinuteCooldownWithoutUserEscalation() {
            UUID userId = UUID.randomUUID();

            StrikeResult r1 = spamService.recordStrike(userId, NOW.minusMinutes(20));
            StrikeResult r2 = spamService.recordStrike(userId, NOW.minusMinutes(10));
            StrikeResult r3 = spamService.recordStrike(userId, NOW);

            assertThat(r1.cooldownAppliedMinutes()).isZero();
            assertThat(r2.cooldownAppliedMinutes()).isZero();
            assertThat(r3.strikesInShortWindow()).isEqualTo(3);
            assertThat(r3.strikesInLongWindow()).isEqualTo(3);
            assertThat(r3.cooldownAppliedMinutes()).isEqualTo(15);
            assertThat(r3.escalatedUserToQueue()).isFalse();

            verify(rateLimitFilter).setUserCooldown(userId, Duration.ofMinutes(15));
            verify(userRepository, never()).findByIdForUpdate(any());
            verify(autoAssignService, never()).tryAutoAssign(any(), any(), anyDouble());
        }

        @Test
        void layer3_fiveStrikesWithin24Hours_applies2HourCooldownAndEscalatesUserToQueue() {
            UUID userId = UUID.randomUUID();
            UserEntity user = new UserEntity(userId, "spammer", "spammer@vikids.local", "hash", NOW.minusDays(5));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.save(user)).thenReturn(user);
            stubOpenReports(EntityType.USER, userId, List.of());

            // 4 lần rải đều ngoài cửa sổ 30 phút (không kích cooldown 15p), lần thứ 5 trong 24h kích cooldown 2h + QUEUED USER
            spamService.recordStrike(userId, NOW.minusHours(20));
            spamService.recordStrike(userId, NOW.minusHours(15));
            spamService.recordStrike(userId, NOW.minusHours(10));
            spamService.recordStrike(userId, NOW.minusHours(5));
            StrikeResult r5 = spamService.recordStrike(userId, NOW);

            assertThat(r5.strikesInShortWindow()).isEqualTo(1);
            assertThat(r5.strikesInLongWindow()).isEqualTo(5);
            assertThat(r5.cooldownAppliedMinutes()).isEqualTo(120);
            assertThat(r5.escalatedUserToQueue()).isTrue();
            assertThat(r5.userPriorityScore()).isCloseTo(25.0, within(0.001));
            assertThat(user.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());

            verify(rateLimitFilter).setUserCooldown(userId, Duration.ofMinutes(120));
            verify(auditService).record(
                    eq(EntityType.USER.name()),
                    eq(userId),
                    eq(0),
                    eq(null),
                    eq(null),
                    eq("SYSTEM"),
                    eq(SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_STRIKE),
                    anyString(),
                    eq(null),
                    eq(null),
                    eq("v1.0"),
                    any()
            );
            ArgumentCaptor<QueueItemUpdatedSsePayload> queueCaptor = ArgumentCaptor.forClass(QueueItemUpdatedSsePayload.class);
            verify(realtimeEventPublisher).publishQueueItemUpdated(queueCaptor.capture());
            assertThat(queueCaptor.getValue().entityType()).isEqualTo(EntityType.USER.name());
            assertThat(queueCaptor.getValue().entityId()).isEqualTo(userId);
            assertThat(queueCaptor.getValue().reviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
            assertThat(queueCaptor.getValue().riskTier()).isNull();
            assertThat(queueCaptor.getValue().priorityScore()).isCloseTo(25.0, within(0.001));
            verify(autoAssignService).tryAutoAssign(eq(EntityType.USER), eq(userId), anyDouble());
        }

        @Test
        void layer4_belowFiveQueuedItems_doesNotEscalateUser() {
            UUID userId = UUID.randomUUID();
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(userId), eq(userId), eq(userId)))
                    .thenReturn(4);

            SpamAggregationResult result = spamService.checkAndAggregateSpamUser(userId, NOW);

            assertThat(result.queuedContentCount()).isEqualTo(4);
            assertThat(result.escalatedUserToQueue()).isFalse();
            verify(userRepository, never()).findByIdForUpdate(any());
        }

        @Test
        void layer4_fiveOrMoreQueuedItems_escalatesUserBoostsPriorityRecordsAuditAndTriggersAutoAssign() {
            UUID userId = UUID.randomUUID();
            UserEntity user = new UserEntity(userId, "flooder", "flooder@vikids.local", "hash", NOW.minusDays(10));
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(userId), eq(userId), eq(userId)))
                    .thenReturn(6);
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.save(user)).thenReturn(user);
            stubOpenReports(EntityType.USER, userId, List.of());

            SpamAggregationResult result = spamService.checkAndAggregateSpamUser(userId, NOW);

            assertThat(result.queuedContentCount()).isEqualTo(6);
            assertThat(result.escalatedUserToQueue()).isTrue();
            assertThat(user.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
            // base(25) + boost(2 * 5 = 10) = 35.0
            assertThat(result.userPriorityScore()).isCloseTo(35.0, within(0.001));
            assertThat(user.getPriorityScore()).isCloseTo(35.0, within(0.001));

            verify(auditService).record(
                    eq(EntityType.USER.name()),
                    eq(userId),
                    eq(0),
                    eq(null),
                    eq(null),
                    eq("SYSTEM"),
                    eq(SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_SPAM_QUEUE),
                    anyString(),
                    eq(null),
                    eq(null),
                    eq("v1.0"),
                    any()
            );
            ArgumentCaptor<QueueItemUpdatedSsePayload> queueCaptor = ArgumentCaptor.forClass(QueueItemUpdatedSsePayload.class);
            verify(realtimeEventPublisher).publishQueueItemUpdated(queueCaptor.capture());
            assertThat(queueCaptor.getValue().entityType()).isEqualTo(EntityType.USER.name());
            assertThat(queueCaptor.getValue().entityId()).isEqualTo(userId);
            assertThat(queueCaptor.getValue().reviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
            assertThat(queueCaptor.getValue().riskTier()).isNull();
            assertThat(queueCaptor.getValue().priorityScore()).isCloseTo(35.0, within(0.001));
            verify(autoAssignService).tryAutoAssign(eq(EntityType.USER), eq(userId), anyDouble());
        }

        @Test
        void layer3AndLayer4_userAlreadyUnderReview_doesNotOverwriteAuditSseOrAutoAssign() {
            UUID userId = UUID.randomUUID();
            UserEntity user = new UserEntity(userId, "underreview", "ur@vikids.local", "hash", NOW.minusDays(10));
            user.setReviewStatus(ReviewStatus.UNDER_REVIEW.name());
            user.setPriorityScore(45.0);
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(userId), eq(userId), eq(userId)))
                    .thenReturn(8);

            for (int i = 0; i < 4; i++) {
                spamService.recordStrike(userId, NOW.minusHours(10 - i));
            }
            StrikeResult strikeResult = spamService.recordStrike(userId, NOW);
            SpamAggregationResult aggResult = spamService.checkAndAggregateSpamUser(userId, NOW);

            assertThat(strikeResult.escalatedUserToQueue()).isFalse();
            assertThat(aggResult.escalatedUserToQueue()).isFalse();
            assertThat(user.getReviewStatus()).isEqualTo(ReviewStatus.UNDER_REVIEW.name());
            assertThat(user.getPriorityScore()).isCloseTo(45.0, within(0.001));

            verify(userRepository, never()).save(any());
            verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
            verify(realtimeEventPublisher, never()).publishQueueItemUpdated(any());
            verify(autoAssignService, never()).tryAutoAssign(any(), any(), anyDouble());
        }

        @Test
        void layer4_alreadyQueuedWithUnchangedScoreSkipsDuplicateAudit_andScoreIncreaseEmitsQueueEvent() {
            UUID userId = UUID.randomUUID();
            UserEntity user = new UserEntity(userId, "queueduser", "qu@vikids.local", "hash", NOW.minusDays(10));
            user.setReviewStatus(ReviewStatus.QUEUED.name());
            user.setPriorityScore(30.0); // Đã tương ứng 5 mục QUEUED (25 + 5)
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.save(user)).thenReturn(user);
            stubOpenReports(EntityType.USER, userId, List.of());

            // Gọi lại khi vẫn 5 mục -> điểm không đổi (30.0) -> không spam audit_logs / SSE / auto-assign
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(userId), eq(userId), eq(userId)))
                    .thenReturn(5);
            SpamAggregationResult repeated = spamService.checkAndAggregateSpamUser(userId, NOW);
            assertThat(repeated.escalatedUserToQueue()).isFalse();
            verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
            verify(realtimeEventPublisher, never()).publishQueueItemUpdated(any());
            verify(autoAssignService, never()).tryAutoAssign(any(), any(), anyDouble());

            // Tăng lên 7 mục -> điểm tăng 30.0 -> 40.0 (25 + 15) -> ghi audit, phát queue.item_updated và auto-assign
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(userId), eq(userId), eq(userId)))
                    .thenReturn(7);
            SpamAggregationResult escalated = spamService.checkAndAggregateSpamUser(userId, NOW);
            assertThat(escalated.escalatedUserToQueue()).isTrue();
            assertThat(escalated.userPriorityScore()).isCloseTo(40.0, within(0.001));
            verify(auditService, times(1)).record(
                    eq(EntityType.USER.name()), eq(userId), eq(0), eq(null), eq(null), eq("SYSTEM"),
                    eq(SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_SPAM_QUEUE),
                    anyString(), eq(null), eq(null), eq("v1.0"), any()
            );
            verify(realtimeEventPublisher, times(1)).publishQueueItemUpdated(any());
            verify(autoAssignService, times(1)).tryAutoAssign(eq(EntityType.USER), eq(userId), eq(40.0));

            // Lần strike thứ 5 ghi đúng 1 audit vượt ngưỡng (không lặp SSE/auto-assign vì đã QUEUED),
            // còn lần strike thứ 6 khi đã QUEUED và điểm không đổi -> bỏ qua hoàn toàn audit/SSE/auto-assign thừa
            for (int i = 0; i < 6; i++) {
                spamService.recordStrike(userId, NOW.minusHours(12 - i));
            }
            verify(auditService, times(1)).record(
                    eq(EntityType.USER.name()), eq(userId), eq(0), eq(null), eq(null), eq("SYSTEM"),
                    eq(SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_STRIKE),
                    anyString(), eq(null), eq(null), eq("v1.0"), any()
            );
            verify(realtimeEventPublisher, times(1)).publishQueueItemUpdated(any());
            verify(autoAssignService, times(1)).tryAutoAssign(any(), any(), anyDouble());
        }
    }

    private void stubOpenReports(EntityType entityType, UUID entityId, List<FakeReportRow> rows) {
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            for (FakeReportRow row : rows) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("reporter_id", UUID.class)).thenReturn(row.reporterId());
                when(rs.getTimestamp("reporter_created_at"))
                        .thenReturn(Timestamp.from(row.reporterCreatedAt().toInstant()));
                when(rs.getTimestamp("report_created_at"))
                        .thenReturn(Timestamp.from(row.reportCreatedAt().toInstant()));
                handler.processRow(rs);
            }
            return null;
        }).when(jdbcTemplate).query(
                anyString(),
                any(RowCallbackHandler.class),
                eq(entityType.name()),
                eq(entityId)
        );
    }
}
