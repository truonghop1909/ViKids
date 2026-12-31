package com.vikids.social.moderation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.audit.AuditService;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.chat.entity.ConversationEntity;
import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.repository.ConversationRepository;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.comment.dto.CommentDtos.UpdateCommentRequest;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.comment.service.CommentService;
import com.vikids.social.common.enums.ConversationRoleCode;
import com.vikids.social.common.enums.ConversationType;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ModerationJobOutcome;
import com.vikids.social.common.enums.ModerationJobStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.ModerationDtos.BuiltModerationContext;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.AiAnalysisEntity;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.policy.PolicyEngine;
import com.vikids.social.moderation.policy.PriorityScoreService;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.repository.ModerationClaimRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.service.ModerationAutoAssignService;
import com.vikids.social.moderation.service.ModerationJobEnqueueService;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.AiModerationClient.AiModerationException;
import com.vikids.social.moderation.worker.ContextBuilderService;
import com.vikids.social.moderation.worker.LockedModerationTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.CommentTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.DirectMessageTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.PostTarget;
import com.vikids.social.moderation.worker.ModerationJobProcessor;
import com.vikids.social.moderation.worker.ModerationJobProcessor.CompletionOutcome;
import com.vikids.social.moderation.worker.ModerationJobProcessor.FailureOutcome;
import com.vikids.social.moderation.worker.ModerationWorker;
import com.vikids.social.moderation.worker.StaleModerationGuard;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostDtos.UpdatePostRequest;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.post.PostService;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(StaleAndHumanDecisionGuardIntegrationTest.RecordingProcessorConfig.class)
class StaleAndHumanDecisionGuardIntegrationTest {

    record HookInvocation(
            UUID jobId,
            EntityType entityType,
            UUID entityId,
            int lockedContentRevision,
            int lockedDecisionVersion,
            Class<? extends LockedModerationTarget> targetClass
    ) {}

    // Subclass @Primary nội bộ test để ghi nhận chính xác lời gọi applyPolicyDecisionHook
    // bên trong cùng @Transactional thật mà không đưa code test vào src/main
    static class RecordingModerationJobProcessor extends ModerationJobProcessor {

        private final List<HookInvocation> hookInvocations = new CopyOnWriteArrayList<>();

        RecordingModerationJobProcessor(
                ModerationJobRepository moderationJobRepository,
                ModerationClaimRepository moderationClaimRepository,
                AiAnalysisRepository aiAnalysisRepository,
                StaleModerationGuard staleModerationGuard,
                PostRepository postRepository,
                PostCacheService postCacheService,
                CommentRepository commentRepository,
                DirectMessageRepository directMessageRepository,
                MediaFileRepository mediaFileRepository,
                PolicyEngine policyEngine,
                PriorityScoreService priorityScoreService,
                SpamStrikeAndAggregationService spamStrikeAndAggregationService,
                ModerationAutoAssignService moderationAutoAssignService,
                ModerationRealtimeEventPublisher realtimeEventPublisher,
                AuditService auditService,
                JdbcTemplate jdbcTemplate,
                ViKidsProperties properties
        ) {
            super(
                    moderationJobRepository,
                    moderationClaimRepository,
                    aiAnalysisRepository,
                    staleModerationGuard,
                    postRepository,
                    postCacheService,
                    commentRepository,
                    directMessageRepository,
                    mediaFileRepository,
                    policyEngine,
                    priorityScoreService,
                    spamStrikeAndAggregationService,
                    moderationAutoAssignService,
                    realtimeEventPublisher,
                    auditService,
                    jdbcTemplate,
                    properties
            );
        }

        @Override
        protected void applyPolicyDecisionHook(
                ModerationJobEntity job,
                LockedModerationTarget lockedTarget,
                AiAnalysisEntity analysis,
                AiAdvisoryResponse response,
                OffsetDateTime now
        ) {
            hookInvocations.add(new HookInvocation(
                    job.getId(),
                    lockedTarget.entityType(),
                    lockedTarget.entityId(),
                    lockedTarget.contentRevision(),
                    lockedTarget.decisionVersion(),
                    lockedTarget.getClass()
            ));
            super.applyPolicyDecisionHook(job, lockedTarget, analysis, response, now);
        }

        List<HookInvocation> getHookInvocations() {
            return List.copyOf(hookInvocations);
        }

        void clearHookInvocations() {
            hookInvocations.clear();
        }
    }

    @TestConfiguration
    static class RecordingProcessorConfig {
        @Bean
        @Primary
        RecordingModerationJobProcessor recordingModerationJobProcessor(
                ModerationJobRepository moderationJobRepository,
                ModerationClaimRepository moderationClaimRepository,
                AiAnalysisRepository aiAnalysisRepository,
                StaleModerationGuard staleModerationGuard,
                PostRepository postRepository,
                PostCacheService postCacheService,
                CommentRepository commentRepository,
                DirectMessageRepository directMessageRepository,
                MediaFileRepository mediaFileRepository,
                PolicyEngine policyEngine,
                PriorityScoreService priorityScoreService,
                SpamStrikeAndAggregationService spamStrikeAndAggregationService,
                ModerationAutoAssignService moderationAutoAssignService,
                ModerationRealtimeEventPublisher realtimeEventPublisher,
                AuditService auditService,
                JdbcTemplate jdbcTemplate,
                ViKidsProperties properties
        ) {
            return new RecordingModerationJobProcessor(
                    moderationJobRepository,
                    moderationClaimRepository,
                    aiAnalysisRepository,
                    staleModerationGuard,
                    postRepository,
                    postCacheService,
                    commentRepository,
                    directMessageRepository,
                    mediaFileRepository,
                    policyEngine,
                    priorityScoreService,
                    spamStrikeAndAggregationService,
                    moderationAutoAssignService,
                    realtimeEventPublisher,
                    auditService,
                    jdbcTemplate,
                    properties
            );
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ModerationWorker moderationWorker;

    @Autowired
    private RecordingModerationJobProcessor jobProcessor;

    @Autowired
    private ContextBuilderService contextBuilderService;

    @Autowired
    private ModerationJobEnqueueService enqueueService;

    @Autowired
    private ModerationJobRepository moderationJobRepository;

    @Autowired
    private AiAnalysisRepository aiAnalysisRepository;

    @Autowired
    private PostService postService;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private CommentService commentService;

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
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @MockitoBean
    private AiModerationClient aiModerationClient;

    private UUID user1Id;
    private UUID user2Id;
    private String user1Token;
    private AuthenticatedUser user1Principal;

    @BeforeEach
    void setUp() throws Exception {
        Mockito.reset(aiModerationClient);
        moderationWorker.resetCircuitBreaker();
        jobProcessor.clearHookInvocations();
        cleanupDatabase();
        clearAllCaches();
        devDataSeeder.seedDefaultAccounts();
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        user1Token = loginAndGetToken("user1", "User1234!");
        user1Principal = new AuthenticatedUser(
                user1Id,
                "user1",
                Role.USER.name(),
                UserStatus.ACTIVE.name(),
                OffsetDateTime.now(ZoneOffset.UTC).minusHours(48),
                UUID.randomUUID().toString(),
                Instant.now().plusSeconds(3600)
        );
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        moderationWorker.resetCircuitBreaker();
        jobProcessor.clearHookInvocations();
        cleanupDatabase();
        clearAllCaches();
    }

    // =========================================================================
    // 1. Pre-AI Guard ở Pha 2 (POST, COMMENT, DIRECT_MESSAGE) — 0 lời gọi HTTP sang AI
    // =========================================================================

    @Test
    void preAiStaleGuard_postRevisionHumanDecisionDeletedAndMissing_skipsAiCallAndPreservesEntity() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // 1a. Lệch content_revision (job rev 1 nhưng post đã lên rev 2)
        PostEntity editedPost = createPost(user1Id, "Nội dung rev 2 đã chỉnh sửa", t0);
        jdbcTemplate.update("UPDATE posts SET content_revision = 2 WHERE id = ?", editedPost.getId());
        ModerationJobEntity revStaleJob = saveRawJob(EntityType.POST, editedPost.getId(), 1, 1, t0);

        BuiltModerationContext revCtx = contextBuilderService.buildContext(revStaleJob).orElseThrow();
        assertThat(revCtx.isStale()).isTrue();
        assertThat(revCtx.revisionMismatch()).isTrue();
        assertThat(revCtx.decisionVersionMismatch()).isFalse();
        assertThat(revCtx.staleReason()).isEqualTo(StaleReason.REVISION_MISMATCH);
        assertThat(revCtx.payload()).isNull();

        // 1b. Lệch expected_decision_version (Moderator đã chốt HIDE trước khi Worker chạy)
        PostEntity modDecidedPost = createPost(user1Id, "Bài đã bị Mod ẩn trước AI", t0.plusSeconds(1));
        jdbcTemplate.update(
                """
                UPDATE posts
                SET visibility_status = 'HIDDEN',
                    review_status = 'RESOLVED',
                    risk_tier = 'HIGH',
                    priority_score = 88.5,
                    policy_version = 'v1.0',
                    decision_version = 2
                WHERE id = ?
                """,
                modDecidedPost.getId()
        );
        ModerationJobEntity humanStaleJob = saveRawJob(EntityType.POST, modDecidedPost.getId(), 1, 1, t0.plusSeconds(1));

        BuiltModerationContext humanCtx = contextBuilderService.buildContext(humanStaleJob).orElseThrow();
        assertThat(humanCtx.isStale()).isTrue();
        assertThat(humanCtx.decisionVersionMismatch()).isTrue();
        assertThat(humanCtx.staleReason()).isEqualTo(StaleReason.HUMAN_DECISION_OVERRIDDEN);
        assertThat(humanCtx.payload()).isNull();

        // 1c. Thực thể DELETED_BY_AUTHOR & thực thể không tồn tại (missing)
        PostEntity deletedPost = createPost(user1Id, "Bài đã xóa mềm", t0.plusSeconds(2));
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", deletedPost.getId());
        ModerationJobEntity deletedJob = saveRawJob(EntityType.POST, deletedPost.getId(), 1, 1, t0.plusSeconds(2));
        ModerationJobEntity missingJob = saveRawJob(EntityType.POST, UUID.randomUUID(), 1, 1, t0.plusSeconds(3));

        assertThat(contextBuilderService.buildContext(deletedJob)).isEmpty();
        assertThat(contextBuilderService.buildContext(missingJob)).isEmpty();

        // Worker xử lý cả 4 job -> chốt ngay SUCCEEDED/STALE_IGNORED, tuyệt đối 0 lời gọi AI & 0 hook
        int processed = moderationWorker.pollOnceAndAwait(t0.plusSeconds(5));
        assertThat(processed).isEqualTo(4);
        verifyNoInteractions(aiModerationClient);
        assertThat(jobProcessor.getHookInvocations()).isEmpty();

        for (UUID jobId : List.of(revStaleJob.getId(), humanStaleJob.getId(), deletedJob.getId(), missingJob.getId())) {
            assertJobStaleIgnored(jobId, 0);
            assertThat(aiAnalysisRepository.findByJobId(jobId)).isEmpty();
        }

        // Trạng thái thực thể Mod quyết định được giữ nguyên 100%
        PostEntity reloadedDecided = postRepository.findById(modDecidedPost.getId()).orElseThrow();
        assertThat(reloadedDecided.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedDecided.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedDecided.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedDecided.getPriorityScore()).isEqualTo(88.5);
        assertThat(reloadedDecided.getPolicyVersion()).isEqualTo("v1.0");
        assertThat(reloadedDecided.getDecisionVersion()).isEqualTo(2);
    }

    @Test
    void preAiStaleGuard_commentAndDirectMessage_skipsAiCallAndMarksStaleIgnored() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity parentPost = createPost(user1Id, "Bài gốc cho comment pre-AI", t0);

        // COMMENT lệch content_revision
        CommentEntity editedComment = createComment(parentPost.getId(), user1Id, "Bình luận rev 2", t0);
        jdbcTemplate.update("UPDATE comments SET content_revision = 2 WHERE id = ?", editedComment.getId());
        ModerationJobEntity commentRevJob = saveRawJob(EntityType.COMMENT, editedComment.getId(), 1, 1, t0);

        BuiltModerationContext commentRevCtx = contextBuilderService.buildContext(commentRevJob).orElseThrow();
        assertThat(commentRevCtx.isStale()).isTrue();
        assertThat(commentRevCtx.staleReason()).isEqualTo(StaleReason.REVISION_MISMATCH);

        // COMMENT bị Moderator chốt APPROVE (decision_version = 2)
        CommentEntity modComment = createComment(parentPost.getId(), user2Id, "Bình luận Mod đã duyệt", t0.plusSeconds(1));
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'PUBLISHED', review_status = 'APPROVED', decision_version = 2 WHERE id = ?",
                modComment.getId()
        );
        ModerationJobEntity commentModJob = saveRawJob(EntityType.COMMENT, modComment.getId(), 1, 1, t0.plusSeconds(1));

        BuiltModerationContext commentModCtx = contextBuilderService.buildContext(commentModJob).orElseThrow();
        assertThat(commentModCtx.isStale()).isTrue();
        assertThat(commentModCtx.staleReason()).isEqualTo(StaleReason.HUMAN_DECISION_OVERRIDDEN);

        // DIRECT_MESSAGE bị Moderator chốt HIDE (decision_version = 2) và 1 DM bị DELETED_BY_AUTHOR
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        DirectMessageEntity modDm = createDirectMessage(conv.getId(), user1Id, null, "Tin nhắn Mod đã ẩn", t0.plusSeconds(2));
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'CRITICAL', decision_version = 2 WHERE id = ?",
                modDm.getId()
        );
        ModerationJobEntity dmModJob = saveRawJob(EntityType.DIRECT_MESSAGE, modDm.getId(), 1, 1, t0.plusSeconds(2));

        BuiltModerationContext dmModCtx = contextBuilderService.buildContext(dmModJob).orElseThrow();
        assertThat(dmModCtx.isStale()).isTrue();
        assertThat(dmModCtx.staleReason()).isEqualTo(StaleReason.HUMAN_DECISION_OVERRIDDEN);

        DirectMessageEntity deletedDm = createDirectMessage(conv.getId(), user2Id, null, "Tin nhắn đã xóa", t0.plusSeconds(3));
        jdbcTemplate.update("UPDATE direct_messages SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", deletedDm.getId());
        ModerationJobEntity dmDeletedJob = saveRawJob(EntityType.DIRECT_MESSAGE, deletedDm.getId(), 1, 1, t0.plusSeconds(3));
        assertThat(contextBuilderService.buildContext(dmDeletedJob)).isEmpty();

        int processed = moderationWorker.pollOnceAndAwait(t0.plusSeconds(5));
        assertThat(processed).isEqualTo(4);
        verifyNoInteractions(aiModerationClient);
        assertThat(jobProcessor.getHookInvocations()).isEmpty();

        for (UUID jobId : List.of(commentRevJob.getId(), commentModJob.getId(), dmModJob.getId(), dmDeletedJob.getId())) {
            assertJobStaleIgnored(jobId, 0);
            assertThat(aiAnalysisRepository.findByJobId(jobId)).isEmpty();
        }

        CommentEntity reloadedModComment = commentRepository.findById(modComment.getId()).orElseThrow();
        assertThat(reloadedModComment.getReviewStatus()).isEqualTo(ReviewStatus.APPROVED.name());
        assertThat(reloadedModComment.getDecisionVersion()).isEqualTo(2);

        DirectMessageEntity reloadedModDm = directMessageRepository.findById(modDm.getId()).orElseThrow();
        assertThat(reloadedModDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedModDm.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedModDm.getDecisionVersion()).isEqualTo(2);
    }

    // =========================================================================
    // 2. In-Flight Stale Revision (PATCH thật nâng rev 1 -> 2 trong lúc AI đang chạy)
    // =========================================================================

    @Test
    void inFlightStaleRevision_postRealPatchDuringAiCall_marksRev1StaleWithoutHookAndAppliesRev2() throws Exception {
        UUID postId = createPostViaApi("Nội dung bài viết phiên bản 1");
        ModerationJobEntity rev1Job = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.POST.name(), postId)
                .getFirst();
        assertThat(rev1Job.getContentRevision()).isEqualTo(1);

        // Trong lúc AI đang chạy cho rev 1, tác giả thực hiện PATCH thật nâng content_revision lên 2
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    if (payload.contentRevision() == 1) {
                        clearRateLimitCaches();
                        mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(objectMapper.writeValueAsString(Map.of("body", "Nội dung bài viết phiên bản 2 an toàn"))))
                                .andExpect(status().isOk());
                        return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.96, "TOXIC", "HIDE");
                    }
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.08, "CLEAN", "ALLOW");
                });

        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(1);

        // Job rev 1 phải chốt SUCCEEDED + STALE_IGNORED, không gọi applyPolicyDecisionHook, không lưu ai_analyses
        assertJobStaleIgnored(rev1Job.getId(), 0);
        assertThat(aiAnalysisRepository.findByJobId(rev1Job.getId())).isEmpty();
        assertThat(jobProcessor.getHookInvocations()).isEmpty();

        // Bài viết rev 2 hoàn toàn không bị ghi đè bởi kết quả TOXIC của rev 1
        PostEntity postAfterRev1 = postRepository.findById(postId).orElseThrow();
        assertThat(postAfterRev1.getContentRevision()).isEqualTo(2);
        assertThat(postAfterRev1.getBody()).isEqualTo("Nội dung bài viết phiên bản 2 an toàn");
        assertThat(postAfterRev1.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(postAfterRev1.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(postAfterRev1.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());

        // Đợt poll kế tiếp chạy job rev 2 -> APPLIED & truyền đúng PostTarget(FOR UPDATE) vào applyPolicyDecisionHook
        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(1))).isEqualTo(1);

        ModerationJobEntity rev2Job = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.POST.name(), postId)
                .stream()
                .filter(j -> j.getContentRevision() == 2)
                .findFirst()
                .orElseThrow();
        assertThat(rev2Job.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(rev2Job.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
        assertThat(aiAnalysisRepository.findByJobId(rev2Job.getId())).isPresent();

        assertThat(jobProcessor.getHookInvocations()).hasSize(1);
        HookInvocation hook = jobProcessor.getHookInvocations().getFirst();
        assertThat(hook.jobId()).isEqualTo(rev2Job.getId());
        assertThat(hook.entityType()).isEqualTo(EntityType.POST);
        assertThat(hook.entityId()).isEqualTo(postId);
        assertThat(hook.lockedContentRevision()).isEqualTo(2);
        assertThat(hook.targetClass()).isEqualTo(PostTarget.class);
    }

    @Test
    void inFlightStaleRevision_commentRealPatchDuringAiCall_marksRev1StaleWithoutHookAndAppliesRev2() throws Exception {
        UUID postId = createPostViaApi("Bài gốc cho race condition bình luận");
        // Đánh dấu job bài gốc hoàn tất để chỉ tập trung kiểm thử job của bình luận
        ModerationJobEntity postJob = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.POST.name(), postId)
                .getFirst();
        jdbcTemplate.update("UPDATE moderation_jobs SET status = 'SUCCEEDED', outcome = 'APPLIED' WHERE id = ?", postJob.getId());

        UUID commentId = createCommentViaApi(postId, "Bình luận phiên bản 1");
        ModerationJobEntity rev1Job = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.COMMENT.name(), commentId)
                .getFirst();

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    if (payload.contentRevision() == 1) {
                        clearRateLimitCaches();
                        mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận phiên bản 2 lịch sự"))))
                                .andExpect(status().isOk());
                        return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.94, "TOXIC", "HIDE");
                    }
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.05, "CLEAN", "ALLOW");
                });

        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        assertThat(moderationWorker.pollOnceAndAwait(t0)).isEqualTo(1);

        assertJobStaleIgnored(rev1Job.getId(), 0);
        assertThat(aiAnalysisRepository.findByJobId(rev1Job.getId())).isEmpty();
        assertThat(jobProcessor.getHookInvocations()).isEmpty();

        CommentEntity commentAfterRev1 = commentRepository.findById(commentId).orElseThrow();
        assertThat(commentAfterRev1.getContentRevision()).isEqualTo(2);
        assertThat(commentAfterRev1.getBody()).isEqualTo("Bình luận phiên bản 2 lịch sự");
        assertThat(commentAfterRev1.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(commentAfterRev1.getRiskTier()).isEqualTo(RiskTier.UNKNOWN.name());

        // Chạy job rev 2 -> APPLIED & nhận đúng CommentTarget đã khóa FOR UPDATE
        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(1))).isEqualTo(1);

        ModerationJobEntity rev2Job = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.COMMENT.name(), commentId)
                .stream()
                .filter(j -> j.getContentRevision() == 2)
                .findFirst()
                .orElseThrow();
        assertThat(rev2Job.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(rev2Job.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
        assertThat(jobProcessor.getHookInvocations()).hasSize(1);
        assertThat(jobProcessor.getHookInvocations().getFirst().targetClass()).isEqualTo(CommentTarget.class);
        assertThat(jobProcessor.getHookInvocations().getFirst().lockedContentRevision()).isEqualTo(2);
    }

    // =========================================================================
    // 3. In-Flight Human Decision & DELETED_BY_AUTHOR (POST, COMMENT, DIRECT_MESSAGE)
    // =========================================================================

    @Test
    void inFlightHumanDecision_moderatorHidesDuringAiCall_preservesDecisionAcrossPostCommentAndDirectMessage() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        PostEntity post = createPost(user1Id, "Bài viết chờ AI nhưng Mod chốt HIDE trước", t0);
        ModerationJobEntity postJob = enqueuePostJob(post, t0);

        CommentEntity comment = createComment(post.getId(), user2Id, "Bình luận chờ AI nhưng Mod chốt HIDE trước", t0.plusSeconds(1));
        ModerationJobEntity commentJob = enqueueCommentJob(comment, t0.plusSeconds(1));

        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        MediaFileEntity dmMedia = createMedia(user1Id, "sha-dm-human-race", t0);
        DirectMessageEntity dm = createDirectMessage(conv.getId(), user1Id, dmMedia.getId(), "Ảnh chat Mod chốt HIDE trước", t0.plusSeconds(2));
        ModerationJobEntity dmJob = enqueueDirectMessageJob(dm, t0.plusSeconds(2));

        // Một DIRECT_MESSAGE khác còn fresh để xác minh hook nhận đúng DirectMessageTarget khi không stale
        MediaFileEntity freshMedia = createMedia(user2Id, "sha-dm-fresh", t0.plusSeconds(3));
        DirectMessageEntity freshDm = createDirectMessage(conv.getId(), user2Id, freshMedia.getId(), "Ảnh chat hợp lệ", t0.plusSeconds(3));
        ModerationJobEntity freshDmJob = enqueueDirectMessageJob(freshDm, t0.plusSeconds(3));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    UUID targetId = UUID.fromString(payload.contentId());
                    if (targetId.equals(post.getId())) {
                        jdbcTemplate.update(
                                """
                                UPDATE posts
                                SET visibility_status = 'HIDDEN',
                                    review_status = 'RESOLVED',
                                    risk_tier = 'HIGH',
                                    priority_score = 92.5,
                                    policy_version = 'v1.0',
                                    decision_version = 2
                                WHERE id = ?
                                """,
                                post.getId()
                        );
                    } else if (targetId.equals(comment.getId())) {
                        jdbcTemplate.update(
                                """
                                UPDATE comments
                                SET visibility_status = 'HIDDEN',
                                    review_status = 'RESOLVED',
                                    risk_tier = 'HIGH',
                                    priority_score = 91.0,
                                    policy_version = 'v1.0',
                                    decision_version = 2
                                WHERE id = ?
                                """,
                                comment.getId()
                        );
                    } else if (targetId.equals(dm.getId())) {
                        jdbcTemplate.update(
                                """
                                UPDATE direct_messages
                                SET visibility_status = 'HIDDEN',
                                    review_status = 'RESOLVED',
                                    risk_tier = 'CRITICAL',
                                    priority_score = 95.0,
                                    policy_version = 'v1.0',
                                    decision_version = 2
                                WHERE id = ?
                                """,
                                dm.getId()
                        );
                    }
                    // AI trả CLEAN/ALLOW trái ngược với quyết định HIDE của Moderator
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.04, "CLEAN", "ALLOW");
                });

        int processed = moderationWorker.pollOnceAndAwait(t0.plusSeconds(5));
        assertThat(processed).isEqualTo(4);

        // 3 job bị Moderator chốt trước đều thành SUCCEEDED + STALE_IGNORED, không có ai_analyses
        for (UUID staleJobId : List.of(postJob.getId(), commentJob.getId(), dmJob.getId())) {
            assertJobStaleIgnored(staleJobId, 0);
            assertThat(aiAnalysisRepository.findByJobId(staleJobId)).isEmpty();
        }

        // Chỉ duy nhất freshDmJob đi qua applyPolicyDecisionHook với DirectMessageTarget
        assertThat(jobProcessor.getHookInvocations()).hasSize(1);
        HookInvocation freshHook = jobProcessor.getHookInvocations().getFirst();
        assertThat(freshHook.jobId()).isEqualTo(freshDmJob.getId());
        assertThat(freshHook.entityType()).isEqualTo(EntityType.DIRECT_MESSAGE);
        assertThat(freshHook.entityId()).isEqualTo(freshDm.getId());
        assertThat(freshHook.targetClass()).isEqualTo(DirectMessageTarget.class);

        // Bảo toàn tuyệt đối toàn bộ cột quyết định của Moderator trên cả POST, COMMENT & DIRECT_MESSAGE
        PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
        assertThat(reloadedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedPost.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedPost.getPriorityScore()).isEqualTo(92.5);
        assertThat(reloadedPost.getPolicyVersion()).isEqualTo("v1.0");
        assertThat(reloadedPost.getDecisionVersion()).isEqualTo(2);

        CommentEntity reloadedComment = commentRepository.findById(comment.getId()).orElseThrow();
        assertThat(reloadedComment.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedComment.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedComment.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedComment.getPriorityScore()).isEqualTo(91.0);
        assertThat(reloadedComment.getPolicyVersion()).isEqualTo("v1.0");
        assertThat(reloadedComment.getDecisionVersion()).isEqualTo(2);

        DirectMessageEntity reloadedDm = directMessageRepository.findById(dm.getId()).orElseThrow();
        assertThat(reloadedDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedDm.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedDm.getRiskTier()).isEqualTo(RiskTier.CRITICAL.name());
        assertThat(reloadedDm.getPriorityScore()).isEqualTo(95.0);
        assertThat(reloadedDm.getPolicyVersion()).isEqualTo("v1.0");
        assertThat(reloadedDm.getDecisionVersion()).isEqualTo(2);
    }

    @Test
    void inFlightDeletedByAuthor_marksStaleIgnoredWithoutHookAcrossPostCommentAndDirectMessage() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết bị xóa khi AI đang chạy", t0);
        ModerationJobEntity postJob = enqueuePostJob(post, t0);

        CommentEntity comment = createComment(post.getId(), user2Id, "Bình luận bị xóa khi AI đang chạy", t0.plusSeconds(1));
        ModerationJobEntity commentJob = enqueueCommentJob(comment, t0.plusSeconds(1));

        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        DirectMessageEntity dm = createDirectMessage(conv.getId(), user1Id, null, "Tin nhắn bị xóa khi AI đang chạy", t0.plusSeconds(2));
        ModerationJobEntity dmJob = enqueueDirectMessageJob(dm, t0.plusSeconds(2));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    UUID targetId = UUID.fromString(payload.contentId());
                    if (targetId.equals(post.getId())) {
                        jdbcTemplate.update("UPDATE posts SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", post.getId());
                    } else if (targetId.equals(comment.getId())) {
                        jdbcTemplate.update("UPDATE comments SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", comment.getId());
                    } else if (targetId.equals(dm.getId())) {
                        jdbcTemplate.update("UPDATE direct_messages SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", dm.getId());
                    }
                    return sampleAdvisoryResponse(payload.requestId(), payload.contentId(), 0.85, "TOXIC", "FLAG");
                });

        assertThat(moderationWorker.pollOnceAndAwait(t0.plusSeconds(3))).isEqualTo(3);
        assertThat(jobProcessor.getHookInvocations()).isEmpty();

        for (UUID jobId : List.of(postJob.getId(), commentJob.getId(), dmJob.getId())) {
            assertJobStaleIgnored(jobId, 0);
            assertThat(aiAnalysisRepository.findByJobId(jobId)).isEmpty();
        }
        assertThat(postRepository.findById(post.getId()).orElseThrow().getVisibilityStatus())
                .isEqualTo(VisibilityStatus.DELETED_BY_AUTHOR.name());
        assertThat(commentRepository.findById(comment.getId()).orElseThrow().getVisibilityStatus())
                .isEqualTo(VisibilityStatus.DELETED_BY_AUTHOR.name());
        assertThat(directMessageRepository.findById(dm.getId()).orElseThrow().getVisibilityStatus())
                .isEqualTo(VisibilityStatus.DELETED_BY_AUTHOR.name());
    }

    // =========================================================================
    // 4. In-Flight Failure (`recordFailure`), Expired Lease (`recoverExpiredLeases`) & `claim_token`
    // =========================================================================

    @Test
    void inFlightAiFailure_onStaleJobs_returnsStaleIgnoredWithoutRetryFailedPermanentlyOrFakeAudit() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // 4a. POST (attempts = 0): AI ném lỗi 503 sau khi tác giả tăng content_revision -> KHÔNG đẩy RETRY_WAIT
        PostEntity post = createPost(user1Id, "Bài viết lỗi AI sau khi sửa", t0);
        ModerationJobEntity postJob = enqueuePostJob(post, t0);

        // 4b. COMMENT (attempts = 3 - lượt cuối): AI ném lỗi sau khi Mod chốt decision_version = 2 -> KHÔNG FAILED_PERMANENTLY / KHÔNG AI_MODERATION_FAILED
        CommentEntity comment = createComment(post.getId(), user2Id, "Bình luận lỗi AI lượt cuối sau khi Mod chốt", t0.plusSeconds(1));
        ModerationJobEntity commentJob = enqueueCommentJob(comment, t0.plusSeconds(1));
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3, last_error = 'Previous transient 503' WHERE id = ?", commentJob.getId());

        // 4c. DIRECT_MESSAGE (attempts = 3 - lượt cuối): gọi trực tiếp recordFailure sau khi Mod chốt HIDE -> trả FailureOutcome.STALE_IGNORED
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        DirectMessageEntity dm = createDirectMessage(conv.getId(), user1Id, null, "Tin nhắn lỗi AI sau khi Mod chốt", t0.plusSeconds(2));
        ModerationJobEntity dmJob = enqueueDirectMessageJob(dm, t0.plusSeconds(2));
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", dmJob.getId());

        // Claim riêng dmJob trước rồi sửa DM để kiểm chứng trực tiếp giá trị trả về FailureOutcome.STALE_IGNORED
        List<ModerationJobEntity> allClaimed = jobProcessor.claimNextBatch(3, t0.plusSeconds(3));
        assertThat(allClaimed).hasSize(3);
        ModerationJobEntity claimedDmJob = allClaimed.stream()
                .filter(j -> j.getId().equals(dmJob.getId()))
                .findFirst()
                .orElseThrow();
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'HIGH', priority_score = 80.0, decision_version = 2 WHERE id = ?",
                dm.getId()
        );
        FailureOutcome dmFailureOutcome = jobProcessor.recordFailure(
                claimedDmJob.getId(),
                claimedDmJob.getClaimToken(),
                "AI timeout",
                t0.plusSeconds(4)
        );
        assertThat(dmFailureOutcome).isEqualTo(FailureOutcome.STALE_IGNORED);

        // Xử lý 2 job còn lại (POST rev mismatch & COMMENT human decision) qua ModerationWorker khi AI ném lỗi
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    UUID targetId = UUID.fromString(payload.contentId());
                    if (targetId.equals(post.getId())) {
                        jdbcTemplate.update("UPDATE posts SET content_revision = 2, risk_tier = 'LOW' WHERE id = ?", post.getId());
                    } else if (targetId.equals(comment.getId())) {
                        jdbcTemplate.update(
                                "UPDATE comments SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'HIGH', priority_score = 77.0, decision_version = 2 WHERE id = ?",
                                comment.getId()
                        );
                    }
                    throw new AiModerationException("AI Service HTTP 503", null, true);
                });

        for (ModerationJobEntity claimed : allClaimed) {
            if (!claimed.getId().equals(dmJob.getId())) {
                moderationWorker.processClaimedJob(claimed, t0.plusSeconds(5));
            }
        }

        // Cả 3 job chốt SUCCEEDED / STALE_IGNORED, attempts KHÔNG tăng, last_error bị dọn sạch
        assertJobStaleIgnored(postJob.getId(), 0);
        assertJobStaleIgnored(commentJob.getId(), 3);
        assertJobStaleIgnored(dmJob.getId(), 3);

        // Tuyệt đối không sinh bản ghi AI_MODERATION_FAILED giả trong audit_logs
        Integer fakeFailedAudits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE event_type = 'AI_MODERATION_FAILED'",
                Integer.class
        );
        assertThat(fakeFailedAudits).isZero();

        // Không thực thể nào bị ghi đè risk_tier / review_status / priority_score
        PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
        assertThat(reloadedPost.getRiskTier()).isEqualTo(RiskTier.LOW.name());
        assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());

        CommentEntity reloadedComment = commentRepository.findById(comment.getId()).orElseThrow();
        assertThat(reloadedComment.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedComment.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedComment.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedComment.getPriorityScore()).isEqualTo(77.0);

        DirectMessageEntity reloadedDm = directMessageRepository.findById(dm.getId()).orElseThrow();
        assertThat(reloadedDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedDm.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
        assertThat(reloadedDm.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedDm.getPriorityScore()).isEqualTo(80.0);
    }

    @Test
    void recoverExpiredLeases_staleJobsMarkedStaleIgnoredWhileFreshJobScheduledForRetry() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        PostEntity staleRevPost = createPost(user1Id, "Bài viết quá lease đã sửa rev", t0);
        ModerationJobEntity staleRevPostJob = enqueuePostJob(staleRevPost, t0);
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", staleRevPostJob.getId());

        CommentEntity staleModComment = createComment(staleRevPost.getId(), user2Id, "Bình luận quá lease đã bị Mod ẩn", t0.plusSeconds(1));
        ModerationJobEntity staleModCommentJob = enqueueCommentJob(staleModComment, t0.plusSeconds(1));
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 1 WHERE id = ?", staleModCommentJob.getId());

        ConversationEntity conv = createDirectConversation(user1Id, user2Id, t0);
        DirectMessageEntity staleModDm = createDirectMessage(conv.getId(), user1Id, null, "Tin nhắn quá lease đã bị Mod ẩn", t0.plusSeconds(2));
        ModerationJobEntity staleModDmJob = enqueueDirectMessageJob(staleModDm, t0.plusSeconds(2));
        jdbcTemplate.update("UPDATE moderation_jobs SET attempts = 3 WHERE id = ?", staleModDmJob.getId());

        PostEntity freshPost = createPost(user1Id, "Bài viết quá lease vẫn còn hợp lệ", t0.plusSeconds(3));
        ModerationJobEntity freshPostJob = enqueuePostJob(freshPost, t0.plusSeconds(3));

        // Claim cả 4 job ở t0+5s (chuyển PROCESSING)
        List<ModerationJobEntity> claimed = jobProcessor.claimNextBatch(4, t0.plusSeconds(5));
        assertThat(claimed).hasSize(4);

        // Trong lúc 4 job đang treo PROCESSING, 3 thực thể đầu đổi phiên bản / bị Moderator quyết định
        jdbcTemplate.update("UPDATE posts SET content_revision = 2, risk_tier = 'LOW' WHERE id = ?", staleRevPost.getId());
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'HIGH', decision_version = 2 WHERE id = ?",
                staleModComment.getId()
        );
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'CRITICAL', decision_version = 2 WHERE id = ?",
                staleModDm.getId()
        );

        // Quá lease (+96s) -> recoverExpiredLeases thu hồi cả 4 job
        OffsetDateTime expiredAt = t0.plusSeconds(100);
        int recovered = moderationWorker.recoverExpiredLeases(expiredAt);
        assertThat(recovered).isEqualTo(4);

        // 3 job stale chốt ngay SUCCEEDED / STALE_IGNORED, attempts không tăng, 0 AI_MODERATION_FAILED
        assertJobStaleIgnored(staleRevPostJob.getId(), 3);
        assertJobStaleIgnored(staleModCommentJob.getId(), 1);
        assertJobStaleIgnored(staleModDmJob.getId(), 3);

        Integer fakeFailedAudits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE event_type = 'AI_MODERATION_FAILED'",
                Integer.class
        );
        assertThat(fakeFailedAudits).isZero();

        // 1 job còn hợp lệ chuyển sang RETRY_WAIT với attempts = 1 và next_retry_at = +5s
        ModerationJobEntity reloadedFreshJob = moderationJobRepository.findById(freshPostJob.getId()).orElseThrow();
        assertThat(reloadedFreshJob.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
        assertThat(reloadedFreshJob.getAttempts()).isEqualTo(1);
        assertThat(reloadedFreshJob.getNextRetryAt()).isEqualTo(expiredAt.plusSeconds(5));
        assertThat(reloadedFreshJob.getClaimToken()).isNull();
        assertThat(reloadedFreshJob.getLeaseUntil()).isNull();

        // Bảo toàn trạng thái của 3 thực thể stale
        assertThat(postRepository.findById(staleRevPost.getId()).orElseThrow().getRiskTier())
                .isEqualTo(RiskTier.LOW.name());
        assertThat(commentRepository.findById(staleModComment.getId()).orElseThrow().getVisibilityStatus())
                .isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(directMessageRepository.findById(staleModDm.getId()).orElseThrow().getVisibilityStatus())
                .isEqualTo(VisibilityStatus.HIDDEN.name());
    }

    @Test
    void markStaleIgnored_withMismatchedClaimToken_returnsClaimLostWithoutTouchingActiveJob() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết kiểm tra claim token", t0);
        ModerationJobEntity job = enqueuePostJob(post, t0);

        ModerationJobEntity claimed = jobProcessor.claimNextBatch(1, t0).getFirst();
        UUID wrongToken = UUID.randomUUID();

        CompletionOutcome outcome = jobProcessor.markStaleIgnored(
                claimed.getId(),
                wrongToken,
                StaleReason.REVISION_MISMATCH,
                t0.plusSeconds(1)
        );

        assertThat(outcome).isEqualTo(CompletionOutcome.CLAIM_LOST);
        ModerationJobEntity unchanged = moderationJobRepository.findById(job.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(unchanged.getClaimToken()).isEqualTo(claimed.getClaimToken());
    }

    // =========================================================================
    // 5. Concurrent Lock-Ordering & No-Deadlock Stress Test (POST & COMMENT)
    // =========================================================================

    @Test
    void concurrentUpdateAndPhase3CompleteSuccess_neverDeadlocksAndEndsInConsistentState() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 5a. 6 vòng race đồng thời thật giữa PostService.updatePost (posts -> moderation_jobs QUEUED/RETRY_WAIT)
            //     và ModerationJobProcessor.completeSuccess (moderation_jobs PROCESSING -> posts)
            for (int round = 1; round <= 6; round++) {
                jobProcessor.clearHookInvocations();
                OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
                PostEntity post = createPost(user1Id, "Race post round " + round + " rev 1", t0);
                ModerationJobEntity job = enqueuePostJob(post, t0);
                ModerationJobEntity claimed = jobProcessor.claimNextBatch(1, t0).getFirst();
                assertThat(claimed.getId()).isEqualTo(job.getId());

                CyclicBarrier barrier = new CyclicBarrier(2);
                int currentRound = round;
                Future<?> patchFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return postService.updatePost(
                            user1Principal,
                            post.getId(),
                            new UpdatePostRequest("Race post round " + currentRound + " rev 2")
                    );
                });
                Future<CompletionOutcome> completeFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.completeSuccess(
                            claimed.getId(),
                            claimed.getClaimToken(),
                            sampleAdvisoryResponse(job.getRequestId().toString(), post.getId().toString(), 0.12, "CLEAN", "ALLOW"),
                            t0.plusSeconds(1)
                    );
                });

                patchFuture.get(10, TimeUnit.SECONDS);
                CompletionOutcome outcome = completeFuture.get(10, TimeUnit.SECONDS);

                assertThat(outcome).isIn(CompletionOutcome.APPLIED, CompletionOutcome.STALE_IGNORED);
                PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
                assertThat(reloadedPost.getContentRevision()).isEqualTo(2);

                ModerationJobEntity reloadedRev1 = moderationJobRepository.findById(job.getId()).orElseThrow();
                assertThat(reloadedRev1.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
                if (outcome == CompletionOutcome.STALE_IGNORED) {
                    assertThat(reloadedRev1.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isEmpty();
                    assertThat(jobProcessor.getHookInvocations()).isEmpty();
                } else {
                    assertThat(reloadedRev1.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isPresent();
                    assertThat(jobProcessor.getHookInvocations()).hasSize(1);
                }

                Optional<ModerationJobEntity> rev2JobOpt = moderationJobRepository.findActiveJobForRevision(
                        EntityType.POST.name(),
                        post.getId(),
                        2
                );
                assertThat(rev2JobOpt).isPresent();
                assertThat(rev2JobOpt.get().getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
                // Đóng job rev 2 sau khi đối chứng để vòng lặp kế tiếp chỉ claim đúng job rev 1 của vòng đó
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'SUCCEEDED', outcome = 'APPLIED' WHERE id = ?",
                        rev2JobOpt.get().getId()
                );
            }

            // 5b. 4 vòng race đồng thời thật giữa CommentService.updateComment và ModerationJobProcessor.completeSuccess
            OffsetDateTime baseNow = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
            PostEntity hostPost = createPost(user1Id, "Bài viết gốc cho race comment", baseNow);
            for (int round = 1; round <= 4; round++) {
                jobProcessor.clearHookInvocations();
                OffsetDateTime t0 = baseNow.plusSeconds(round);
                CommentEntity comment = createComment(hostPost.getId(), user1Id, "Race comment round " + round + " rev 1", t0);
                ModerationJobEntity job = enqueueCommentJob(comment, t0);
                ModerationJobEntity claimed = jobProcessor.claimNextBatch(1, t0).getFirst();
                assertThat(claimed.getId()).isEqualTo(job.getId());

                CyclicBarrier barrier = new CyclicBarrier(2);
                int currentRound = round;
                Future<?> patchFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return commentService.updateComment(
                            user1Principal,
                            comment.getId(),
                            new UpdateCommentRequest("Race comment round " + currentRound + " rev 2")
                    );
                });
                Future<CompletionOutcome> completeFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.completeSuccess(
                            claimed.getId(),
                            claimed.getClaimToken(),
                            sampleAdvisoryResponse(job.getRequestId().toString(), comment.getId().toString(), 0.15, "CLEAN", "ALLOW"),
                            t0.plusSeconds(1)
                    );
                });

                patchFuture.get(10, TimeUnit.SECONDS);
                CompletionOutcome outcome = completeFuture.get(10, TimeUnit.SECONDS);

                assertThat(outcome).isIn(CompletionOutcome.APPLIED, CompletionOutcome.STALE_IGNORED);
                CommentEntity reloadedComment = commentRepository.findById(comment.getId()).orElseThrow();
                assertThat(reloadedComment.getContentRevision()).isEqualTo(2);

                ModerationJobEntity reloadedRev1 = moderationJobRepository.findById(job.getId()).orElseThrow();
                assertThat(reloadedRev1.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
                if (outcome == CompletionOutcome.STALE_IGNORED) {
                    assertThat(reloadedRev1.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isEmpty();
                    assertThat(jobProcessor.getHookInvocations()).isEmpty();
                } else {
                    assertThat(reloadedRev1.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isPresent();
                    assertThat(jobProcessor.getHookInvocations()).hasSize(1);
                }

                Optional<ModerationJobEntity> rev2JobOpt = moderationJobRepository.findActiveJobForRevision(
                        EntityType.COMMENT.name(),
                        comment.getId(),
                        2
                );
                assertThat(rev2JobOpt).isPresent();
                assertThat(rev2JobOpt.get().getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
                // Đóng job rev 2 sau khi đối chứng để vòng lặp kế tiếp chỉ claim đúng job rev 1 của vòng đó
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'SUCCEEDED', outcome = 'APPLIED' WHERE id = ?",
                        rev2JobOpt.get().getId()
                );
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDeleteAndRecoverExpiredLeases_neverDeadlocksAndEndsInConsistentState() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 5c-a1. PostService.deletePost chạy song song với ModerationJobProcessor.completeSuccess
            for (int round = 1; round <= 4; round++) {
                jobProcessor.clearHookInvocations();
                OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
                PostEntity post = createPost(user1Id, "Race delete vs completeSuccess round " + round, t0);
                ModerationJobEntity job = enqueuePostJob(post, t0);
                ModerationJobEntity claimed = jobProcessor.claimNextBatch(1, t0).getFirst();
                assertThat(claimed.getId()).isEqualTo(job.getId());

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> deleteFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    postService.deletePost(user1Principal, post.getId());
                    return null;
                });
                Future<CompletionOutcome> completeFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.completeSuccess(
                            claimed.getId(),
                            claimed.getClaimToken(),
                            sampleAdvisoryResponse(job.getRequestId().toString(), post.getId().toString(), 0.12, "CLEAN", "ALLOW"),
                            t0.plusSeconds(1)
                    );
                });

                deleteFuture.get(10, TimeUnit.SECONDS);
                CompletionOutcome outcome = completeFuture.get(10, TimeUnit.SECONDS);

                assertThat(outcome).isIn(CompletionOutcome.APPLIED, CompletionOutcome.STALE_IGNORED);
                PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
                assertThat(reloadedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.DELETED_BY_AUTHOR.name());
                assertThat(reloadedPost.getDecisionVersion()).isEqualTo(2);

                ModerationJobEntity reloadedJob = moderationJobRepository.findById(job.getId()).orElseThrow();
                assertThat(reloadedJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
                assertThat(reloadedJob.getClaimToken()).isNull();
                assertThat(reloadedJob.getLeaseUntil()).isNull();
                if (outcome == CompletionOutcome.STALE_IGNORED) {
                    assertThat(reloadedJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isEmpty();
                    assertThat(jobProcessor.getHookInvocations()).isEmpty();
                } else {
                    assertThat(reloadedJob.getOutcome()).isEqualTo(ModerationJobOutcome.APPLIED.name());
                    assertThat(aiAnalysisRepository.findByJobId(job.getId())).isPresent();
                    assertThat(jobProcessor.getHookInvocations()).hasSize(1);
                }
            }

            // 5c-a2. PostService.deletePost chạy song song với ModerationJobProcessor.recordFailure (lượt thử cuối)
            for (int round = 1; round <= 4; round++) {
                OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
                PostEntity post = createPost(user1Id, "Race delete vs recordFailure round " + round, t0);
                ModerationJobEntity job = enqueuePostJob(post, t0);
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET attempts = 3, last_error = 'Prior 503' WHERE id = ?",
                        job.getId()
                );
                ModerationJobEntity claimed = jobProcessor.claimNextBatch(1, t0).getFirst();
                assertThat(claimed.getId()).isEqualTo(job.getId());

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> deleteFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    postService.deletePost(user1Principal, post.getId());
                    return null;
                });
                Future<FailureOutcome> failureFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.recordFailure(
                            claimed.getId(),
                            claimed.getClaimToken(),
                            "AI Service HTTP 503",
                            t0.plusSeconds(1)
                    );
                });

                deleteFuture.get(10, TimeUnit.SECONDS);
                FailureOutcome failureOutcome = failureFuture.get(10, TimeUnit.SECONDS);

                assertThat(failureOutcome).isIn(FailureOutcome.FAILED_PERMANENTLY, FailureOutcome.STALE_IGNORED);
                PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
                assertThat(reloadedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.DELETED_BY_AUTHOR.name());
                assertThat(reloadedPost.getDecisionVersion()).isEqualTo(2);

                Integer failedAuditCount = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'AI_MODERATION_FAILED'",
                        Integer.class,
                        post.getId()
                );
                if (failureOutcome == FailureOutcome.STALE_IGNORED) {
                    assertJobStaleIgnored(job.getId(), 3);
                    assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
                    assertThat(failedAuditCount).isZero();
                } else {
                    ModerationJobEntity reloadedJob = moderationJobRepository.findById(job.getId()).orElseThrow();
                    assertThat(reloadedJob.getStatus()).isEqualTo(ModerationJobStatus.FAILED_PERMANENTLY.name());
                    assertThat(reloadedJob.getOutcome()).isEqualTo(ModerationJobOutcome.FAILED.name());
                    assertThat(reloadedJob.getAttempts()).isEqualTo(4);
                    assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.RESOLVED.name());
                    assertThat(failedAuditCount).isEqualTo(1);
                }
            }

            // 5c-b. 2 luồng recoverExpiredLeases chạy song song trên 4 job quá lease có 2 thực thể đích giao nhau
            // với thứ tự lease_until đảo chiều (postB rev1, postA rev1, postA rev2, postB rev2) để kiểm chứng sắp xếp (entityType, entityId)
            for (int round = 1; round <= 4; round++) {
                OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
                PostEntity firstPost = createPost(user1Id, "Recover overlap A round " + round, t0);
                PostEntity secondPost = createPost(user1Id, "Recover overlap B round " + round, t0);
                PostEntity postA = firstPost.getId().compareTo(secondPost.getId()) < 0 ? firstPost : secondPost;
                PostEntity postB = postA == firstPost ? secondPost : firstPost;
                jdbcTemplate.update(
                        "UPDATE posts SET content_revision = 2 WHERE id IN (?, ?)",
                        postA.getId(),
                        postB.getId()
                );

                ModerationJobEntity jobBRev1 = saveRawJob(EntityType.POST, postB.getId(), 1, 1, t0);
                ModerationJobEntity jobARev1 = saveRawJob(EntityType.POST, postA.getId(), 1, 1, t0);
                ModerationJobEntity jobARev2 = saveRawJob(EntityType.POST, postA.getId(), 2, 1, t0);
                ModerationJobEntity jobBRev2 = saveRawJob(EntityType.POST, postB.getId(), 2, 1, t0);

                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = ?, last_error = 'Stale stall' WHERE id = ?",
                        UUID.randomUUID(), t0.minusSeconds(40), jobBRev1.getId()
                );
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = ?, last_error = 'Stale stall' WHERE id = ?",
                        UUID.randomUUID(), t0.minusSeconds(30), jobARev1.getId()
                );
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = ? WHERE id = ?",
                        UUID.randomUUID(), t0.minusSeconds(20), jobARev2.getId()
                );
                jdbcTemplate.update(
                        "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = ? WHERE id = ?",
                        UUID.randomUUID(), t0.minusSeconds(10), jobBRev2.getId()
                );

                OffsetDateTime expiredCheckTime = t0.plusSeconds(1);
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<Integer> recover1 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.recoverExpiredLeases(2, expiredCheckTime);
                });
                Future<Integer> recover2 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return jobProcessor.recoverExpiredLeases(2, expiredCheckTime);
                });

                int count1 = recover1.get(10, TimeUnit.SECONDS);
                int count2 = recover2.get(10, TimeUnit.SECONDS);
                assertThat(count1 + count2).isEqualTo(4);

                // 2 job rev 1 (đã lệch revision) chốt SUCCEEDED / STALE_IGNORED và dọn sạch last_error
                assertJobStaleIgnored(jobARev1.getId(), 0);
                assertJobStaleIgnored(jobBRev1.getId(), 0);

                // 2 job rev 2 (còn hợp lệ) chuyển sang RETRY_WAIT với attempts = 1 và next_retry_at = +5s
                for (UUID freshJobId : List.of(jobARev2.getId(), jobBRev2.getId())) {
                    ModerationJobEntity reloadedFresh = moderationJobRepository.findById(freshJobId).orElseThrow();
                    assertThat(reloadedFresh.getStatus()).isEqualTo(ModerationJobStatus.RETRY_WAIT.name());
                    assertThat(reloadedFresh.getAttempts()).isEqualTo(1);
                    assertThat(reloadedFresh.getClaimToken()).isNull();
                    assertThat(reloadedFresh.getLeaseUntil()).isNull();
                    assertThat(reloadedFresh.getNextRetryAt()).isEqualTo(expiredCheckTime.plusSeconds(5));
                    assertThat(reloadedFresh.getLastError()).contains("lease expired");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private void assertJobStaleIgnored(UUID jobId, int expectedAttempts) {
        ModerationJobEntity reloaded = moderationJobRepository.findById(jobId).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloaded.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloaded.getAttempts()).isEqualTo(expectedAttempts);
        assertThat(reloaded.getClaimToken()).isNull();
        assertThat(reloaded.getLeaseUntil()).isNull();
        assertThat(reloaded.getNextRetryAt()).isNull();
        assertThat(reloaded.getLastError()).isNull();
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", username,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("accessToken")
                .asText();
    }

    private UUID createPostViaApi(String body) throws Exception {
        clearRateLimitCaches();
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", body))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createCommentViaApi(UUID postId, String body) throws Exception {
        clearRateLimitCaches();
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", body))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private PostEntity createPost(UUID authorId, String body, OffsetDateTime now) {
        return postRepository.save(new PostEntity(UUID.randomUUID(), authorId, null, null, body, null, null, now));
    }

    private CommentEntity createComment(UUID postId, UUID authorId, String body, OffsetDateTime now) {
        return commentRepository.save(new CommentEntity(
                UUID.randomUUID(),
                postId,
                null,
                authorId,
                body,
                0,
                null,
                null,
                now
        ));
    }

    private ConversationEntity createDirectConversation(UUID u1, UUID u2, OffsetDateTime now) {
        ConversationEntity conv = new ConversationEntity(
                UUID.randomUUID(),
                ConversationType.DIRECT.name(),
                null,
                null,
                u1,
                now,
                now
        );
        conversationRepository.save(conv);
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u1, ConversationRoleCode.MEMBER.name(), now, now));
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u2, ConversationRoleCode.MEMBER.name(), now, now));
        return conv;
    }

    private MediaFileEntity createMedia(UUID uploaderId, String sha256, OffsetDateTime now) {
        UUID mediaId = UUID.randomUUID();
        MediaFileEntity media = new MediaFileEntity(
                mediaId,
                uploaderId,
                mediaId + ".jpg",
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
        return directMessageRepository.save(new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                senderId,
                mediaId,
                body,
                null,
                null,
                now
        ));
    }

    private ModerationJobEntity enqueuePostJob(PostEntity post, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForPost(post, now));
    }

    private ModerationJobEntity enqueueCommentJob(CommentEntity comment, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForComment(comment, now));
    }

    private ModerationJobEntity enqueueDirectMessageJob(DirectMessageEntity dm, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForDirectMessage(dm, now));
    }

    private ModerationJobEntity saveRawJob(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            OffsetDateTime now
    ) {
        return moderationJobRepository.saveAndFlush(new ModerationJobEntity(
                UUID.randomUUID(),
                UUID.randomUUID(),
                entityType.name(),
                entityId,
                contentRevision,
                expectedDecisionVersion,
                "v1.0",
                now
        ));
    }

    private AiAdvisoryResponse sampleAdvisoryResponse(
            String requestId,
            String contentId,
            double score,
            String aiLabel,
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
                aiLabel,
                suggestedAction,
                "advisory",
                null,
                false,
                List.of(),
                new AiSourceScoresDto(score, null, null, null),
                List.of(),
                List.of("test_signal"),
                "Mock advisory response",
                OffsetDateTime.now(ZoneOffset.UTC).toString()
        );
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private void clearRateLimitCaches() {
        for (String name : List.of("rateLimits", "duplicateTexts", "spamCooldowns", "loginLockouts")) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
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
