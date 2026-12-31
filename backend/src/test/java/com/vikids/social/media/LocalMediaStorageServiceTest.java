package com.vikids.social.media;

import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.media.service.LocalMediaStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalMediaStorageServiceTest {

    @Test
    void resolveLocalPath_validRelativeFile_returnsCanonicalPathWithinRootDir(@TempDir Path tempDir) throws Exception {
        LocalMediaStorageService storage = new LocalMediaStorageService(testProperties(tempDir));
        Path realRootDir = tempDir.toRealPath();

        // 1. Tệp thường đã lưu trên đĩa
        UUID storedId = UUID.randomUUID();
        String storedPath = storage.store(storedId, "jpg", "valid-image".getBytes(StandardCharsets.UTF_8));
        String resolvedStored = storage.resolveLocalPath(storedPath);
        assertThat(resolvedStored).isEqualTo(realRootDir.resolve(storedPath).toString());

        // 2. Đường dẫn tương đối hợp lệ của tệp chưa tạo trên đĩa
        String virtualPath = UUID.randomUUID() + ".webp";
        String resolvedVirtual = storage.resolveLocalPath(virtualPath);
        assertThat(resolvedVirtual).isEqualTo(realRootDir.resolve(virtualPath).toString());
    }

    @Test
    void resolveLocalPath_blocksTraversalAbsolutePathsAndDirectories(
            @TempDir Path tempDir,
            @TempDir Path outsideDir
    ) throws Exception {
        LocalMediaStorageService storage = new LocalMediaStorageService(testProperties(tempDir));

        Path nestedDir = Files.createDirectory(tempDir.resolve("nested-dir"));
        assertThat(Files.isDirectory(nestedDir)).isTrue();

        Path insideFile = tempDir.resolve("inside.jpg");
        Files.writeString(insideFile, "inside-bytes", StandardCharsets.UTF_8);

        Path outsideFile = outsideDir.resolve("outside.jpg");
        Files.writeString(outsideFile, "outside-bytes", StandardCharsets.UTF_8);

        // Chặn null, blank, thư mục gốc
        assertThatThrownBy(() -> storage.resolveLocalPath(null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath("   "))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath("."))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath("./"))
                .isInstanceOf(BadRequestException.class);

        // Chặn Path Traversal (../)
        assertThatThrownBy(() -> storage.resolveLocalPath("../outside.jpg"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath("nested-dir/../../outside.jpg"))
                .isInstanceOf(BadRequestException.class);

        // Chặn đường dẫn tuyệt đối (cả ngoài lẫn trong rootDir) và root-anchored path
        assertThatThrownBy(() -> storage.resolveLocalPath("/etc/passwd"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath(outsideFile.toAbsolutePath().toString()))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath(insideFile.toAbsolutePath().toString()))
                .isInstanceOf(BadRequestException.class);

        // Chặn thư mục tồn tại trong rootDir (không phải regular file)
        assertThatThrownBy(() -> storage.resolveLocalPath("nested-dir"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.resolveLocalPath("nested-dir/"))
                .isInstanceOf(BadRequestException.class);

        // Chặn ký tự NUL
        assertThatThrownBy(() -> storage.resolveLocalPath("bad\0name.jpg"))
                .isInstanceOf(BadRequestException.class);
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
