package com.vikids.social.media;

import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.repository.MediaFileRepository.OrphanMediaProjection;
import com.vikids.social.media.service.MediaStorageService;
import com.vikids.social.media.service.OrphanMediaCleanupJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrphanMediaCleanupJobTest {

    @Mock
    private MediaFileRepository mediaFileRepository;

    @Mock
    private MediaStorageService mediaStorageService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private OrphanMediaCleanupJob cleanupJob;

    @BeforeEach
    void setUp() {
        ViKidsProperties properties = new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai("http://127.0.0.1:8000", "test-token", 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *")
        );
        cleanupJob = new OrphanMediaCleanupJob(mediaFileRepository, mediaStorageService, transactionManager, properties);
    }

    @Test
    void deletesConfirmedOrphansAndSkipsFileDeletionOnToctouRace() {
        UUID orphanId1 = UUID.randomUUID();
        UUID racedId2 = UUID.randomUUID();
        TransactionStatus txStatus = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);

        when(mediaFileRepository.findOrphanMediaBefore(any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of(
                        projection(orphanId1, orphanId1 + ".jpg"),
                        projection(racedId2, racedId2 + ".png")
                ));
        when(mediaFileRepository.deleteOrphanByIdIfStillUnattached(orphanId1)).thenReturn(1);
        // Giả lập racedId2 vừa kịp gắn vào bài viết/chat đúng lúc job chạy -> SQL DELETE trả 0
        when(mediaFileRepository.deleteOrphanByIdIfStillUnattached(racedId2)).thenReturn(0);
        when(mediaStorageService.deleteIfExists(orphanId1 + ".jpg")).thenReturn(true);

        int cleaned = cleanupJob.cleanupOrphanMediaBefore(OffsetDateTime.now(ZoneOffset.UTC).minusHours(24));

        assertThat(cleaned).isEqualTo(1);
        verify(transactionManager).commit(txStatus);
        verify(mediaStorageService).deleteIfExists(orphanId1 + ".jpg");
        verify(mediaStorageService, never()).deleteIfExists(racedId2 + ".png");
    }

    @Test
    void continuesGracefullyWhenDiskFileMissingOrStorageThrows() {
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();
        TransactionStatus txStatus = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);

        when(mediaFileRepository.findOrphanMediaBefore(any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of(
                        projection(id1, id1 + ".jpg"),
                        projection(id2, id2 + ".webp")
                ));
        when(mediaFileRepository.deleteOrphanByIdIfStillUnattached(id1)).thenReturn(1);
        when(mediaFileRepository.deleteOrphanByIdIfStillUnattached(id2)).thenReturn(1);
        when(mediaStorageService.deleteIfExists(id1 + ".jpg")).thenThrow(new RuntimeException("disk busy"));
        when(mediaStorageService.deleteIfExists(id2 + ".webp")).thenReturn(false);

        int cleaned = cleanupJob.cleanupOrphanMediaBefore(OffsetDateTime.now(ZoneOffset.UTC).minusHours(24));

        assertThat(cleaned).isEqualTo(2);
        verify(mediaStorageService).deleteIfExists(id1 + ".jpg");
        verify(mediaStorageService).deleteIfExists(id2 + ".webp");
    }

    @Test
    void returnsZeroWhenNoOrphanFound() {
        TransactionStatus txStatus = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        when(mediaFileRepository.findOrphanMediaBefore(any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of());

        int cleaned = cleanupJob.cleanupOrphanMedia();

        assertThat(cleaned).isZero();
        verify(transactionManager).commit(txStatus);
        verify(mediaStorageService, never()).deleteIfExists(any());
    }

    private static OrphanMediaProjection projection(UUID id, String storagePath) {
        return new OrphanMediaProjection() {
            @Override
            public UUID getId() {
                return id;
            }

            @Override
            public String getStoragePath() {
                return storagePath;
            }
        };
    }
}
