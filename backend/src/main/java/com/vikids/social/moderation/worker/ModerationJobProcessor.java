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
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.entity.AiAnalysisEntity;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// Tách riêng các Short Transaction (Pha 1 Claim, Pha 3 Persist & Thu hồi lease) khỏi ModerationWorker
// để tuyệt đối không giữ DB connection khi gọi HTTP sang FastAPI và tránh lỗi proxy self-invocation (RULE-P01 / RULE-D04)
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
        CLAIM_LOST
    }

    private final ModerationJobRepository moderationJobRepository;
    private final AiAnalysisRepository aiAnalysisRepository;
    private final PostRepository postRepository;
    private final PostCacheService postCacheService;
    private final CommentRepository commentRepository;
    private final DirectMessageRepository directMessageRepository;
    private final AuditService auditService;
    private final ViKidsProperties properties;

    public ModerationJobProcessor(
            ModerationJobRepository moderationJobRepository,
            AiAnalysisRepository aiAnalysisRepository,
            PostRepository postRepository,
            PostCacheService postCacheService,
            CommentRepository commentRepository,
            DirectMessageRepository directMessageRepository,
            AuditService auditService,
            ViKidsProperties properties
    ) {
        this.moderationJobRepository = moderationJobRepository;
        this.aiAnalysisRepository = aiAnalysisRepository;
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

    // Pha 3 (Short TX - Thành công): kiểm tra claim_token, lưu append-only ai_analyses, chừa điểm nối P3-04 & P3-05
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

        // Điểm nối sạch cho P3-04 (Stale Revision & Human Decision Guard - RULE-A03):
        // khóa thực thể đích và kiểm tra trước khi ghi đè bất kỳ trạng thái nào
        if (isEntityMissingOrStale(job)) {
            markJobStaleIgnoredInternal(job, effectiveNow);
            return CompletionOutcome.STALE_IGNORED;
        }

        AiAnalysisEntity savedAnalysis = persistAiAnalysisIdempotently(job, response, effectiveNow);

        // Điểm nối sạch cho P3-05 (PolicyEngine v1.0 & PriorityScoreService):
        // P3-05 sẽ áp dụng 5 mức risk_tier, cập nhật visibility/review/priority_score, evict cache & bắn SSE tại đây
        applyPolicyDecisionHook(job, savedAnalysis, response, effectiveNow);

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

    // Pha 3 (Short TX - Stale/Deleted): chốt STALE_IGNORED khi thực thể đã bị DELETED_BY_AUTHOR hoặc lệch phiên bản
    @Transactional
    public CompletionOutcome markStaleIgnored(UUID jobId, UUID claimToken, OffsetDateTime now) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        Optional<ModerationJobEntity> lockedJobOpt = moderationJobRepository.findProcessingByIdAndClaimTokenForUpdate(
                jobId,
                claimToken
        );
        if (lockedJobOpt.isEmpty()) {
            log.warn("Bỏ qua đánh dấu STALE_IGNORED cho job {} vì claim_token không còn hợp lệ", jobId);
            return CompletionOutcome.CLAIM_LOST;
        }
        markJobStaleIgnoredInternal(lockedJobOpt.get(), effectiveNow);
        return CompletionOutcome.STALE_IGNORED;
    }

    // Pha 3 (Short TX - Lỗi AI / Timeout): tăng attempts, áp dụng Retry Backoff 5s -> 15s -> 30s hoặc FAILED_PERMANENTLY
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

    // Thu hồi job PROCESSING bị kẹt quá lease_until bằng FOR UPDATE SKIP LOCKED và chuyển qua đúng vòng đời retry/fallback (RULE-D04)
    @Transactional
    public int recoverExpiredLeases(int batchSize, OffsetDateTime now) {
        if (batchSize <= 0) {
            return 0;
        }
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        List<ModerationJobEntity> expiredJobs = moderationJobRepository.findExpiredProcessingJobsForUpdateSkipLocked(
                batchSize,
                effectiveNow
        );
        for (ModerationJobEntity job : expiredJobs) {
            transitionJobAfterFailure(job, "Moderation job lease expired before completion", effectiveNow);
        }
        return expiredJobs.size();
    }

    // Hook mở rộng cho P3-05 (PolicyEngine v1.0 & PriorityScoreService)
    protected void applyPolicyDecisionHook(
            ModerationJobEntity job,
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

        applyFailedPermanentlyFallback(job, safeError, now);
        return FailureOutcome.FAILED_PERMANENTLY;
    }

    // Fallback an toàn Publish-First khi AI hết retry: tuyệt đối KHÔNG ẩn oan (giữ nguyên visibility_status),
    // đặt risk_tier = UNKNOWN, review_status = QUEUED cho POST/COMMENT & tuân thủ RULE-S07 cho DIRECT_MESSAGE
    private void applyFailedPermanentlyFallback(
            ModerationJobEntity job,
            String lastError,
            OffsetDateTime now
    ) {
        EntityType entityType = parseEntityType(job.getEntityType());
        if (entityType == null) {
            return;
        }

        switch (entityType) {
            case POST -> applyPostFallback(job, lastError, now);
            case COMMENT -> applyCommentFallback(job, lastError, now);
            case DIRECT_MESSAGE -> applyDirectMessageFallback(job, lastError, now);
            default -> log.warn("Bỏ qua fallback FAILED_PERMANENTLY cho entity_type không hỗ trợ: {}", entityType);
        }
    }

    private void applyPostFallback(ModerationJobEntity job, String lastError, OffsetDateTime now) {
        Optional<PostEntity> postOpt = postRepository.findByIdForUpdate(job.getEntityId());
        if (postOpt.isEmpty()) {
            return;
        }
        PostEntity post = postOpt.get();
        if (isEntityStaleOrDeleted(
                post.getVisibilityStatus(),
                post.getContentRevision(),
                post.getDecisionVersion(),
                job
        )) {
            return;
        }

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

    private void applyCommentFallback(ModerationJobEntity job, String lastError, OffsetDateTime now) {
        Optional<CommentEntity> commentOpt = commentRepository.findByIdForUpdate(job.getEntityId());
        if (commentOpt.isEmpty()) {
            return;
        }
        CommentEntity comment = commentOpt.get();
        if (isEntityStaleOrDeleted(
                comment.getVisibilityStatus(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                job
        )) {
            return;
        }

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

    private void applyDirectMessageFallback(ModerationJobEntity job, String lastError, OffsetDateTime now) {
        Optional<DirectMessageEntity> messageOpt = directMessageRepository.findByIdForUpdate(job.getEntityId());
        if (messageOpt.isEmpty()) {
            return;
        }
        DirectMessageEntity message = messageOpt.get();
        if (isEntityStaleOrDeleted(
                message.getVisibilityStatus(),
                message.getContentRevision(),
                message.getDecisionVersion(),
                job
        )) {
            return;
        }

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

    private boolean isEntityMissingOrStale(ModerationJobEntity job) {
        EntityType entityType = parseEntityType(job.getEntityType());
        if (entityType == null) {
            return true;
        }
        return switch (entityType) {
            case POST -> postRepository.findByIdForUpdate(job.getEntityId())
                    .map(p -> isEntityStaleOrDeleted(p.getVisibilityStatus(), p.getContentRevision(), p.getDecisionVersion(), job))
                    .orElse(true);
            case COMMENT -> commentRepository.findByIdForUpdate(job.getEntityId())
                    .map(c -> isEntityStaleOrDeleted(c.getVisibilityStatus(), c.getContentRevision(), c.getDecisionVersion(), job))
                    .orElse(true);
            case DIRECT_MESSAGE -> directMessageRepository.findByIdForUpdate(job.getEntityId())
                    .map(dm -> isEntityStaleOrDeleted(dm.getVisibilityStatus(), dm.getContentRevision(), dm.getDecisionVersion(), job))
                    .orElse(true);
            default -> true;
        };
    }

    private boolean isEntityStaleOrDeleted(
            String visibilityStatus,
            int currentRevision,
            int currentDecisionVersion,
            ModerationJobEntity job
    ) {
        return VisibilityStatus.DELETED_BY_AUTHOR.name().equals(visibilityStatus)
                || currentRevision != job.getContentRevision()
                || currentDecisionVersion != job.getExpectedDecisionVersion();
    }

    private void markJobStaleIgnoredInternal(ModerationJobEntity job, OffsetDateTime now) {
        job.setStatus(ModerationJobStatus.SUCCEEDED.name());
        job.setOutcome(ModerationJobOutcome.STALE_IGNORED.name());
        job.setClaimToken(null);
        job.setLeaseUntil(null);
        job.setNextRetryAt(null);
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

    private static EntityType parseEntityType(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return EntityType.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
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
