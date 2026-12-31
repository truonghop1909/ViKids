package com.vikids.social.moderation;

import com.vikids.social.chat.entity.ConversationEntity;
import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.repository.ConversationRepository;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.common.enums.ConversationRoleCode;
import com.vikids.social.common.enums.ConversationType;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ModerationJobOutcome;
import com.vikids.social.common.enums.ModerationJobStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.entity.AiAnalysisEntity;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.service.ModerationJobEnqueueService;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.AiModerationClient.AiModerationException;
import com.vikids.social.moderation.worker.ModerationJobProcessor;
import com.vikids.social.moderation.worker.ModerationJobProcessor.CompletionOutcome;
import com.vikids.social.moderation.worker.ModerationJobProcessor.FailureOutcome;
import com.vikids.social.moderation.worker.ModerationWorker;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostCacheService.PublicPostSnapshot;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("local")
class ModerationWorkerIntegrationTest {

    @Autowired
    private ModerationWorker moderationWorker;

    @Autowired
    private ModerationJobProcessor jobProcessor;

    @Autowired
    private ModerationJobEnqueueService enqueueService;

    @Autowired
    private ModerationJobRepository moderationJobRepository;

    @Autowired
    private AiAnalysisRepository aiAnalysisRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostCacheService postCacheService;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationParticipantRepository participantRepository;

    @Autowired
    private DirectMessageRepository directMessageRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private ViKidsProperties properties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @MockitoBean
    private AiModerationClient aiModerationClient;

    private UUID user1Id;
    private UUID user2Id;

    @BeforeEach
    void setUp() {
        Mockito.reset(aiModerationClient);
        moderationWorker.resetCircuitBreaker();
        postCacheService.evictAllPostDetails();
        cleanupDatabase();
        devDataSeeder.seedDefaultAccounts();
        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        moderationWorker.resetCircuitBreaker();
        postCacheService.evictAllPostDetails();
        cleanupDatabase();
    }

    @Test
    void testProfile_disablesScheduledPollingByDefault() {
        assertThat(properties.worker().pollingEnabled()).isFalse();
    }

    // =========================================================================
    // 1. Claim FOR UPDATE SKIP LOCKED, gọi AI NGOÀI DB TX & lưu append-only ai_analyses
    // =========================================================================

    @Test
    void pollOnce_claimsAndCallsAiOutsideTransaction_persistsAdvisoryAnalysisAndMarksSucceeded() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Hôm nay đi học vui quá!", now);
        ModerationJobEntity job = enqueuePostJob(post, now);

        AtomicBoolean txActiveDuringAiCall = new AtomicBoolean(true);
        AtomicReference<String> workerThreadName = new AtomicReference<>();
        AtomicReference<String> mdcRequestIdDuringAiCall = new AtomicReference<>();
        AtomicReference<AiModerationPayload> capturedPayload = new AtomicReference<>();

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(invocation -> {
                    AiModerationPayload payload = invocation.getArgument(0);
                    txActiveDuringAiCall.set(TransactionSynchronizationManager.isActualTransactionActive());
                    workerThreadName.set(Thread.currentThread().getName());
                    mdcRequestIdDuringAiCall.set(MDC.get(RequestIdFilter.MDC_KEY));
                    capturedPayload.set(payload);
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.12, "CLEAN", "ALLOW");
                });

        int processed = moderationWorker.pollOnceAndAwait(now);

        assertThat(processed).isEqualTo(1);
        assertThat(txActiveDuringAiCall.get()).isFalse();
        assertThat(workerThreadName.get()).startsWith("mod-worker-");
        assertThat(capturedPayload.get()).isNotNull();
        assertThat(capturedPayload.get().requestId()).isEqualTo(job.getRequestId().toString());
        assertThat(mdcRequestIdDuringAiCall.get()).isEqualTo(job.getRequestId().toString());

        ModerationJobEntity reloadedJob = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(reloadedJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedJob.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
        assertThat(reloadedJob.getClaimToken()).isNull();
        assertThat(reloadedJob.getLeaseUntil()).isNull();
        assertThat(reloadedJob.getNextRetryAt()).isNull();
        assertThat(reloadedJob.getAttempts()).isZero();

        AiAnalysisEntity analysis = aiAnalysisRepository.findByJobId(job.getId()).orElseThrow();
        assertThat(analysis.getEntityType()).isEqualTo(EntityType.POST.name());
        assertThat(analysis.getEntityId()).isEqualTo(post.getId());
        assertThat(analysis.getContentRevision()).isEqualTo(1);
        assertThat(analysis.getModelVersion()).isEqualTo("visobert-v1.1");
        assertThat(analysis.getLexiconVersion()).isEqualTo("vi-lexicon-v1");
        assertThat(analysis.getThreshold()).isEqualTo(0.41);
        assertThat(analysis.getToxicityScore()).isEqualTo(0.12);
        assertThat(analysis.getAiLabel()).isEqualTo("CLEAN");
        assertThat(analysis.getSuggestedAction()).isEqualTo("ALLOW");
        assertThat(analysis.getDecisionAuthority()).isEqualTo("advisory");
        assertThat(analysis.getSignalsJson()).containsExactly("clean_context");
        assertThat(analysis.getSourceScoresJson()).containsEntry("caption_or_text", 0.12);
        assertThat(analysis.getSourceScoresJson()).containsKey("ocr");

        // Xác minh jsonb_typeof trên PostgreSQL đúng kiểu array / object
        String signalsType = jdbcTemplate.queryForObject(
                "SELECT jsonb_typeof(signals_json) FROM ai_analyses WHERE job_id = ?",
                String.class,
                job.getId()
        );
        String sourceScoresType = jdbcTemplate.queryForObject(
                "SELECT jsonb_typeof(source_scores_json) FROM ai_analyses WHERE job_id = ?",
                String.class,
                job.getId()
        );
        assertThat(signalsType).isEqualTo("array");
        assertThat(sourceScoresType).isEqualTo("object");
    }

    @Test
    void claimNextBatch_concurrentWorkersUseSkipLocked_claimDisjointJobs() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        for (int i = 0; i < 4; i++) {
            PostEntity post = createPost(user1Id, "Bài song song #" + i, now.plusSeconds(i));
            enqueuePostJob(post, now.plusSeconds(i));
        }

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<List<ModerationJobEntity>> claimTask = () -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return jobProcessor.claimNextBatch(2, now.plusSeconds(10));
            };
            Future<List<ModerationJobEntity>> f1 = pool.submit(claimTask);
            Future<List<ModerationJobEntity>> f2 = pool.submit(claimTask);
            ready.await(5, TimeUnit.SECONDS);
            go.countDown();

            List<ModerationJobEntity> batch1 = f1.get(10, TimeUnit.SECONDS);
            List<ModerationJobEntity> batch2 = f2.get(10, TimeUnit.SECONDS);

            Set<UUID> ids1 = batch1.stream().map(ModerationJobEntity::getId).collect(Collectors.toSet());
            Set<UUID> ids2 = batch2.stream().map(ModerationJobEntity::getId).collect(Collectors.toSet());

            assertThat(ids1).hasSize(2);
            assertThat(ids2).hasSize(2);
            assertThat(ids1).doesNotContainAnyElementsOf(ids2);
        } finally {
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // 2. Retry Backoff 5s -> 15s -> 30s & FAILED_PERMANENTLY (POST, COMMENT, DIRECT_MESSAGE)
    // =========================================================================

    @Test
    void aiErrors_follow5s15s30sBackoffThenFailedPermanently_preservesPublishedAndQueuesForMod() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết gặp lỗi AI tạm thời", t0);
        // Tạo reporter đủ tuổi tài khoản (> 24h) và bản ghi reports OPEN thật khớp Lớp 5 trong PriorityScoreService (P3-05)
        jdbcTemplate.update("UPDATE users SET created_at = ? WHERE id = ?", t0.minusDays(3), user2Id);
        jdbcTemplate.update("UPDATE posts SET view_count = 7, report_count = 1 WHERE id = ?", post.getId());
        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'POST', ?, 1, ?, 'Báo cáo thử nghiệm fallback', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                post.getId(),
                user2Id,
                t0
        );
        ModerationJobEntity job = enqueuePostJob(post, t0);

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenThrow(new AiModerationException("AI Service HTTP 503", null, true));

        // Lần 1 lỗi -> RETRY_WAIT (+5s)
        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(1);
        ModerationJobEntity after1 = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(after1.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(after1.getAttempts()).isEqualTo(1);
        assertThat(after1.getNextRetryAt()).isEqualTo(t0.plusSeconds(5));
        assertThat(after1.getClaimToken()).isNull();
        assertThat(after1.getLeaseUntil()).isNull();
        assertThat(after1.getLastError()).contains("AI Service HTTP 503");

        // Trước mốc +5s chưa đến hạn retry -> không claim
        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(4))).isZero();

        // Lần 2 lỗi ở t0+5s -> RETRY_WAIT (+15s)
        OffsetDateTime t1 = t0.plusSeconds(5);
        assertThat(moderationWorker.pollOnceAndAwait(t1)).isEqualTo(1);
        ModerationJobEntity after2 = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(after2.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(after2.getAttempts()).isEqualTo(2);
        assertThat(after2.getNextRetryAt()).isEqualTo(t1.plusSeconds(15));

        // Lần 3 lỗi ở t1+15s -> RETRY_WAIT (+30s)
        OffsetDateTime t2 = t1.plusSeconds(15);
        assertThat(moderationWorker.pollOnceAndAwait(t2)).isEqualTo(1);
        ModerationJobEntity after3 = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(after3.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(after3.getAttempts()).isEqualTo(3);
        assertThat(after3.getNextRetryAt()).isEqualTo(t2.plusSeconds(30));

        // Reset circuit-breaker để kiểm tra độc lập mốc retry cuối ở t2+30s -> FAILED_PERMANENTLY
        moderationWorker.resetCircuitBreaker();
        OffsetDateTime t3 = t2.plusSeconds(30);
        assertThat(moderationWorker.pollOnceAndAwait(t3)).isEqualTo(1);

        ModerationJobEntity after4 = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(after4.getStatus()).isEqualTo(ModerationJobStatus.FAILED_PERMANENTLY.name());
        assertThat(after4.getOutcome()).isEqualTo(ModerationJobOutcome.FAILED.name());
        assertThat(after4.getAttempts()).isEqualTo(4);
        assertThat(after4.getNextRetryAt()).isNull();
        assertThat(after4.getClaimToken()).isNull();
        assertThat(after4.getLeaseUntil()).isNull();

        // Publish-First fallback: giữ nguyên PUBLISHED (không ẩn oan), risk_tier = UNKNOWN, review_status = QUEUED, priority_score >= 15
        PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
        assertThat(reloadedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedPost.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        // W_tier(15) + report(25*1) + 10*log2(7+1)=30 + age(50s/60 * 0.2 ~= 0.1667) = ~70.17
        assertThat(reloadedPost.getPriorityScore()).isCloseTo(70.1667, within(0.1));

        // AuditLog được ghi đầy đủ với actor_role = SYSTEM, event_type = AI_MODERATION_FAILED
        Map<String, Object> auditRow = jdbcTemplate.queryForMap(
                """
                SELECT actor_role, event_type, before_visibility, after_visibility, reason
                FROM audit_logs
                WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'AI_MODERATION_FAILED'
                """,
                post.getId()
        );
        assertThat(auditRow.get("actor_role")).isEqualTo("SYSTEM");
        assertThat(auditRow.get("before_visibility")).isEqualTo("PUBLISHED");
        assertThat(auditRow.get("after_visibility")).isEqualTo("PUBLISHED");
        assertThat((String) auditRow.get("reason")).isNotBlank();
    }

    @Test
    void failedPermanently_commentInheritsParentViewCount_andDirectMessageRespectsRuleS07() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // 2a. Comment kế thừa view_count = 15 từ bài viết cha -> 10*log2(16) = 40 -> priority >= 55
        PostEntity parentPost = createPost(user1Id, "Bài gốc có nhiều lượt xem", t0);
        jdbcTemplate.update("UPDATE posts SET view_count = 15 WHERE id = ?", parentPost.getId());
        CommentEntity comment = createComment(parentPost.getId(), user2Id, "Bình luận chờ fallback", t0);
        ModerationJobEntity commentJob = enqueueCommentJob(comment, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", commentJob.getId());

        // 2b. DIRECT_MESSAGE ảnh tự quét (KHÔNG có Report/Appeal) -> RULE-S07 phải giữ PUBLISHED + NOT_REQUIRED
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        MediaFileEntity dmMedia1 = createMedia(user1Id, "sha-dm-auto-1", t0);
        DirectMessageEntity autoScannedDm = createDirectMessage(conv.getId(), user1Id, dmMedia1.getId(), "Ảnh chat tự quét", t0);
        ModerationJobEntity autoDmJob = enqueueDirectMessageJob(autoScannedDm, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", autoDmJob.getId());

        // 2c. DIRECT_MESSAGE đã bị Report -> phải giữ PUBLISHED + QUEUED + priority_score >= 40 (W_tier=15 + 25*1)
        jdbcTemplate.update("UPDATE users SET created_at = ? WHERE id = ?", t0.minusDays(3), user1Id);
        DirectMessageEntity reportedDm = createDirectMessage(conv.getId(), user2Id, null, "Tin nhắn bị báo cáo", t0);
        jdbcTemplate.update("UPDATE direct_messages SET report_count = 1, review_status = 'QUEUED' WHERE id = ?", reportedDm.getId());
        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, ?, 'Tin nhắn xúc phạm', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                reportedDm.getId(),
                user1Id,
                t0
        );
        ModerationJobEntity reportedDmJob = enqueueDirectMessageJob(reportedDm, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", reportedDmJob.getId());

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenThrow(new AiModerationException("AI unreachable", null, true));

        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(3);

        CommentEntity reloadedComment = commentRepository.findById(comment.getId()).orElseThrow();
        assertThat(reloadedComment.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedComment.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedComment.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedComment.getPriorityScore()).isCloseTo(55.0, within(0.1));

        DirectMessageEntity reloadedAutoDm = directMessageRepository.findById(autoScannedDm.getId()).orElseThrow();
        assertThat(reloadedAutoDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedAutoDm.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedAutoDm.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(reloadedAutoDm.getPriorityScore()).isZero();

        DirectMessageEntity reloadedReportedDm = directMessageRepository.findById(reportedDm.getId()).orElseThrow();
        assertThat(reloadedReportedDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedReportedDm.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedReportedDm.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedReportedDm.getPriorityScore()).isCloseTo(40.0, within(0.1));
    }

    // =========================================================================
    // 3. Thu hồi job kẹt quá lease_until & Bảo vệ claim_token
    // =========================================================================

    @Test
    void recoverExpiredLeases_requeuesStuckProcessingJob_andOldClaimTokenCannotOverwrite() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết bị treo worker", t0);
        ModerationJobEntity job = enqueuePostJob(post, t0);

        // Worker 1 claim ở t0 -> giữ oldClaimToken
        List<ModerationJobEntity> firstClaim = jobProcessor.claimNextBatch(1, t0);
        assertThat(firstClaim).hasSize(1);
        UUID oldClaimToken = firstClaim.getFirst().getClaimToken();
        assertThat(oldClaimToken).isNotNull();

        // Giả lập quá hạn lease_until (t0 + 91s) -> recoverExpiredLeases thu hồi sang RETRY_WAIT
        OffsetDateTime expiredCheckTime = t0.plusSeconds(91);
        int recovered = moderationWorker.recoverExpiredLeases(expiredCheckTime);
        assertThat(recovered).isEqualTo(1);

        ModerationJobEntity afterRecover = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(afterRecover.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(afterRecover.getAttempts()).isEqualTo(1);
        assertThat(afterRecover.getClaimToken()).isNull();
        assertThat(afterRecover.getLeaseUntil()).isNull();
        assertThat(afterRecover.getNextRetryAt()).isEqualTo(expiredCheckTime.plusSeconds(5));
        assertThat(afterRecover.getLastError()).contains("lease expired");

        // Worker 2 claim lại sau +5s -> cấp newClaimToken khác hoàn toàn
        List<ModerationJobEntity> secondClaim = jobProcessor.claimNextBatch(1, expiredCheckTime.plusSeconds(5));
        assertThat(secondClaim).hasSize(1);
        UUID newClaimToken = secondClaim.getFirst().getClaimToken();
        assertThat(newClaimToken).isNotNull().isNotEqualTo(oldClaimToken);

        // Worker 1 chậm trễ quay lại chốt thành công / báo lỗi bằng oldClaimToken -> bị chặn CLAIM_LOST
        AiAdvisoryResponse lateResponse = sampleAdvisoryResponse(
                job.getRequestId().toString(),
                post.getId().toString(),
                0.05,
                "CLEAN",
                "ALLOW"
        );
        assertThat(jobProcessor.completeSuccess(job.getId(), oldClaimToken, lateResponse, expiredCheckTime.plusSeconds(6)))
                .isEqualTo(CompletionOutcome.CLAIM_LOST);
        assertThat(jobProcessor.recordFailure(job.getId(), oldClaimToken, "Late timeout", expiredCheckTime.plusSeconds(6)))
                .isEqualTo(FailureOutcome.CLAIM_LOST);

        assertThat(aiAnalysisRepository.findByJobId(job.getId())).isEmpty();
        ModerationJobEntity stillOwnedByWorker2 = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(stillOwnedByWorker2.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(stillOwnedByWorker2.getClaimToken()).isEqualTo(newClaimToken);
    }

    // =========================================================================
    // 4. Circuit-breaker nhẹ giãn chu kỳ poll khi AI lỗi liên tiếp & reset khi thành công
    // =========================================================================

    @Test
    void circuitBreaker_opensPollBackoffAfterConsecutiveFailures_andResetsOnSuccess() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        for (int i = 0; i < 4; i++) {
            PostEntity post = createPost(user1Id, "Bài test circuit breaker #" + i, t0.plusSeconds(i));
            enqueuePostJob(post, t0.plusSeconds(i));
        }

        // Lỗi 3 job liên tiếp (ngưỡng threshold = 3) -> kích hoạt giãn chu kỳ poll +5s
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenThrow(new AiModerationException("Connection refused", null, true));

        // Đẩy từng job một (chạy 3 lần liên tiếp) để kiểm tra chính xác ngưỡng 3 lỗi
        List<ModerationJobEntity> firstThree = jobProcessor.claimNextBatch(3, t0);
        assertThat(firstThree).hasSize(3);
        for (ModerationJobEntity job : firstThree) {
            moderationWorker.processClaimedJob(job, t0);
        }

        assertThat(moderationWorker.getConsecutiveAiFailures()).isEqualTo(3);
        assertThat(moderationWorker.getNextPollAllowedAt()).isEqualTo(t0.plusSeconds(5).toInstant());

        // Trong thời gian mở mạch (t0 + 2s), pollAndDispatch phải bỏ qua ngay (0 job được claim)
        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(2))).isZero();

        // Khi AI phục hồi và trả kết quả hợp lệ ở t0 + 5s -> circuit-breaker reset về 0 & Instant.EPOCH
        Mockito.reset(aiModerationClient);
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.1, "CLEAN", "ALLOW");
                });

        int processedAfterRecovery = moderationWorker.pollOnceAndAwait(t0.plusSeconds(5));
        assertThat(processedAfterRecovery).isGreaterThanOrEqualTo(1);
        assertThat(moderationWorker.getConsecutiveAiFailures()).isZero();
        assertThat(moderationWorker.getNextPollAllowedAt()).isEqualTo(Instant.EPOCH);
    }

    // =========================================================================
    // 5. Thực thể đã bị DELETED_BY_AUTHOR -> SUCCEEDED + STALE_IGNORED, không gọi AI
    // =========================================================================

    @Test
    void deletedByAuthorEntity_markedStaleIgnoredWithoutCallingAi() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết sắp bị xóa mềm", t0);
        ModerationJobEntity job = enqueuePostJob(post, t0);

        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?",
                post.getId()
        );

        int processed = moderationWorker.pollOnceAndAwait(t0);

        assertThat(processed).isEqualTo(1);
        verifyNoInteractions(aiModerationClient);

        ModerationJobEntity reloadedJob = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(reloadedJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedJob.getClaimToken()).isNull();
        assertThat(reloadedJob.getLeaseUntil()).isNull();
        assertThat(aiAnalysisRepository.findByJobId(job.getId())).isEmpty();
    }

    // =========================================================================
    // 6. Regression tests cho các bản vá review P3-03
    // =========================================================================

    @Test
    void pollOnceNoArg_usesPostAiTimestampForNextRetryAndCircuitBreaker() {
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1).truncatedTo(ChronoUnit.SECONDS);
        PostEntity p1 = createPost(user1Id, "Bài lỗi timeout #1", createdAt);
        PostEntity p2 = createPost(user1Id, "Bài lỗi timeout #2", createdAt);
        PostEntity p3 = createPost(user1Id, "Bài lỗi timeout #3", createdAt);
        ModerationJobEntity job1 = enqueuePostJob(p1, createdAt);
        enqueuePostJob(p2, createdAt);
        enqueuePostJob(p3, createdAt);

        AtomicReference<Instant> afterSlowAiFailure = new AtomicReference<>();
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    Thread.sleep(250);
                    afterSlowAiFailure.set(Instant.now());
                    throw new AiModerationException("Read timed out", null, true);
                });

        Instant beforePoll = Instant.now();
        int processed = moderationWorker.pollOnceAndAwait();

        assertThat(processed).isEqualTo(3);
        assertThat(afterSlowAiFailure.get()).isNotNull();
        assertThat(afterSlowAiFailure.get()).isAfter(beforePoll.plusMillis(200));

        // Mốc next_retry_at (+5s) phải tính SAU khi gọi AI thất bại, không phải mốc trước khi poll
        ModerationJobEntity reloadedJob1 = moderationJobRepository.findById(job1.getId()).orElseThrow();
        assertThat(reloadedJob1.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(reloadedJob1.getNextRetryAt().toInstant())
                .isAfterOrEqualTo(beforePoll.plusMillis(5200));

        // Mốc circuit-breaker nextPollAllowedAt (+5s) cũng phải tính SAU khi gọi AI thất bại
        assertThat(moderationWorker.getConsecutiveAiFailures()).isEqualTo(3);
        assertThat(moderationWorker.getNextPollAllowedAt())
                .isAfterOrEqualTo(beforePoll.plusMillis(5200));
    }

    @Test
    void failedPermanentlyPostFallback_evictsPostDetailsCacheAfterCommit() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết cần evict cache sau fallback", t0);
        jdbcTemplate.update("UPDATE posts SET risk_tier = 'LOW' WHERE id = ?", post.getId());
        ModerationJobEntity job = enqueuePostJob(post, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", job.getId());

        // Làm nóng cache postDetails trước khi worker chạy fallback
        PublicPostSnapshot cachedBefore = postCacheService.getPostSnapshot(post.getId());
        assertThat(cachedBefore).isNotNull();
        assertThat(cachedBefore.reviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(cachedBefore.riskTier()).isEqualTo(RiskTier.LOW.name());

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenThrow(new AiModerationException("AI down", null, true));

        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(1);

        // Cache đã được evict sau commit -> snapshot đọc lại phải phản ánh ngay UNKNOWN & QUEUED
        PublicPostSnapshot snapshotAfter = postCacheService.getPostSnapshot(post.getId());
        assertThat(snapshotAfter).isNotNull();
        assertThat(snapshotAfter.riskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(snapshotAfter.reviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
    }

    @Test
    void failedPermanently_preservesAppealedTierWeight70ForPostCommentAndDirectMessage() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // POST đang APPEALED -> giữ W_tier = 70.0 (không hạ xuống 15.0)
        PostEntity appealedPost = createPost(user1Id, "Bài đang kháng nghị", t0);
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'APPEALED' WHERE id = ?",
                appealedPost.getId()
        );
        ModerationJobEntity postJob = enqueuePostJob(appealedPost, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", postJob.getId());

        // COMMENT đang APPEALED -> giữ W_tier = 70.0
        CommentEntity appealedComment = createComment(appealedPost.getId(), user2Id, "Bình luận đang kháng nghị", t0);
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'HIDDEN', review_status = 'APPEALED' WHERE id = ?",
                appealedComment.getId()
        );
        ModerationJobEntity commentJob = enqueueCommentJob(appealedComment, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", commentJob.getId());

        // DIRECT_MESSAGE đang APPEALED -> giữ review_status = APPEALED & W_tier = 70.0
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        DirectMessageEntity appealedDm = createDirectMessage(conv.getId(), user1Id, null, "Tin nhắn đang kháng nghị", t0);
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HIDDEN', review_status = 'APPEALED' WHERE id = ?",
                appealedDm.getId()
        );
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, 1, ?, 'Đề nghị xem xét lại', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                appealedDm.getId(),
                user1Id,
                t0
        );
        ModerationJobEntity dmJob = enqueueDirectMessageJob(appealedDm, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", dmJob.getId());

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenThrow(new AiModerationException("AI unavailable", null, true));

        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(3);

        PostEntity reloadedPost = postRepository.findById(appealedPost.getId()).orElseThrow();
        assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.APPEALED.name());
        assertThat(reloadedPost.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedPost.getPriorityScore()).isCloseTo(70.0, within(0.1));

        CommentEntity reloadedComment = commentRepository.findById(appealedComment.getId()).orElseThrow();
        assertThat(reloadedComment.getReviewStatus()).isEqualTo(ReviewStatus.APPEALED.name());
        assertThat(reloadedComment.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedComment.getPriorityScore()).isCloseTo(70.0, within(0.1));

        DirectMessageEntity reloadedDm = directMessageRepository.findById(appealedDm.getId()).orElseThrow();
        assertThat(reloadedDm.getReviewStatus()).isEqualTo(ReviewStatus.APPEALED.name());
        assertThat(reloadedDm.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedDm.getPriorityScore()).isCloseTo(70.0, within(0.1));
    }

    @Test
    void mediaResolutionError_recordsFailureWithoutTrippingAiCircuitBreaker() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post1 = createPost(user1Id, "Bài có ảnh lỗi đường dẫn #1", t0);
        MediaFileEntity brokenMedia1 = createMedia(user1Id, "sha-broken-path-1", t0);
        jdbcTemplate.update(
                "UPDATE media_files SET post_id = ?, storage_path = '../escape-1.jpg' WHERE id = ?",
                post1.getId(),
                brokenMedia1.getId()
        );
        ModerationJobEntity retryJob = enqueuePostJob(post1, t0);

        PostEntity post2 = createPost(user1Id, "Bài có ảnh lỗi đường dẫn #2 (hết lượt thử)", t0.plusSeconds(1));
        MediaFileEntity brokenMedia2 = createMedia(user1Id, "sha-broken-path-2", t0.plusSeconds(1));
        jdbcTemplate.update(
                "UPDATE media_files SET post_id = ?, storage_path = '../escape-2.jpg' WHERE id = ?",
                post2.getId(),
                brokenMedia2.getId()
        );
        ModerationJobEntity finalFailJob = enqueuePostJob(post2, t0.plusSeconds(1));
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", finalFailJob.getId());

        int processed = moderationWorker.pollOnceAndAwait(t0.plusSeconds(2));

        assertThat(processed).isEqualTo(2);
        verifyNoInteractions(aiModerationClient);

        // Lỗi phân giải media cục bộ tuyệt đối không làm tăng bộ đếm circuit-breaker của AI Service
        assertThat(moderationWorker.getConsecutiveAiFailures()).isZero();
        assertThat(moderationWorker.getNextPollAllowedAt()).isEqualTo(Instant.EPOCH);

        ModerationJobEntity reloadedRetryJob = moderationJobRepository.findById(retryJob.getId()).orElseThrow();
        assertThat(reloadedRetryJob.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(reloadedRetryJob.getAttempts()).isEqualTo(1);
        assertThat(reloadedRetryJob.getNextRetryAt()).isEqualTo(t0.plusSeconds(7));
        assertThat(reloadedRetryJob.getLastError()).contains("media");

        ModerationJobEntity reloadedFinalFailJob = moderationJobRepository.findById(finalFailJob.getId()).orElseThrow();
        assertThat(reloadedFinalFailJob.getStatus()).isEqualTo(ModerationJobStatus.FAILED_PERMANENTLY.name());
        assertThat(reloadedFinalFailJob.getOutcome()).isEqualTo(ModerationJobOutcome.FAILED.name());
        assertThat(reloadedFinalFailJob.getAttempts()).isEqualTo(4);

        PostEntity reloadedPost2 = postRepository.findById(post2.getId()).orElseThrow();
        assertThat(reloadedPost2.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedPost2.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());
        assertThat(reloadedPost2.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
    }

    @Test
    void phase3StaleGuard_marksStaleIgnoredWithoutInsertingAnalysisWhenRevisionOrDecisionVersionChangesMidFlight() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // Case A: tác giả sửa bài tăng content_revision (1 -> 2) ngay trong lúc AI đang xử lý ở Pha 2
        PostEntity revisedPost = createPost(user1Id, "Nội dung phiên bản 1", t0);
        ModerationJobEntity revJob = enqueuePostJob(revisedPost, t0);

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    jdbcTemplate.update(
                            "UPDATE posts SET content_revision = 2, body = 'Nội dung phiên bản 2' WHERE id = ?",
                            revisedPost.getId()
                    );
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.91, "TOXIC", "HIDE");
                });

        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(1);

        ModerationJobEntity reloadedRevJob = moderationJobRepository.findById(revJob.getId()).orElseThrow();
        assertThat(reloadedRevJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedRevJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedRevJob.getClaimToken()).isNull();
        assertThat(reloadedRevJob.getLeaseUntil()).isNull();
        assertThat(aiAnalysisRepository.findByJobId(revJob.getId())).isEmpty();

        PostEntity reloadedRevisedPost = postRepository.findById(revisedPost.getId()).orElseThrow();
        assertThat(reloadedRevisedPost.getContentRevision()).isEqualTo(2);
        assertThat(reloadedRevisedPost.getBody()).isEqualTo("Nội dung phiên bản 2");
        assertThat(reloadedRevisedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());

        // Case B: Moderator chốt quyết định tăng decision_version (1 -> 2) ngay trong lúc AI đang xử lý ở Pha 2
        Mockito.reset(aiModerationClient);
        PostEntity decidedPost = createPost(user1Id, "Bài đã được Mod quyết định trước AI", t0.plusSeconds(1));
        ModerationJobEntity decJob = enqueuePostJob(decidedPost, t0.plusSeconds(1));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    jdbcTemplate.update(
                            "UPDATE posts SET decision_version = 2, visibility_status = 'HIDDEN', review_status = 'RESOLVED' WHERE id = ?",
                            decidedPost.getId()
                    );
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.05, "CLEAN", "ALLOW");
                });

        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(2))).isEqualTo(1);

        ModerationJobEntity reloadedDecJob = moderationJobRepository.findById(decJob.getId()).orElseThrow();
        assertThat(reloadedDecJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedDecJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(aiAnalysisRepository.findByJobId(decJob.getId())).isEmpty();

        PostEntity reloadedDecidedPost = postRepository.findById(decidedPost.getId()).orElseThrow();
        assertThat(reloadedDecidedPost.getDecisionVersion()).isEqualTo(2);
        assertThat(reloadedDecidedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedDecidedPost.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
    }

    // =========================================================================
    // Helper methods
    // =========================================================================

    private PostEntity createPost(UUID authorId, String body, OffsetDateTime now) {
        PostEntity post = new PostEntity(UUID.randomUUID(), authorId, null, null, body, null, null, now);
        return postRepository.save(post);
    }

    private CommentEntity createComment(UUID postId, UUID authorId, String body, OffsetDateTime now) {
        CommentEntity comment = new CommentEntity(
                UUID.randomUUID(),
                postId,
                null,
                authorId,
                body,
                0,
                null,
                null,
                now
        );
        return commentRepository.save(comment);
    }

    private ConversationEntity createDirectConversation(UUID u1, UUID u2, OffsetDateTime now) {
        ConversationEntity conv = new ConversationEntity(
                UUID.randomUUID(),
                ConversationType.DIRECT.name(),
                null,
                null,
                null,
                null,
                now
        );
        conversationRepository.save(conv);
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u1, ConversationRoleCode.MEMBER.name(), null, now));
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u2, ConversationRoleCode.MEMBER.name(), null, now));
        return conv;
    }

    private MediaFileEntity createMedia(UUID uploaderId, String sha256, OffsetDateTime now) {
        MediaFileEntity media = new MediaFileEntity(
                UUID.randomUUID(),
                uploaderId,
                sha256 + ".jpg",
                "image/jpeg",
                1024L,
                sha256,
                now
        );
        return mediaFileRepository.save(media);
    }

    private DirectMessageEntity createDirectMessage(
            UUID conversationId,
            UUID senderId,
            UUID mediaId,
            String body,
            OffsetDateTime now
    ) {
        DirectMessageEntity msg = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                senderId,
                mediaId,
                body,
                null,
                null,
                now
        );
        return directMessageRepository.save(msg);
    }

    private ModerationJobEntity enqueuePostJob(PostEntity post, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForPost(post, now));
    }

    private ModerationJobEntity enqueueCommentJob(CommentEntity comment, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForComment(comment, now));
    }

    private ModerationJobEntity enqueueDirectMessageJob(DirectMessageEntity msg, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForDirectMessage(msg, now));
    }

    private static AiAdvisoryResponse sampleAdvisoryResponse(
            String requestId,
            String contentId,
            double score,
            String label,
            String suggestedAction
    ) {
        return new AiAdvisoryResponse(
                "1.0",
                requestId,
                contentId,
                "visobert-v1.1",
                "vi-lexicon-v1",
                0.41,
                score,
                label,
                suggestedAction,
                "advisory",
                null,
                false,
                List.of(),
                new AiSourceScoresDto(score, null, null, null),
                List.of(),
                List.of("clean_context"),
                "Advisory output",
                "2026-12-30T08:00:00Z"
        );
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("""
                TRUNCATE TABLE
                    ai_analyses,
                    moderation_jobs,
                    moderation_claims,
                    moderation_decisions,
                    reports,
                    appeals,
                    audit_logs,
                    comment_likes,
                    comments,
                    post_likes,
                    direct_messages,
                    conversation_participants,
                    conversations,
                    media_files,
                    posts,
                    group_members,
                    groups,
                    friendships,
                    profiles,
                    user_roles,
                    users
                CASCADE
                """);
    }
}
