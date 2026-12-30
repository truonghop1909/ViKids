package com.vikids.social.media.service;

import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.repository.MediaFileRepository.OrphanMediaProjection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

// Job @Scheduled hằng ngày dọn ảnh mồ côi (post_id IS NULL và chưa gắn direct_messages quá 24h - RULE-S05)
@Component
public class OrphanMediaCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(OrphanMediaCleanupJob.class);
    private static final int BATCH_SIZE = 200;
    private static final int MAX_BATCHES_PER_RUN = 50;

    private final MediaFileRepository mediaFileRepository;
    private final MediaStorageService mediaStorageService;
    private final TransactionTemplate transactionTemplate;
    private final int retentionHours;

    public OrphanMediaCleanupJob(
            MediaFileRepository mediaFileRepository,
            MediaStorageService mediaStorageService,
            PlatformTransactionManager transactionManager,
            ViKidsProperties properties
    ) {
        this.mediaFileRepository = mediaFileRepository;
        this.mediaStorageService = mediaStorageService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.retentionHours = properties.media() != null && properties.media().orphanRetentionHours() > 0
                ? properties.media().orphanRetentionHours()
                : 24;
    }

    @Scheduled(cron = "${vikids.media.orphan-cleanup-cron:0 0 3 * * *}", zone = "UTC")
    public void cleanupScheduled() {
        int cleaned = cleanupOrphanMedia();
        if (cleaned > 0) {
            log.info("OrphanMediaCleanupJob đã dọn {} ảnh mồ côi quá {} giờ", cleaned, retentionHours);
        }
    }

    public int cleanupOrphanMedia() {
        OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusHours(retentionHours);
        return cleanupOrphanMediaBefore(cutoff);
    }

    private record BatchCleanupResult(int candidateCount, List<String> deletedStoragePaths) {}

    public int cleanupOrphanMediaBefore(OffsetDateTime cutoff) {
        int totalCleaned = 0;

        for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
            // Chọn ứng viên với FOR UPDATE OF mf SKIP LOCKED và xóa bản ghi DB trong cùng transaction từng lô
            // để tránh xung đột FK làm rollback cả batch 200; chỉ xóa tệp vật lý sau khi commit thành công
            BatchCleanupResult batchResult = transactionTemplate.execute(status -> {
                List<OrphanMediaProjection> candidates = mediaFileRepository.findOrphanMediaBefore(cutoff, BATCH_SIZE);
                if (candidates.isEmpty()) {
                    return new BatchCleanupResult(0, List.of());
                }
                List<String> paths = new ArrayList<>(candidates.size());
                for (OrphanMediaProjection candidate : candidates) {
                    int deleted = mediaFileRepository.deleteOrphanByIdIfStillUnattached(candidate.getId());
                    if (deleted == 1) {
                        paths.add(candidate.getStoragePath());
                    }
                }
                return new BatchCleanupResult(candidates.size(), paths);
            });

            if (batchResult == null || batchResult.candidateCount() == 0) {
                break;
            }

            for (String storagePath : batchResult.deletedStoragePaths()) {
                try {
                    boolean existed = mediaStorageService.deleteIfExists(storagePath);
                    if (!existed) {
                        log.warn("Tệp ảnh mồ côi không còn tồn tại trên đĩa khi dọn rác: {}", storagePath);
                    }
                } catch (RuntimeException ex) {
                    // Không để lỗi xóa 1 tệp đơn lẻ làm đổ cả batch dọn rác
                    log.warn("Lỗi khi xóa tệp ảnh mồ côi {}: {}", storagePath, ex.getMessage());
                }
            }
            totalCleaned += batchResult.deletedStoragePaths().size();

            if (batchResult.candidateCount() < BATCH_SIZE) {
                break;
            }
        }

        return totalCleaned;
    }
}
