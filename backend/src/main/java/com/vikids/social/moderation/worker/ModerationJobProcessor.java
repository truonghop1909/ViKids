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
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.AiAnalysisEntity;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.worker.LockedModerationTarget.CommentTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.DirectMessageTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.PostTarget;
import com.vikids.social.moderation.worker.StaleModerationGuard.StaleGuardResult;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    public static final double UNKNOWN_TIER_WEIGHT = 15.0;
    public static final double APPEALED_TIER_WEIGHT = 70.0;
    private static final int MAX_LAST_ERROR_LENGTH = 255;
    private static final String SYSTEM_ACTOR_ROLE = "SYSTEM";
    private static final String EVENT_AI_MODERATION_FAILED = "AI_MODERATION_FAILED";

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
    private final AiAnalysisRepository aiAnalysisRepository;
    private final StaleModerationGuard staleModerationGuard;
    private final PostRepository postRepository;
    private final PostCacheService postCacheService;
    private final CommentRepository commentRepository;
    private final DirectMessageRepository directMessageRepository;
    private final AuditService auditService;
    private final ViKidsProperties properties;

    public ModerationJobProcessor(
            ModerationJobRepository moderationJobRepository,
            AiAnalysisRepository aiAnalysisRepository,
            StaleModerationGuard staleModerationGuard,
            PostRepository postRepository,
            PostCacheService postCacheService,
            CommentRepository commentRepository,
            DirectMessageRepository directMessageRepository,
            AuditService auditService,
            ViKidsProperties properties
    ) {
        this.moderationJobRepository = moderationJobRepository;
        this.aiAnalysisRepository = aiAnalysisRepository;
        this.staleModerationGuard = staleModerationGuard;
        this.postRepository = postRepository;
        this.postCacheService = postCacheService;
        this.commentRepository = commentRepository;
        this.directMessageRepository = directMessageRepository;
        this.auditService = auditService;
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
    // lưu append-only ai_analyses khi hợp lệ và truyền thẳng thực thể đã khóa cho P3-05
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

        // Điểm nối sạch cho P3-05 (PolicyEngine v1.0 & PriorityScoreService):
        // truyền trực tiếp thực thể đã khóa FOR UPDATE để tránh TOCTOU và tránh truy vấn lại DB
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

    // Hook mở rộng cho P3-05 (PolicyEngine v1.0 & PriorityScoreService), nhận trực tiếp thực thể đã khóa FOR UPDATE
    protected void applyPolicyDecisionHook(
            ModerationJobEntity job,
            LockedModerationTarget lockedTarget,
            AiAnalysisEntity analysis,
            AiAdvisoryResponse response,
            OffsetDateTime now
    ) {
        // Sẽ được nối vào PolicyEngine (v1.0) & PriorityScoreService tại task P3-05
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
    // tuyệt đối KHÔNG ẩn oan (giữ nguyên visibility_status), đặt risk_tier = UNKNOWN, review_status = QUEUED cho POST/COMMENT & tuân thủ RULE-S07 cho DIRECT_MESSAGE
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
        double priorityScore = computeUnknownPriorityScore(
                post.getReviewStatus(),
                post.getReportCount(),
                post.getViewCount(),
                post.getCreatedAt(),
                now
        );
        post.setPriorityScore(priorityScore);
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
        // Bình luận kế thừa posts.view_count khi tính priority_score theo docs/02 Mục 5.2
        long parentViewCount = postRepository.findViewCountById(comment.getPostId()).orElse(0L);
        double priorityScore = computeUnknownPriorityScore(
                comment.getReviewStatus(),
                comment.getReportCount(),
                parentViewCount,
                comment.getCreatedAt(),
                now
        );
        comment.setPriorityScore(priorityScore);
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
    }

    private void applyDirectMessageFallback(
            ModerationJobEntity job,
            DirectMessageEntity message,
            String lastError,
            OffsetDateTime now
    ) {
        message.setRiskTier(RiskTier.UNKNOWN.name());

        // Chốt cứng RULE-S07: ảnh chat tự quét chưa có Report/Appeal phải giữ review_status = NOT_REQUIRED (Zero-Human-Eyes);
        // chỉ giữ/đẩy QUEUED và tính priority_score (W_tier = 70 nếu APPEALED, ngược lại 15, view_count = 0) khi đã có Report hoặc Appeal
        boolean hasReportOrAppeal = message.getReportCount() > 0
                || ReviewStatus.APPEALED.name().equals(message.getReviewStatus())
                || directMessageRepository.existsReportOrAppealForDirectMessage(message.getId());
        double priorityScore = message.getPriorityScore();
        if (hasReportOrAppeal) {
            if (shouldMoveToQueued(message.getReviewStatus())) {
                message.setReviewStatus(ReviewStatus.QUEUED.name());
            }
            OffsetDateTime ageBase = directMessageRepository.findEarliestOpenReportCreatedAt(message.getId())
                    .map(instant -> instant.atOffset(ZoneOffset.UTC))
                    .orElse(message.getCreatedAt());
            priorityScore = computeUnknownPriorityScore(
                    message.getReviewStatus(),
                    message.getReportCount(),
                    0L,
                    ageBase,
                    now
            );
            message.setPriorityScore(priorityScore);
        } else {
            message.setReviewStatus(ReviewStatus.NOT_REQUIRED.name());
            priorityScore = 0.0;
            message.setPriorityScore(priorityScore);
        }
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

    // Công thức priority_score (docs/02 Mục 5.2): giữ W_tier = 70 (APPEALED) nếu đang kháng nghị,
    // ngược lại W_tier = 15 (UNKNOWN); sẽ nối vào PriorityScoreService tại P3-05
    static double computeUnknownPriorityScore(
            String reviewStatus,
            int reportCount,
            long viewCount,
            OffsetDateTime createdAt,
            OffsetDateTime now
    ) {
        double tierWeight = ReviewStatus.APPEALED.name().equals(reviewStatus)
                ? Math.max(APPEALED_TIER_WEIGHT, UNKNOWN_TIER_WEIGHT)
                : UNKNOWN_TIER_WEIGHT;
        double reportComponent = Math.min(25.0 * Math.max(reportCount, 0), 100.0);
        double viewComponent = 10.0 * (Math.log(Math.max(viewCount, 0L) + 1.0) / Math.log(2.0));
        double ageMinutes = 0.0;
        if (createdAt != null && now != null && now.isAfter(createdAt)) {
            ageMinutes = Duration.between(createdAt, now).toMillis() / 60_000.0;
        }
        double ageComponent = Math.min(ageMinutes * 0.2, 20.0);
        return tierWeight + reportComponent + viewComponent + ageComponent;
    }

    private void evictPostDetailsAfterCommit(UUID postId) {
        if (postId == null) {
            return;
        }
        Runnable evictAction = () -> postCacheService.evictPostDetails(postId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictAction.run();
                }
            });
        } else {
            evictAction.run();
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
