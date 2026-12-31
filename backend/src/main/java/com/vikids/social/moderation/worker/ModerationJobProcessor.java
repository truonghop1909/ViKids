package com.vikids.social.moderation.worker;

import com.vikids.social.audit.AuditService;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ModerationJobOutcome;
import com.vikids.social.common.enums.ModerationJobStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.AiAnalysisEntity;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.policy.PolicyEngine;
import com.vikids.social.moderation.policy.PolicyEngine.PolicyDecision;
import com.vikids.social.moderation.policy.PolicyEngine.PolicyEvaluationInput;
import com.vikids.social.moderation.policy.PriorityScoreService;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.repository.ModerationClaimRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.service.ModerationAutoAssignService;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedSsePayload;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedSsePayload;
import com.vikids.social.moderation.worker.LockedModerationTarget.CommentTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.DirectMessageTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.PostTarget;
import com.vikids.social.moderation.worker.StaleModerationGuard.StaleGuardResult;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

// Tách riêng các Short Transaction (Pha 1 Claim, Pha 3 Persist & Thu hồi lease) khỏi ModerationWorker
// để tuyệt đối không giữ DB connection khi gọi HTTP sang FastAPI và tránh lỗi proxy self-invocation (RULE-P01 / RULE-D04).
// Bất biến chống deadlock (RULE-C01): Pha 3 luôn khóa moderation_jobs (status = 'PROCESSING') trước rồi mới khóa thực thể đích
// (FOR UPDATE), nên mọi luồng khóa thực thể đích trước (PATCH/DELETE/Moderator decision/SUSPEND_USER) tuyệt đối chỉ được
// cập nhật moderation_jobs ở trạng thái QUEUED/RETRY_WAIT, cấm khóa hoặc cập nhật dòng PROCESSING.
@Service
public class ModerationJobProcessor {

    private static final Logger log = LoggerFactory.getLogger(ModerationJobProcessor.class);

    public static final int[] RETRY_BACKOFF_SECONDS = {5, 15, 30};
    private static final int MAX_LAST_ERROR_LENGTH = 255;
    private static final String SYSTEM_ACTOR_ROLE = "SYSTEM";
    private static final String EVENT_AI_POLICY_APPLIED = "AI_POLICY_APPLIED";
    private static final String EVENT_AI_MODERATION_FAILED = "AI_MODERATION_FAILED";

    private static final String SQL_HAS_OPEN_REPORT_OR_APPEAL = """
            SELECT EXISTS (
                SELECT 1
                FROM reports r
                WHERE r.entity_type = ?
                  AND r.entity_id = ?
                  AND r.status = 'OPEN'
            ) OR EXISTS (
                SELECT 1
                FROM appeals a
                WHERE a.entity_type = ?
                  AND a.entity_id = ?
                  AND a.status = 'OPEN'
            )
            """;

    private static final String SQL_RESOLVE_OPEN_REPORTS = """
            UPDATE reports
            SET status = 'RESOLVED'
            WHERE entity_type = ?
              AND entity_id = ?
              AND status = 'OPEN'
            """;

    public enum CompletionOutcome {
        APPLIED,
        STALE_IGNORED,
        CLAIM_LOST
    }

    public enum FailureOutcome {
        RETRY_SCHEDULED,
        FAILED_PERMANENTLY,
        STALE_IGNORED,
        CLAIM_LOST
    }

    private final ModerationJobRepository moderationJobRepository;
    private final ModerationClaimRepository moderationClaimRepository;
    private final AiAnalysisRepository aiAnalysisRepository;
    private final StaleModerationGuard staleModerationGuard;
    private final PostRepository postRepository;
    private final PostCacheService postCacheService;
    private final CommentRepository commentRepository;
    private final DirectMessageRepository directMessageRepository;
    private final MediaFileRepository mediaFileRepository;
    private final PolicyEngine policyEngine;
    private final PriorityScoreService priorityScoreService;
    private final SpamStrikeAndAggregationService spamStrikeAndAggregationService;
    private final ModerationAutoAssignService moderationAutoAssignService;
    private final ModerationRealtimeEventPublisher realtimeEventPublisher;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;
    private final ViKidsProperties properties;

    public ModerationJobProcessor(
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
        this.moderationJobRepository = moderationJobRepository;
        this.moderationClaimRepository = moderationClaimRepository;
        this.aiAnalysisRepository = aiAnalysisRepository;
        this.staleModerationGuard = staleModerationGuard;
        this.postRepository = postRepository;
        this.postCacheService = postCacheService;
        this.commentRepository = commentRepository;
        this.directMessageRepository = directMessageRepository;
        this.mediaFileRepository = mediaFileRepository;
        this.policyEngine = policyEngine;
        this.priorityScoreService = priorityScoreService;
        this.spamStrikeAndAggregationService = spamStrikeAndAggregationService;
        this.moderationAutoAssignService = moderationAutoAssignService;
        this.realtimeEventPublisher = realtimeEventPublisher;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
    }

    // Pha 1 (Short TX - Claim): khóa chọn lô job bằng FOR UPDATE SKIP LOCKED, cấp claim_token & lease_until rồi commit ngay (RULE-D04)
    @Transactional
    public List<ModerationJobEntity> claimNextBatch(int maxJobs, OffsetDateTime now) {
        if (maxJobs <= 0) {
            return List.of();
        }
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        List<ModerationJobEntity> candidates = moderationJobRepository.claimNextBatchForUpdateSkipLocked(
                maxJobs,
                effectiveNow
        );
        if (candidates.isEmpty()) {
            return List.of();
        }

        int leaseSeconds = resolveLeaseSeconds();
        OffsetDateTime leaseUntil = effectiveNow.plusSeconds(leaseSeconds);
        List<ModerationJobEntity> claimed = new ArrayList<>(candidates.size());
        for (ModerationJobEntity job : candidates) {
            job.setStatus(ModerationJobStatus.PROCESSING.name());
            job.setClaimToken(UUID.randomUUID());
            job.setLeaseUntil(leaseUntil);
            job.setNextRetryAt(null);
            job.setUpdatedAt(effectiveNow);
            claimed.add(job);
        }
        return moderationJobRepository.saveAll(claimed);
    }

    // Pha 3 (Short TX - Thành công): kiểm tra claim_token, khóa thực thể đích FOR UPDATE theo RULE-A03,
    // lưu append-only ai_analyses khi hợp lệ và áp dụng PolicyEngine v1.0 + PriorityScoreService + Audit + Realtime
    @Transactional
    public CompletionOutcome completeSuccess(
            UUID jobId,
            UUID claimToken,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        Optional<ModerationJobEntity> lockedJobOpt = moderationJobRepository.findProcessingByIdAndClaimTokenForUpdate(
                jobId,
                claimToken
        );
        if (lockedJobOpt.isEmpty()) {
            log.warn("Bỏ qua chốt kết quả AI cho job {} vì lease đã hết hạn hoặc claim_token không còn khớp", jobId);
            return CompletionOutcome.CLAIM_LOST;
        }

        ModerationJobEntity job = lockedJobOpt.get();

        // Chốt cứng Stale Revision & Human Decision Guard (RULE-A03):
        // khóa thực thể đích đúng 1 lần bằng FOR UPDATE trước khi ghi ai_analyses hoặc gọi PolicyEngine
        StaleGuardResult guardResult = staleModerationGuard.lockAndEvaluate(job);
        if (guardResult.isStale()) {
            log.info("Bỏ qua áp dụng kết quả AI cho job {} ({}:{}) do stale tại Pha 3 [{}]: expectedRev={}, currentRev={}, expectedDec={}, currentDec={}, visibility={}",
                    job.getId(),
                    job.getEntityType(),
                    job.getEntityId(),
                    guardResult.staleReason(),
                    job.getContentRevision(),
                    guardResult.currentContentRevision(),
                    job.getExpectedDecisionVersion(),
                    guardResult.currentDecisionVersion(),
                    guardResult.currentVisibilityStatus());
            markJobStaleIgnoredInternal(job, effectiveNow);
            return CompletionOutcome.STALE_IGNORED;
        }

        AiAnalysisEntity savedAnalysis = persistAiAnalysisIdempotently(job, response, effectiveNow);

        // Áp dụng PolicyEngine v1.0, PriorityScoreService, Audit, Cache Evict, Lớp 3–4, Auto-Assign & SSE trên đúng thực thể đã khóa FOR UPDATE
        applyPolicyDecisionHook(job, guardResult.target(), savedAnalysis, response, effectiveNow);

        job.setStatus(ModerationJobStatus.SUCCEEDED.name());
        job.setOutcome(ModerationJobOutcome.APPLIED.name());
        job.setClaimToken(null);
        job.setLeaseUntil(null);
        job.setNextRetryAt(null);
        job.setLastError(null);
        job.setUpdatedAt(effectiveNow);
        moderationJobRepository.save(job);
        return CompletionOutcome.APPLIED;
    }

    // Pha 3 (Short TX - Stale/Deleted): chốt STALE_IGNORED khi Pha 2 phát hiện thực thể đã bị xóa hoặc lệch phiên bản
    @Transactional
    public CompletionOutcome markStaleIgnored(UUID jobId, UUID claimToken, OffsetDateTime now) {
        return markStaleIgnored(jobId, claimToken, StaleReason.DELETED_OR_MISSING, now);
    }

    @Transactional
    public CompletionOutcome markStaleIgnored(
            UUID jobId,
            UUID claimToken,
            StaleReason staleReason,
            OffsetDateTime now
    ) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        Optional<ModerationJobEntity> lockedJobOpt = moderationJobRepository.findProcessingByIdAndClaimTokenForUpdate(
                jobId,
                claimToken
        );
        if (lockedJobOpt.isEmpty()) {
            log.warn("Bỏ qua đánh dấu STALE_IGNORED cho job {} vì claim_token không còn hợp lệ", jobId);
            return CompletionOutcome.CLAIM_LOST;
        }
        ModerationJobEntity job = lockedJobOpt.get();
        log.info("Đánh dấu STALE_IGNORED cho job {} ({}:{}) [{}]",
                job.getId(), job.getEntityType(), job.getEntityId(), staleReason);
        markJobStaleIgnoredInternal(job, effectiveNow);
        return CompletionOutcome.STALE_IGNORED;
    }

    // Pha 3 (Short TX - Lỗi AI / Timeout): kiểm tra Stale Guard trước, nếu còn hợp lệ mới tăng attempts / RETRY_WAIT / FAILED_PERMANENTLY
    @Transactional
    public FailureOutcome recordFailure(
            UUID jobId,
            UUID claimToken,
            String errorMessage,
            OffsetDateTime now
    ) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        Optional<ModerationJobEntity> lockedJobOpt = moderationJobRepository.findProcessingByIdAndClaimTokenForUpdate(
                jobId,
                claimToken
        );
        if (lockedJobOpt.isEmpty()) {
            log.warn("Bỏ qua ghi nhận lỗi cho job {} vì lease đã hết hạn hoặc claim_token không còn khớp", jobId);
            return FailureOutcome.CLAIM_LOST;
        }
        return transitionJobAfterFailure(lockedJobOpt.get(), errorMessage, effectiveNow);
    }

    // Thu hồi job PROCESSING bị kẹt quá lease_until bằng FOR UPDATE SKIP LOCKED và chuyển qua đúng vòng đời Stale Guard / retry / fallback (RULE-D04)
    @Transactional
    public int recoverExpiredLeases(int batchSize, OffsetDateTime now) {
        if (batchSize <= 0) {
            return 0;
        }
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        List<ModerationJobEntity> expiredJobs = new ArrayList<>(
                moderationJobRepository.findExpiredProcessingJobsForUpdateSkipLocked(batchSize, effectiveNow)
        );
        // Sắp xếp theo (entityType, entityId) để mọi đợt thu hồi đồng thời luôn khóa thực thể theo cùng một thứ tự toàn phần, tránh deadlock chéo
        expiredJobs.sort(Comparator.comparing(ModerationJobEntity::getEntityType)
                .thenComparing(ModerationJobEntity::getEntityId));
        for (ModerationJobEntity job : expiredJobs) {
            transitionJobAfterFailure(job, "Moderation job lease expired before completion", effectiveNow);
        }
        return expiredJobs.size();
    }

    // Áp dụng đầy đủ PolicyEngine v1.0, PriorityScoreService, AuditLog, Evict Cache, Lớp 3-4, Auto-Dispatch & SSE (P3-05)
    protected void applyPolicyDecisionHook(
            ModerationJobEntity job,
            LockedModerationTarget lockedTarget,
            AiAnalysisEntity analysis,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        switch (lockedTarget) {
            case PostTarget(PostEntity post) -> applyPostPolicyDecision(job, post, analysis, response, now);
            case CommentTarget(CommentEntity comment) -> applyCommentPolicyDecision(job, comment, analysis, response, now);
            case DirectMessageTarget(DirectMessageEntity message) ->
                    applyDirectMessagePolicyDecision(job, message, analysis, response, now);
        }
    }

    private void applyPostPolicyDecision(
            ModerationJobEntity job,
            PostEntity post,
            AiAnalysisEntity analysis,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        boolean hasMedia = mediaFileRepository.existsByPostId(post.getId());
        boolean hasReportOrAppeal = hasOpenReportOrAppeal(EntityType.POST, post.getId(), post.getReviewStatus());

        PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                EntityType.POST,
                post.getVisibilityStatus(),
                post.getReviewStatus(),
                hasMedia,
                hasReportOrAppeal,
                response
        ));

        String beforeVisibility = post.getVisibilityStatus();
        String beforeReviewStatus = post.getReviewStatus();
        String beforeRiskTier = post.getRiskTier();

        String afterVisibility = decision.targetVisibilityStatus().name();
        String afterReviewStatus = decision.targetReviewStatus().name();
        String afterRiskTier = decision.riskTier().name();

        post.setVisibilityStatus(afterVisibility);
        post.setReviewStatus(afterReviewStatus);
        post.setRiskTier(afterRiskTier);
        post.setPolicyVersion(decision.policyVersion());
        double priorityScore = priorityScoreService.recalculateForPost(post, now);
        post.setUpdatedAt(now);
        postRepository.save(post);
        cleanupOrphanClaimsAndReportsOnAutoHide(EntityType.POST, post.getId(), decision);
        job.setPolicyVersion(decision.policyVersion());

        boolean stateChanged = !Objects.equals(beforeVisibility, afterVisibility)
                || !Objects.equals(beforeReviewStatus, afterReviewStatus)
                || !Objects.equals(beforeRiskTier, afterRiskTier);
        if (stateChanged) {
            evictPostDetailsAfterCommit(post.getId());
        }

        recordPolicyAppliedAudit(
                EntityType.POST,
                post.getId(),
                post.getContentRevision(),
                post.getDecisionVersion(),
                beforeVisibility,
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                decision,
                priorityScore,
                job,
                analysis
        );

        dispatchPolicySideEffects(
                EntityType.POST,
                post.getId(),
                post.getAuthorId(),
                null,
                post.getContentRevision(),
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                afterRiskTier,
                priorityScore,
                decision,
                now
        );
    }

    private void applyCommentPolicyDecision(
            ModerationJobEntity job,
            CommentEntity comment,
            AiAnalysisEntity analysis,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        boolean hasReportOrAppeal = hasOpenReportOrAppeal(EntityType.COMMENT, comment.getId(), comment.getReviewStatus());

        PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                EntityType.COMMENT,
                comment.getVisibilityStatus(),
                comment.getReviewStatus(),
                false,
                hasReportOrAppeal,
                response
        ));

        String beforeVisibility = comment.getVisibilityStatus();
        String beforeReviewStatus = comment.getReviewStatus();

        String afterVisibility = decision.targetVisibilityStatus().name();
        String afterReviewStatus = decision.targetReviewStatus().name();
        String afterRiskTier = decision.riskTier().name();

        comment.setVisibilityStatus(afterVisibility);
        comment.setReviewStatus(afterReviewStatus);
        comment.setRiskTier(afterRiskTier);
        comment.setPolicyVersion(decision.policyVersion());
        double priorityScore = priorityScoreService.recalculateForComment(comment, now);
        comment.setUpdatedAt(now);
        commentRepository.save(comment);
        job.setPolicyVersion(decision.policyVersion());

        if (!Objects.equals(beforeVisibility, afterVisibility)) {
            // Bình luận bị rút/ẩn làm thay đổi commentCount hiển thị trên snapshot bài viết cha
            evictPostDetailsAfterCommit(comment.getPostId());
        }

        recordPolicyAppliedAudit(
                EntityType.COMMENT,
                comment.getId(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                beforeVisibility,
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                decision,
                priorityScore,
                job,
                analysis
        );

        dispatchPolicySideEffects(
                EntityType.COMMENT,
                comment.getId(),
                comment.getAuthorId(),
                null,
                comment.getContentRevision(),
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                afterRiskTier,
                priorityScore,
                decision,
                now
        );
    }

    private void applyDirectMessagePolicyDecision(
            ModerationJobEntity job,
            DirectMessageEntity message,
            AiAnalysisEntity analysis,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        boolean hasMedia = message.getMediaId() != null;
        boolean hasReportOrAppeal = hasOpenReportOrAppeal(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getReviewStatus()
        );

        PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                EntityType.DIRECT_MESSAGE,
                message.getVisibilityStatus(),
                message.getReviewStatus(),
                hasMedia,
                hasReportOrAppeal,
                response
        ));

        String beforeVisibility = message.getVisibilityStatus();
        String beforeReviewStatus = message.getReviewStatus();

        String afterVisibility = decision.targetVisibilityStatus().name();
        String afterReviewStatus = decision.targetReviewStatus().name();
        String afterRiskTier = decision.riskTier().name();

        message.setVisibilityStatus(afterVisibility);
        message.setReviewStatus(afterReviewStatus);
        message.setRiskTier(afterRiskTier);
        message.setPolicyVersion(decision.policyVersion());
        double priorityScore = priorityScoreService.recalculateForDirectMessage(message, now);
        directMessageRepository.save(message);
        cleanupOrphanClaimsAndReportsOnAutoHide(EntityType.DIRECT_MESSAGE, message.getId(), decision);
        job.setPolicyVersion(decision.policyVersion());

        recordPolicyAppliedAudit(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getContentRevision(),
                message.getDecisionVersion(),
                beforeVisibility,
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                decision,
                priorityScore,
                job,
                analysis
        );

        dispatchPolicySideEffects(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getSenderId(),
                message.getConversationId(),
                message.getContentRevision(),
                afterVisibility,
                beforeReviewStatus,
                afterReviewStatus,
                afterRiskTier,
                priorityScore,
                decision,
                now
        );
    }

    private void dispatchPolicySideEffects(
            EntityType entityType,
            UUID entityId,
            UUID ownerUserId,
            UUID conversationId,
            int contentRevision,
            String afterVisibility,
            String beforeReviewStatus,
            String afterReviewStatus,
            String afterRiskTier,
            double priorityScore,
            PolicyDecision decision,
            OffsetDateTime now
    ) {
        if (decision.shouldNotifyModerationUpdated()) {
            realtimeEventPublisher.publishModerationUpdated(
                    ownerUserId,
                    conversationId,
                    new ModerationUpdatedSsePayload(
                            entityType.name(),
                            entityId,
                            conversationId,
                            contentRevision,
                            afterVisibility,
                            afterReviewStatus,
                            afterRiskTier,
                            now
                    )
            );
        }

        boolean isQueuedNow = ReviewStatus.QUEUED.name().equals(afterReviewStatus);
        if (isQueuedNow || decision.shouldNotifyQueueUpdated()) {
            realtimeEventPublisher.publishQueueItemUpdated(
                    new QueueItemUpdatedSsePayload(
                            entityType.name(),
                            entityId,
                            afterReviewStatus,
                            afterRiskTier,
                            priorityScore,
                            null,
                            now
                    )
            );
        }

        // Chạy Lớp 3 (Strike Cooldown), Lớp 4 (Gom ca spam USER) & Auto-Assign SAU KHI COMMIT Pha 3:
        // vừa bảo đảm không tạo strike ảo khi TX rollback, vừa tránh đảo thứ tự khóa users <-> content với SUSPEND_USER (RULE-C01)
        boolean newlyEnteredQueued = isQueuedNow && !ReviewStatus.QUEUED.name().equals(beforeReviewStatus);
        boolean shouldRecordStrike = decision.shouldRecordStrike();
        boolean shouldCheckSpamQueue = newlyEnteredQueued;
        boolean shouldAutoAssign = decision.shouldAutoAssign();

        if (shouldRecordStrike || shouldCheckSpamQueue || shouldAutoAssign) {
            runAfterCommit(() -> {
                if (shouldRecordStrike) {
                    try {
                        spamStrikeAndAggregationService.recordStrike(ownerUserId, now);
                    } catch (Exception ex) {
                        log.warn("Lỗi sau commit khi ghi nhận strike Lớp 3 cho user {} ({}:{})",
                                ownerUserId, entityType, entityId, ex);
                    }
                }
                if (shouldCheckSpamQueue) {
                    try {
                        spamStrikeAndAggregationService.checkAndAggregateSpamUser(ownerUserId, now);
                    } catch (Exception ex) {
                        log.warn("Lỗi sau commit khi kiểm tra gom ca spam Lớp 4 cho user {} ({}:{})",
                                ownerUserId, entityType, entityId, ex);
                    }
                }
                if (shouldAutoAssign) {
                    try {
                        moderationAutoAssignService.tryAutoAssign(entityType, entityId, priorityScore);
                    } catch (Exception ex) {
                        log.warn("Lỗi sau commit khi kích hoạt auto-assign cho {}:{}",
                                entityType, entityId, ex);
                    }
                }
            });
        }
    }

    private FailureOutcome transitionJobAfterFailure(
            ModerationJobEntity job,
            String errorMessage,
            OffsetDateTime now
    ) {
        // Chốt cứng RULE-A03 TRƯỚC khi tăng attempts / đẩy RETRY_WAIT / chuyển FAILED_PERMANENTLY:
        // job của phiên bản đã cũ hoặc đã bị Moderator quyết định phải kết thúc ngay STALE_IGNORED và không sinh AI_MODERATION_FAILED giả
        StaleGuardResult guardResult = staleModerationGuard.lockAndEvaluate(job);
        if (guardResult.isStale()) {
            log.info("Bỏ qua retry/fallback cho job {} ({}:{}) do stale sau lỗi/hết lease [{}]: expectedRev={}, currentRev={}, expectedDec={}, currentDec={}, visibility={}",
                    job.getId(),
                    job.getEntityType(),
                    job.getEntityId(),
                    guardResult.staleReason(),
                    job.getContentRevision(),
                    guardResult.currentContentRevision(),
                    job.getExpectedDecisionVersion(),
                    guardResult.currentDecisionVersion(),
                    guardResult.currentVisibilityStatus());
            markJobStaleIgnoredInternal(job, now);
            return FailureOutcome.STALE_IGNORED;
        }

        int nextAttempts = job.getAttempts() + 1;
        String safeError = truncateError(errorMessage);
        int maxRetries = resolveMaxRetries();

        job.setAttempts(nextAttempts);
        job.setClaimToken(null);
        job.setLeaseUntil(null);
        job.setLastError(safeError);
        job.setUpdatedAt(now);

        if (nextAttempts <= maxRetries) {
            int backoffSeconds = resolveRetryBackoffSeconds(nextAttempts);
            job.setStatus(ModerationJobStatus.RETRY_WAIT.name());
            job.setNextRetryAt(now.plusSeconds(backoffSeconds));
            moderationJobRepository.save(job);
            return FailureOutcome.RETRY_SCHEDULED;
        }

        job.setStatus(ModerationJobStatus.FAILED_PERMANENTLY.name());
        job.setOutcome(ModerationJobOutcome.FAILED.name());
        job.setNextRetryAt(null);
        moderationJobRepository.save(job);

        applyFailedPermanentlyFallback(job, guardResult.target(), safeError, now);
        return FailureOutcome.FAILED_PERMANENTLY;
    }

    // Fallback an toàn Publish-First khi AI hết retry: tái sử dụng trực tiếp thực thể đã khóa FOR UPDATE từ StaleModerationGuard,
    // tuyệt đối KHÔNG ẩn oan (giữ nguyên visibility_status), đặt risk_tier = UNKNOWN và tính priority_score qua PriorityScoreService
    private void applyFailedPermanentlyFallback(
            ModerationJobEntity job,
            LockedModerationTarget lockedTarget,
            String lastError,
            OffsetDateTime now
    ) {
        switch (lockedTarget) {
            case PostTarget(PostEntity post) -> applyPostFallback(job, post, lastError, now);
            case CommentTarget(CommentEntity comment) -> applyCommentFallback(job, comment, lastError, now);
            case DirectMessageTarget(DirectMessageEntity message) ->
                    applyDirectMessageFallback(job, message, lastError, now);
        }
    }

    private void applyPostFallback(ModerationJobEntity job, PostEntity post, String lastError, OffsetDateTime now) {
        post.setRiskTier(RiskTier.UNKNOWN.name());
        if (shouldMoveToQueued(post.getReviewStatus())) {
            post.setReviewStatus(ReviewStatus.QUEUED.name());
        }
        double priorityScore = priorityScoreService.recalculateForPost(post, now);
        post.setUpdatedAt(now);
        postRepository.save(post);
        evictPostDetailsAfterCommit(post.getId());

        recordFailedAudit(
                EntityType.POST,
                post.getId(),
                post.getContentRevision(),
                post.getDecisionVersion(),
                post.getVisibilityStatus(),
                post.getReviewStatus(),
                priorityScore,
                job,
                lastError
        );

        dispatchFallbackQueueSideEffects(EntityType.POST, post.getId(), post.getAuthorId(), post.getReviewStatus(), priorityScore, now);
    }

    private void applyCommentFallback(
            ModerationJobEntity job,
            CommentEntity comment,
            String lastError,
            OffsetDateTime now
    ) {
        comment.setRiskTier(RiskTier.UNKNOWN.name());
        if (shouldMoveToQueued(comment.getReviewStatus())) {
            comment.setReviewStatus(ReviewStatus.QUEUED.name());
        }
        // Bình luận kế thừa posts.view_count qua PriorityScoreService thống nhất (docs/02 Mục 5.2)
        double priorityScore = priorityScoreService.recalculateForComment(comment, now);
        comment.setUpdatedAt(now);
        commentRepository.save(comment);

        recordFailedAudit(
                EntityType.COMMENT,
                comment.getId(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                comment.getVisibilityStatus(),
                comment.getReviewStatus(),
                priorityScore,
                job,
                lastError
        );

        dispatchFallbackQueueSideEffects(EntityType.COMMENT, comment.getId(), comment.getAuthorId(), comment.getReviewStatus(), priorityScore, now);
    }

    private void applyDirectMessageFallback(
            ModerationJobEntity job,
            DirectMessageEntity message,
            String lastError,
            OffsetDateTime now
    ) {
        message.setRiskTier(RiskTier.UNKNOWN.name());

        // Chốt cứng RULE-S07: ảnh chat tự quét chưa có Report/Appeal đang OPEN phải giữ review_status = NOT_REQUIRED (Zero-Human-Eyes);
        // chỉ giữ/đẩy QUEUED và tính priority_score khi đã có Report hoặc Appeal đang OPEN
        boolean hasReportOrAppeal = hasOpenReportOrAppeal(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getReviewStatus()
        );
        if (hasReportOrAppeal) {
            if (shouldMoveToQueued(message.getReviewStatus())) {
                message.setReviewStatus(ReviewStatus.QUEUED.name());
            }
        } else {
            message.setReviewStatus(ReviewStatus.NOT_REQUIRED.name());
        }
        double priorityScore = priorityScoreService.recalculateForDirectMessage(message, now);
        directMessageRepository.save(message);

        recordFailedAudit(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getContentRevision(),
                message.getDecisionVersion(),
                message.getVisibilityStatus(),
                message.getReviewStatus(),
                priorityScore,
                job,
                lastError
        );

        if (hasReportOrAppeal) {
            dispatchFallbackQueueSideEffects(
                    EntityType.DIRECT_MESSAGE,
                    message.getId(),
                    message.getSenderId(),
                    message.getReviewStatus(),
                    priorityScore,
                    now
            );
        }
    }

    private void dispatchFallbackQueueSideEffects(
            EntityType entityType,
            UUID entityId,
            UUID ownerUserId,
            String reviewStatus,
            double priorityScore,
            OffsetDateTime now
    ) {
        boolean isQueued = ReviewStatus.QUEUED.name().equals(reviewStatus);
        boolean isAssignable = isQueued || ReviewStatus.APPEALED.name().equals(reviewStatus);
        if (isAssignable) {
            realtimeEventPublisher.publishQueueItemUpdated(
                    new QueueItemUpdatedSsePayload(
                            entityType.name(),
                            entityId,
                            reviewStatus,
                            RiskTier.UNKNOWN.name(),
                            priorityScore,
                            null,
                            now
                    )
            );
            runAfterCommit(() -> {
                if (isQueued) {
                    try {
                        spamStrikeAndAggregationService.checkAndAggregateSpamUser(ownerUserId, now);
                    } catch (Exception ex) {
                        log.warn("Lỗi sau commit (fallback) khi kiểm tra gom ca spam Lớp 4 cho user {} ({}:{})",
                                ownerUserId, entityType, entityId, ex);
                    }
                }
                try {
                    moderationAutoAssignService.tryAutoAssign(entityType, entityId, priorityScore);
                } catch (Exception ex) {
                    log.warn("Lỗi sau commit (fallback) khi kích hoạt auto-assign cho {}:{}",
                            entityType, entityId, ex);
                }
            });
        }
    }

    private void recordPolicyAppliedAudit(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int decisionVersion,
            String beforeVisibility,
            String afterVisibility,
            String beforeReviewStatus,
            String afterReviewStatus,
            PolicyDecision decision,
            double priorityScore,
            ModerationJobEntity job,
            AiAnalysisEntity analysis
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("jobId", job.getId().toString());
        details.put("analysisId", analysis.getId().toString());
        details.put("requestId", job.getRequestId() != null ? job.getRequestId().toString() : null);
        details.put("riskTier", decision.riskTier().name());
        details.put("beforeReviewStatus", beforeReviewStatus);
        details.put("reviewStatus", afterReviewStatus);
        details.put("priorityScore", priorityScore);
        details.put("triggeredByImageBranch", decision.triggeredByImageBranch());
        details.put("toxicityScore", analysis.getToxicityScore());
        details.put("aiLabel", analysis.getAiLabel());

        auditService.record(
                entityType.name(),
                entityId,
                contentRevision,
                decisionVersion,
                null,
                SYSTEM_ACTOR_ROLE,
                EVENT_AI_POLICY_APPLIED,
                decision.reason(),
                beforeVisibility,
                afterVisibility,
                decision.policyVersion(),
                details
        );
    }

    private void recordFailedAudit(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int decisionVersion,
            String visibilityStatus,
            String reviewStatus,
            double priorityScore,
            ModerationJobEntity job,
            String lastError
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("jobId", job.getId().toString());
        details.put("requestId", job.getRequestId() != null ? job.getRequestId().toString() : null);
        details.put("attempts", job.getAttempts());
        details.put("lastError", lastError);
        details.put("riskTier", RiskTier.UNKNOWN.name());
        details.put("reviewStatus", reviewStatus);
        details.put("priorityScore", priorityScore);

        auditService.record(
                entityType.name(),
                entityId,
                contentRevision,
                decisionVersion,
                null,
                SYSTEM_ACTOR_ROLE,
                EVENT_AI_MODERATION_FAILED,
                "AI kiểm duyệt thất bại sau " + job.getAttempts() + " lần thử; giữ nguyên hiển thị và áp dụng fallback an toàn: " + lastError,
                visibilityStatus,
                visibilityStatus,
                job.getPolicyVersion(),
                details
        );
    }

    private AiAnalysisEntity persistAiAnalysisIdempotently(
            ModerationJobEntity job,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        Optional<AiAnalysisEntity> existing = aiAnalysisRepository.findByJobId(job.getId());
        if (existing.isPresent()) {
            return existing.get();
        }

        Map<String, Object> sourceScoresMap = response.sourceScores() != null
                ? response.sourceScores().toJsonMap()
                : Map.of();
        List<String> signals = response.signals() != null ? response.signals() : List.of();
        OffsetDateTime analyzedAt = parseAnalyzedAt(response.analyzedAt(), now);

        AiAnalysisEntity analysis = new AiAnalysisEntity(
                UUID.randomUUID(),
                job.getId(),
                job.getEntityType(),
                job.getEntityId(),
                job.getContentRevision(),
                response.modelVersion(),
                response.lexiconVersion(),
                response.threshold(),
                response.toxicityScore(),
                response.aiLabel(),
                response.suggestedAction(),
                response.decisionAuthority(),
                sourceScoresMap,
                signals,
                analyzedAt
        );
        return aiAnalysisRepository.save(analysis);
    }

    private boolean hasOpenReportOrAppeal(EntityType entityType, UUID entityId, String currentReviewStatus) {
        if (ReviewStatus.APPEALED.name().equals(currentReviewStatus)) {
            return true;
        }
        Boolean exists = jdbcTemplate.queryForObject(
                SQL_HAS_OPEN_REPORT_OR_APPEAL,
                Boolean.class,
                entityType.name(),
                entityId,
                entityType.name(),
                entityId
        );
        return Boolean.TRUE.equals(exists);
    }

    private void markJobStaleIgnoredInternal(ModerationJobEntity job, OffsetDateTime now) {
        job.setStatus(ModerationJobStatus.SUCCEEDED.name());
        job.setOutcome(ModerationJobOutcome.STALE_IGNORED.name());
        job.setClaimToken(null);
        job.setLeaseUntil(null);
        job.setNextRetryAt(null);
        job.setLastError(null);
        job.setUpdatedAt(now);
        moderationJobRepository.save(job);
    }

    private static boolean shouldMoveToQueued(String currentReviewStatus) {
        return !ReviewStatus.UNDER_REVIEW.name().equals(currentReviewStatus)
                && !ReviewStatus.APPEALED.name().equals(currentReviewStatus)
                && !ReviewStatus.RESOLVED.name().equals(currentReviewStatus);
    }

    // Ảnh CRITICAL tự xóa mềm (HIDDEN + NOT_REQUIRED): dọn mọi moderation_claims & đóng reports OPEN ngay trong Pha 3
    // để bảo toàn Zero-Human-Eyes và không để lại claim/report mồ côi
    private void cleanupOrphanClaimsAndReportsOnAutoHide(
            EntityType entityType,
            UUID entityId,
            PolicyDecision decision
    ) {
        if (decision.targetVisibilityStatus() == VisibilityStatus.HIDDEN
                && decision.targetReviewStatus() == ReviewStatus.NOT_REQUIRED) {
            moderationClaimRepository.deleteByEntityTypeAndEntityId(entityType.name(), entityId);
            jdbcTemplate.update(SQL_RESOLVE_OPEN_REPORTS, entityType.name(), entityId);
        }
    }

    private void evictPostDetailsAfterCommit(UUID postId) {
        if (postId == null) {
            return;
        }
        runAfterCommit(() -> {
            try {
                postCacheService.evictPostDetails(postId);
            } catch (Exception ex) {
                log.warn("Lỗi sau commit khi evict CACHE_POST_DETAILS cho post {}", postId, ex);
            }
        });
    }

    private static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private int resolveLeaseSeconds() {
        return properties.worker() != null && properties.worker().leaseSeconds() > 0
                ? properties.worker().leaseSeconds()
                : 90;
    }

    private int resolveMaxRetries() {
        return properties.worker() != null && properties.worker().maxAttempts() > 0
                ? properties.worker().maxAttempts()
                : 3;
    }

    static int resolveRetryBackoffSeconds(int attemptNumber) {
        int index = Math.max(0, Math.min(attemptNumber - 1, RETRY_BACKOFF_SECONDS.length - 1));
        return RETRY_BACKOFF_SECONDS[index];
    }

    private static OffsetDateTime parseAnalyzedAt(String rawAnalyzedAt, OffsetDateTime fallback) {
        if (rawAnalyzedAt == null || rawAnalyzedAt.isBlank()) {
            return fallback;
        }
        try {
            return OffsetDateTime.parse(rawAnalyzedAt.trim());
        } catch (DateTimeParseException ex) {
            try {
                return Instant.parse(rawAnalyzedAt.trim()).atOffset(ZoneOffset.UTC);
            } catch (DateTimeParseException ignored) {
                return fallback;
            }
        }
    }

    private static String truncateError(String errorMessage) {
        if (errorMessage == null || errorMessage.isBlank()) {
            return "Unknown AI moderation error";
        }
        String trimmed = errorMessage.trim();
        return trimmed.length() <= MAX_LAST_ERROR_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_LAST_ERROR_LENGTH);
    }
}
