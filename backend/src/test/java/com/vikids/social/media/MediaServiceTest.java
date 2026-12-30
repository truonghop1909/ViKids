package com.vikids.social.media;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.chat.security.ConversationPermissionGuard;
import com.vikids.social.common.HashUtils;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.group.security.GroupPermissionGuard;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.ImageCompressionService;
import com.vikids.social.media.service.ImageCompressionService.ProcessedImage;
import com.vikids.social.media.service.LocalMediaStorageService;
import com.vikids.social.media.service.MediaService;
import com.vikids.social.media.service.MediaStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaServiceTest {

    @Mock
    private ImageCompressionService imageCompressionService;

    @Mock
    private MediaFileRepository mediaFileRepository;

    @Mock
    private GroupPermissionGuard groupPermissionGuard;

    @Mock
    private ConversationPermissionGuard conversationPermissionGuard;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private MediaStorageService mockStorageService;

    @Test
    void uploadDeletesPhysicalFileWhenDbSaveThrows(@TempDir Path tempDir) throws Exception {
        LocalMediaStorageService localStorage = new LocalMediaStorageService(testProperties(tempDir));
        MediaService mediaService = new MediaService(
                imageCompressionService,
                localStorage,
                mediaFileRepository,
                groupPermissionGuard,
                conversationPermissionGuard,
                transactionManager
        );

        byte[] cleanBytes = "fake-clean-png-bytes".getBytes(StandardCharsets.UTF_8);
        ProcessedImage processed = new ProcessedImage(
                cleanBytes,
                ImageCompressionService.MIME_PNG,
                "png",
                cleanBytes.length,
                HashUtils.sha256Hex(cleanBytes),
                64,
                64
        );
        MockMultipartFile file = new MockMultipartFile("file", "photo.png", "image/png", cleanBytes);
        AuthenticatedUser user = sampleUser();
        TransactionStatus txStatus = new SimpleTransactionStatus();

        when(imageCompressionService.process(file)).thenReturn(processed);
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        when(mediaFileRepository.saveAndFlush(any(MediaFileEntity.class)))
                .thenThrow(new DataIntegrityViolationException("simulated DB failure"));

        assertThatThrownBy(() -> mediaService.upload(file, user))
                .isInstanceOf(DataIntegrityViolationException.class);

        verify(transactionManager).rollback(txStatus);
        try (Stream<Path> remaining = Files.list(tempDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void uploadDeletesPhysicalFileWhenTransactionCommitFails(@TempDir Path tempDir) throws Exception {
        LocalMediaStorageService localStorage = new LocalMediaStorageService(testProperties(tempDir));
        MediaService mediaService = new MediaService(
                imageCompressionService,
                localStorage,
                mediaFileRepository,
                groupPermissionGuard,
                conversationPermissionGuard,
                transactionManager
        );

        byte[] cleanBytes = "fake-clean-jpeg-bytes".getBytes(StandardCharsets.UTF_8);
        ProcessedImage processed = new ProcessedImage(
                cleanBytes,
                ImageCompressionService.MIME_JPEG,
                "jpg",
                cleanBytes.length,
                HashUtils.sha256Hex(cleanBytes),
                64,
                64
        );
        MockMultipartFile file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", cleanBytes);
        AuthenticatedUser user = sampleUser();
        TransactionStatus txStatus = new SimpleTransactionStatus();

        when(imageCompressionService.process(file)).thenReturn(processed);
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        when(mediaFileRepository.saveAndFlush(any(MediaFileEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new TransactionSystemException("simulated commit rollback"))
                .when(transactionManager).commit(txStatus);

        assertThatThrownBy(() -> mediaService.upload(file, user))
                .isInstanceOf(TransactionSystemException.class);

        try (Stream<Path> remaining = Files.list(tempDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void uploadProcessesAndStoresImageStrictlyBeforeStartingDbTransaction() {
        MediaService mediaService = new MediaService(
                imageCompressionService,
                mockStorageService,
                mediaFileRepository,
                groupPermissionGuard,
                conversationPermissionGuard,
                transactionManager
        );

        byte[] cleanBytes = "fake-clean-webp-bytes".getBytes(StandardCharsets.UTF_8);
        ProcessedImage processed = new ProcessedImage(
                cleanBytes,
                ImageCompressionService.MIME_WEBP,
                "webp",
                cleanBytes.length,
                HashUtils.sha256Hex(cleanBytes),
                64,
                64
        );
        MockMultipartFile file = new MockMultipartFile("file", "photo.webp", "image/webp", cleanBytes);
        AuthenticatedUser user = sampleUser();
        TransactionStatus txStatus = new SimpleTransactionStatus();

        when(imageCompressionService.process(file)).thenReturn(processed);
        when(mockStorageService.store(any(UUID.class), eq("webp"), eq(cleanBytes)))
                .thenReturn("stored-id.webp");
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        when(mediaFileRepository.saveAndFlush(any(MediaFileEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        mediaService.upload(file, user);

        // Xác minh xử lý ảnh và ghi đĩa hoàn tất TRƯỚC khi mở DB transaction (không giữ kết nối HikariCP)
        InOrder order = inOrder(imageCompressionService, mockStorageService, transactionManager, mediaFileRepository);
        order.verify(imageCompressionService).process(file);
        order.verify(mockStorageService).store(any(UUID.class), eq("webp"), eq(cleanBytes));
        order.verify(transactionManager).getTransaction(any(TransactionDefinition.class));
        order.verify(mediaFileRepository).saveAndFlush(any(MediaFileEntity.class));
        order.verify(transactionManager).commit(txStatus);
    }

    private static AuthenticatedUser sampleUser() {
        return new AuthenticatedUser(
                UUID.randomUUID(),
                "user1",
                "USER",
                "ACTIVE",
                OffsetDateTime.now(ZoneOffset.UTC).minusDays(2),
                "jti-test",
                Instant.now().plusSeconds(3600)
        );
    }

    private static ViKidsProperties testProperties(Path storageDir) {
        return new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai("http://127.0.0.1:8000", "test-token", 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media(
                        storageDir.toString(),
                        20_971_520L,
                        5_242_880L,
                        12_000,
                        50_000_000L,
                        24,
                        "0 0 3 * * *"
                )
        );
    }
}
