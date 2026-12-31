package com.vikids.social.moderation.worker;

import com.vikids.social.config.AsyncSchedulingConfig;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.BuiltModerationContext;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

// Worker kiểm duyệt AI bất đồng bộ 3 pha tách biệt DB Transaction:
// Pha 1 (Short TX Claim) -> Pha 2 (Ngoài DB TX trên MODERATION_WORKER_EXECUTOR) -> Pha 3 (Short TX Persist/Fallback)
// kèm thu hồi lease quá hạn (RULE-D04) và circuit-breaker backoff nhẹ khi AI Service sự cố (RULE-P01)
@Component
public class ModerationWorker {

    private static final Logger log = LoggerFactory.getLogger(ModerationWorker.class);
    private static final int[] POLL_BACKOFF_SECONDS = {5, 15, 30, 60};

    private final ModerationJobProcessor jobProcessor;
    private final ContextBuilderService contextBuilderService;
    private final AiModerationClient aiModerationClient;
    private final ThreadPoolTaskExecutor workerExecutor;
    private final ViKidsProperties properties;

    private final Semaphore concurrencySlots;
    private final AtomicInteger consecutiveAiFailures = new AtomicInteger(0);
    private final AtomicReference<Instant> nextPollAllowedAt = new AtomicReference<>(Instant.EPOCH);

    public ModerationWorker(
            ModerationJobProcessor jobProcessor,
            ContextBuilderService contextBuilderService,
            AiModerationClient aiModerationClient,
            @Qualifier(AsyncSchedulingConfig.MODERATION_WORKER_EXECUTOR) ThreadPoolTaskExecutor workerExecutor,
            ViKidsProperties properties
    ) {
        this.jobProcessor = jobProcessor;
        this.contextBuilderService = contextBuilderService;
        this.aiModerationClient = aiModerationClient;
        this.workerExecutor = workerExecutor;
        this.properties = properties;
        int maxSlots = Math.max(1, workerExecutor.getMaxPoolSize());
        this.concurrencySlots = new Semaphore(maxSlots);
    }

    @Scheduled(fixedDelayString = "${vikids.worker.poll-delay-ms:1000}")
    public void scheduledPoll() {
        if (!isPollingEnabled()) {
            return;
        }
        try {
            // Truyền null để Pha 1 và Pha 3 tự lấy thời gian thực tách biệt (tránh mốc trước HTTP AI làm hết hạn backoff sau timeout)
            pollAndDispatch(null);
        } catch (RuntimeException ex) {
            log.error("Lỗi không mong muốn trong vòng poll ModerationWorker", ex);
        }
    }

    @Scheduled(fixedDelayString = "${vikids.worker.lease-recovery-delay-ms:30000}")
    public void scheduledRecoverExpiredLeases() {
        if (!isPollingEnabled()) {
            return;
        }
        try {
            int recovered = recoverExpiredLeases(OffsetDateTime.now(ZoneOffset.UTC));
            if (recovered > 0) {
                log.warn("ModerationWorker đã thu hồi {} job bị kẹt quá lease_until", recovered);
            }
        } catch (RuntimeException ex) {
            log.error("Lỗi không mong muốn khi thu hồi moderation_jobs quá lease", ex);
        }
    }

    public List<CompletableFuture<Void>> pollAndDispatch() {
        return pollAndDispatch(null);
    }

    // Pha 1 (Short TX) claim tối đa min(batchSize, slot rảnh), sau đó đẩy từng job lên MODERATION_WORKER_EXECUTOR chạy Pha 2 ngoài DB TX
    public List<CompletableFuture<Void>> pollAndDispatch(OffsetDateTime now) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        Instant allowedAt = nextPollAllowedAt.get();
        if (effectiveNow.toInstant().isBefore(allowedAt)) {
            return List.of();
        }

        int desiredBatch = resolveBatchSize();
        int acquiredSlots = acquireSlotsUpTo(desiredBatch);
        if (acquiredSlots == 0) {
            return List.of();
        }

        List<ModerationJobEntity> claimedJobs;
        try {
            claimedJobs = jobProcessor.claimNextBatch(acquiredSlots, effectiveNow);
        } catch (RuntimeException ex) {
            concurrencySlots.release(acquiredSlots);
            throw ex;
        }

        int unusedSlots = acquiredSlots - claimedJobs.size();
        if (unusedSlots > 0) {
            concurrencySlots.release(unusedSlots);
        }
        if (claimedJobs.isEmpty()) {
            return List.of();
        }

        List<CompletableFuture<Void>> futures = new ArrayList<>(claimedJobs.size());
        for (ModerationJobEntity claimedJob : claimedJobs) {
            CompletableFuture<Void> future = new CompletableFuture<>();
            try {
                workerExecutor.execute(() -> {
                    try {
                        // Truyền nguyên tham số now (nullable) thay vì effectiveNow để runtime lấy mốc thời gian mới SAU khi gọi AI ở Pha 2
                        processClaimedJob(claimedJob, now);
                        future.complete(null);
                    } catch (Throwable ex) {
                        log.error("Lỗi không bắt được khi xử lý ModerationJob {}", claimedJob.getId(), ex);
                        future.completeExceptionally(ex);
                    } finally {
                        concurrencySlots.release();
                    }
                });
                futures.add(future);
            } catch (TaskRejectedException ex) {
                concurrencySlots.release();
                log.warn("MODERATION_WORKER_EXECUTOR từ chối nhận job {} (đang tắt hoặc đầy hàng đợi); lease sẽ tự thu hồi",
                        claimedJob.getId());
                future.complete(null);
                futures.add(future);
            }
        }
        return futures;
    }

    public int pollOnceAndAwait() {
        return pollOnceAndAwait(null);
    }

    public int pollOnceAndAwait(OffsetDateTime now) {
        List<CompletableFuture<Void>> futures = pollAndDispatch(now);
        if (futures.isEmpty()) {
            return 0;
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        return futures.size();
    }

    public int recoverExpiredLeases() {
        return recoverExpiredLeases(OffsetDateTime.now(ZoneOffset.UTC));
    }

    public int recoverExpiredLeases(OffsetDateTime now) {
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        return jobProcessor.recoverExpiredLeases(resolveBatchSize(), effectiveNow);
    }

    // Pha 2 (KHÔNG mở @Transactional): gắn X-Request-Id vào MDC, gom ngữ cảnh, gọi HTTP AI Service rồi chuyển Pha 3 (Short TX)
    public void processClaimedJob(ModerationJobEntity claimedJob, OffsetDateTime baseTime) {
        UUID jobId = claimedJob.getId();
        UUID claimToken = claimedJob.getClaimToken();
        String requestId = claimedJob.getRequestId() != null
                ? claimedJob.getRequestId().toString()
                : jobId.toString();

        String previousRequestId = MDC.get(RequestIdFilter.MDC_KEY);
        MDC.put(RequestIdFilter.MDC_KEY, requestId);
        try {
            Optional<BuiltModerationContext> builtOpt = contextBuilderService.buildContext(claimedJob);

            if (builtOpt.isEmpty()) {
                log.info("Bỏ qua gọi AI cho job {} ({}:{}) vì thực thể không tồn tại hoặc đã bị xóa [{}]",
                        jobId, claimedJob.getEntityType(), claimedJob.getEntityId(), StaleReason.DELETED_OR_MISSING);
                jobProcessor.markStaleIgnored(
                        jobId,
                        claimToken,
                        StaleReason.DELETED_OR_MISSING,
                        resolvePhase3Time(baseTime)
                );
                return;
            }

            BuiltModerationContext built = builtOpt.get();
            if (built.isStale()) {
                StaleReason reason = built.staleReason() != null
                        ? built.staleReason()
                        : (built.decisionVersionMismatch()
                                ? StaleReason.HUMAN_DECISION_OVERRIDDEN
                                : StaleReason.REVISION_MISMATCH);
                log.info("Bỏ qua gọi AI cho job {} ({}:{}) do stale trước Pha 2 [{}]: expectedRev={}, currentRev={}, expectedDec={}, currentDec={}",
                        jobId,
                        claimedJob.getEntityType(),
                        claimedJob.getEntityId(),
                        reason,
                        claimedJob.getContentRevision(),
                        built.currentContentRevision(),
                        claimedJob.getExpectedDecisionVersion(),
                        built.currentDecisionVersion());
                jobProcessor.markStaleIgnored(jobId, claimToken, reason, resolvePhase3Time(baseTime));
                return;
            }
            if (built.hasMediaResolutionError()) {
                // Lỗi phân giải tệp ảnh cục bộ: không tính là lỗi AI Service nhưng vẫn retry/fallback an toàn
                jobProcessor.recordFailure(
                        jobId,
                        claimToken,
                        "Không thể phân giải tệp media cục bộ cho kiểm duyệt đa phương thức",
                        resolvePhase3Time(baseTime)
                );
                return;
            }

            AiAdvisoryResponse aiResponse;
            try {
                aiResponse = aiModerationClient.moderate(built.payload(), built.multimodal());
            } catch (RuntimeException ex) {
                OffsetDateTime failureNow = resolvePhase3Time(baseTime);
                recordAiFailure(failureNow.toInstant());
                log.warn("Gọi AI Service thất bại cho job {} ({}:{}): {}",
                        jobId, claimedJob.getEntityType(), claimedJob.getEntityId(), ex.getMessage());
                jobProcessor.recordFailure(jobId, claimToken, ex.getMessage(), failureNow);
                return;
            }

            // Phản hồi AI hợp lệ -> reset circuit-breaker về trạng thái bình thường ngay lập tức
            resetCircuitBreaker();
            jobProcessor.completeSuccess(jobId, claimToken, aiResponse, resolvePhase3Time(baseTime));
        } finally {
            if (previousRequestId != null) {
                MDC.put(RequestIdFilter.MDC_KEY, previousRequestId);
            } else {
                MDC.remove(RequestIdFilter.MDC_KEY);
            }
        }
    }

    public int getConsecutiveAiFailures() {
        return consecutiveAiFailures.get();
    }

    public Instant getNextPollAllowedAt() {
        return nextPollAllowedAt.get();
    }

    public void resetCircuitBreaker() {
        consecutiveAiFailures.set(0);
        nextPollAllowedAt.set(Instant.EPOCH);
    }

    private void recordAiFailure(Instant now) {
        int failures = consecutiveAiFailures.incrementAndGet();
        int threshold = resolveCircuitBreakerThreshold();
        if (failures < threshold) {
            return;
        }
        int backoffIndex = Math.min(failures - threshold, POLL_BACKOFF_SECONDS.length - 1);
        int delaySeconds = Math.min(POLL_BACKOFF_SECONDS[backoffIndex], resolveMaxPollBackoffSeconds());
        Instant openUntil = now.plusSeconds(delaySeconds);
        nextPollAllowedAt.accumulateAndGet(openUntil, (current, proposed) ->
                proposed.isAfter(current) ? proposed : current
        );
        log.warn("AI Service lỗi liên tiếp {} lần (ngưỡng {}); tạm giãn chu kỳ poll ModerationWorker thêm {} giây",
                failures, threshold, delaySeconds);
    }

    private int acquireSlotsUpTo(int maxDesired) {
        int acquired = 0;
        while (acquired < maxDesired && concurrencySlots.tryAcquire()) {
            acquired++;
        }
        return acquired;
    }

    private boolean isPollingEnabled() {
        return properties.worker() != null && properties.worker().pollingEnabled();
    }

    private int resolveBatchSize() {
        return properties.worker() != null && properties.worker().batchSize() > 0
                ? properties.worker().batchSize()
                : 5;
    }

    private int resolveCircuitBreakerThreshold() {
        return properties.worker() != null && properties.worker().circuitBreakerFailureThreshold() > 0
                ? properties.worker().circuitBreakerFailureThreshold()
                : 3;
    }

    private int resolveMaxPollBackoffSeconds() {
        return properties.worker() != null && properties.worker().maxPollBackoffSeconds() > 0
                ? properties.worker().maxPollBackoffSeconds()
                : 60;
    }

    private static OffsetDateTime resolvePhase3Time(OffsetDateTime baseTime) {
        return baseTime != null ? baseTime : OffsetDateTime.now(ZoneOffset.UTC);
    }
}
