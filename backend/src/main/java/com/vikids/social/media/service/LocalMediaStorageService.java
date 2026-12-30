package com.vikids.social.media.service;

import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.ViKidsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

// Lưu trữ ảnh cục bộ theo UUID + đuôi chuẩn hóa từ MIME whitelist, chống Path Traversal tuyệt đối (RULE-S05)
@Service
public class LocalMediaStorageService implements MediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalMediaStorageService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "png", "webp");

    private final Path rootDir;
    private final Path realRootDir;

    public LocalMediaStorageService(ViKidsProperties properties) {
        String configuredDir = properties.media() != null && properties.media().storageDir() != null
                && !properties.media().storageDir().isBlank()
                ? properties.media().storageDir().trim()
                : "../storage/uploads";
        this.rootDir = Paths.get(configuredDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.rootDir);
            this.realRootDir = this.rootDir.toRealPath();
        } catch (IOException ex) {
            throw new UncheckedIOException("Không thể khởi tạo thư mục lưu trữ ảnh: " + this.rootDir, ex);
        }
    }

    @Override
    public String store(UUID mediaId, String normalizedExtension, byte[] content) {
        if (mediaId == null) {
            throw new BadRequestException("Thiếu mã định danh tệp ảnh");
        }
        String ext = normalizeExtension(normalizedExtension);
        String relativePath = mediaId + "." + ext;
        Path target = resolveSafePath(relativePath);
        Path tempFile = null;

        try {
            Files.createDirectories(rootDir);
            tempFile = Files.createTempFile(rootDir, "upload-" + mediaId + "-", ".tmp");
            Files.write(tempFile, content);
            try {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return relativePath;
        } catch (IOException ex) {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException cleanupEx) {
                    log.warn("Không thể xóa tệp tạm sau lỗi ghi {}: {}", tempFile.getFileName(), cleanupEx.getMessage());
                }
            }
            throw new UncheckedIOException("Không thể lưu tệp ảnh xuống đĩa", ex);
        }
    }

    @Override
    public Resource loadAsResource(String storagePath) {
        Path resolved = resolveSafePath(storagePath);
        if (Files.isSymbolicLink(resolved)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(resolved)) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }
        try {
            Path realPath = resolved.toRealPath();
            if (!realPath.startsWith(realRootDir) || realPath.equals(realRootDir)) {
                throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
            }
            Resource resource = new UrlResource(realPath.toUri());
            if (!resource.exists() || !resource.isReadable()) {
                throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
            }
            return resource;
        } catch (IOException ex) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }
    }

    @Override
    public String resolveLocalPath(String storagePath) {
        Path resolved = resolveSafePath(storagePath);
        if (Files.isSymbolicLink(resolved)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        Path relative = rootDir.relativize(resolved);
        Path canonicalCandidate = realRootDir.resolve(relative).normalize();
        if (!canonicalCandidate.startsWith(realRootDir) || canonicalCandidate.equals(realRootDir)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        if (Files.exists(canonicalCandidate, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(canonicalCandidate)
                    || !Files.isRegularFile(canonicalCandidate, LinkOption.NOFOLLOW_LINKS)) {
                throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
            }
            try {
                Path realPath = canonicalCandidate.toRealPath();
                if (!realPath.startsWith(realRootDir) || realPath.equals(realRootDir)) {
                    throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
                }
                return realPath.toString();
            } catch (IOException ex) {
                throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
            }
        }
        return canonicalCandidate.toString();
    }

    @Override
    public boolean deleteIfExists(String storagePath) {
        if (storagePath == null || storagePath.isBlank()) {
            return false;
        }
        Path resolved = resolveSafePath(storagePath);
        if (Files.isSymbolicLink(resolved)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        if (!Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        try {
            Path realPath = resolved.toRealPath();
            if (!realPath.startsWith(realRootDir) || realPath.equals(realRootDir)) {
                throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
            }
            return Files.deleteIfExists(realPath);
        } catch (NoSuchFileException ex) {
            return false;
        } catch (IOException ex) {
            log.warn("Không thể xóa tệp ảnh cục bộ {}: {}", storagePath, ex.getMessage());
            return false;
        }
    }

    Path resolveSafePath(String storagePath) {
        if (storagePath == null || storagePath.isBlank()) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        final Path inputPath;
        final Path candidate;
        try {
            inputPath = Paths.get(storagePath);
            if (inputPath.isAbsolute() || inputPath.getRoot() != null) {
                throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
            }
            candidate = rootDir.resolve(inputPath).normalize();
        } catch (InvalidPathException ex) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        // Chặn tuyệt đối Path Traversal (../, đường dẫn tuyệt đối hoặc symlink trỏ ra ngoài rootDir)
        if (!candidate.startsWith(rootDir) || candidate.equals(rootDir)) {
            throw new BadRequestException("Đường dẫn tệp ảnh không hợp lệ");
        }
        return candidate;
    }

    private static String normalizeExtension(String extension) {
        if (extension == null) {
            throw new BadRequestException("Phần mở rộng tệp ảnh không hợp lệ");
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(normalized)) {
            throw new BadRequestException("Phần mở rộng tệp ảnh không được hỗ trợ");
        }
        return normalized;
    }
}
