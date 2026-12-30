package com.vikids.social.media.service;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.chat.security.ConversationPermissionGuard;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.enums.ConversationType;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.group.security.GroupPermissionGuard;
import com.vikids.social.media.dto.MediaDtos.MediaUploadResponse;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.repository.MediaFileRepository.DirectMessageMediaContextProjection;
import com.vikids.social.media.repository.MediaFileRepository.PostMediaContextProjection;
import com.vikids.social.media.service.ImageCompressionService.ProcessedImage;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Điều phối upload ảnh an toàn (kèm dọn tệp bù khi DB rollback) và phục vụ ảnh qua ma trận RBAC 4 nhánh + ETag mờ (RULE-S02, RULE-S05, RULE-S07)
@Service
public class MediaService {

    private static final Set<String> ALLOWED_SERVE_MIME_TYPES = Set.of(
            ImageCompressionService.MIME_JPEG,
            ImageCompressionService.MIME_PNG,
            ImageCompressionService.MIME_WEBP
    );

    private static final Set<String> LOCKED_VISIBILITIES = Set.of(
            VisibilityStatus.HELD_FOR_REVIEW.name(),
            VisibilityStatus.HIDDEN.name(),
            VisibilityStatus.PENDING_MODERATION.name(),
            VisibilityStatus.DELETED_BY_AUTHOR.name()
    );

    private static final Set<String> PUBLIC_VISIBILITIES = Set.of(
            VisibilityStatus.PUBLISHED.name(),
            VisibilityStatus.PUBLISHED_FLAGGED.name()
    );

    // Các trạng thái hàng chờ cho phép MODERATOR tải ảnh bằng chứng (trừ NOT_REQUIRED để bảo toàn Zero-Human-Eyes - RULE-S07)
    private static final Set<String> MODERATOR_EVIDENCE_REVIEW_STATUSES = Set.of(
            ReviewStatus.QUEUED.name(),
            ReviewStatus.UNDER_REVIEW.name(),
            ReviewStatus.APPEALED.name(),
            ReviewStatus.APPROVED.name(),
            ReviewStatus.REJECTED.name(),
            ReviewStatus.RESOLVED.name()
    );

    public record MediaServeResult(
            boolean notModified,
            Resource resource,
            String mimeType,
            long fileSizeBytes,
            String etag
    ) {
        static MediaServeResult notModified(String etag) {
            return new MediaServeResult(true, null, null, 0L, etag);
        }

        static MediaServeResult ok(Resource resource, String mimeType, long fileSizeBytes, String etag) {
            return new MediaServeResult(false, resource, mimeType, fileSizeBytes, etag);
        }
    }

    private final ImageCompressionService imageCompressionService;
    private final MediaStorageService mediaStorageService;
    private final MediaFileRepository mediaFileRepository;
    private final GroupPermissionGuard groupPermissionGuard;
    private final ConversationPermissionGuard conversationPermissionGuard;
    private final TransactionTemplate transactionTemplate;

    public MediaService(
            ImageCompressionService imageCompressionService,
            MediaStorageService mediaStorageService,
            MediaFileRepository mediaFileRepository,
            GroupPermissionGuard groupPermissionGuard,
            ConversationPermissionGuard conversationPermissionGuard,
            PlatformTransactionManager transactionManager
    ) {
        this.imageCompressionService = imageCompressionService;
        this.mediaStorageService = mediaStorageService;
        this.mediaFileRepository = mediaFileRepository;
        this.groupPermissionGuard = groupPermissionGuard;
        this.conversationPermissionGuard = conversationPermissionGuard;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // Luôn tách transaction lưu media_files độc lập để rollback rơi đúng khối catch xóa tệp bù của upload(...)
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public MediaUploadResponse upload(MultipartFile file, AuthenticatedUser currentUser) {
        if (currentUser == null || !Role.USER.name().equals(currentUser.roleCode())) {
            throw new ForbiddenException("Bạn không có quyền tải ảnh lên");
        }

        // Giải mã/nén ảnh và ghi đĩa hoàn toàn ngoài transaction để không giữ kết nối HikariCP
        ProcessedImage processed = imageCompressionService.process(file);
        UUID mediaId = UUID.randomUUID();
        String storagePath = mediaStorageService.store(mediaId, processed.extension(), processed.bytes());

        try {
            MediaFileEntity saved = transactionTemplate.execute(status -> {
                OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                MediaFileEntity entity = new MediaFileEntity(
                        mediaId,
                        currentUser.userId(),
                        storagePath,
                        processed.mimeType(),
                        processed.fileSizeBytes(),
                        processed.sha256Checksum(),
                        now
                );
                return mediaFileRepository.saveAndFlush(entity);
            });
            if (saved == null) {
                throw new IllegalStateException("Không thể lưu thông tin tệp ảnh vào cơ sở dữ liệu");
            }

            return new MediaUploadResponse(
                    saved.getId(),
                    saved.getMediaType(),
                    saved.getMimeType(),
                    saved.getFileSizeBytes(),
                    "/api/v1/media/" + saved.getId(),
                    saved.getCreatedAt()
            );
        } catch (RuntimeException | Error ex) {
            // Xóa tệp bù ngay nếu bước lưu DB lỗi hoặc rollback để tránh rác vật lý trên đĩa
            try {
                mediaStorageService.deleteIfExists(storagePath);
            } catch (RuntimeException cleanupEx) {
                ex.addSuppressed(cleanupEx);
            }
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public MediaServeResult getMedia(UUID mediaId, AuthenticatedUser viewer, String ifNoneMatchHeader) {
        // Chặn tuyệt đối ADMIN theo Strict Role Separation (RULE-S01)
        if (viewer != null && Role.ADMIN.name().equals(viewer.roleCode())) {
            throw new ForbiddenException("Quản trị viên không có quyền truy cập tệp ảnh người dùng");
        }

        MediaFileEntity media = mediaFileRepository.findById(mediaId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tệp ảnh"));

        // Bắt buộc kiểm tra 100% RBAC TRƯỚC khi đánh giá If-None-Match (304) để không rò rỉ trạng thái ảnh (RULE-S05)
        authorizeAccess(media, viewer);

        if (!ALLOWED_SERVE_MIME_TYPES.contains(media.getMimeType())) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        // ETag dạng mã băm mờ (opaque hash) không để lộ visibility_status hay storage_path (RULE-S05)
        String etag = computeOpaqueEtag(media.getId(), media.getSha256Checksum());
        if (matchesIfNoneMatch(ifNoneMatchHeader, etag)) {
            return MediaServeResult.notModified(etag);
        }

        Resource resource = mediaStorageService.loadAsResource(media.getStoragePath());
        return MediaServeResult.ok(resource, media.getMimeType(), media.getFileSizeBytes(), etag);
    }

    private void authorizeAccess(MediaFileEntity media, AuthenticatedUser viewer) {
        if (media.getPostId() != null) {
            authorizePostMedia(media.getPostId(), viewer);
            return;
        }

        Optional<DirectMessageMediaContextProjection> dmOpt =
                mediaFileRepository.findDirectMessageContextByMediaId(media.getId());
        if (dmOpt.isPresent()) {
            authorizeDirectMessageMedia(dmOpt.get(), viewer);
            return;
        }

        authorizeUnattachedMedia(media, viewer);
    }

    // Nhánh 1: Ảnh chưa gắn bài viết/tin nhắn chỉ cho chính uploader (USER) xem trước
    private void authorizeUnattachedMedia(MediaFileEntity media, AuthenticatedUser viewer) {
        boolean isUploaderUser = viewer != null
                && Role.USER.name().equals(viewer.roleCode())
                && media.getUploaderId().equals(viewer.userId());
        if (!isUploaderUser) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }
    }

    // Nhánh 2: Ảnh gắn bài viết (posts) — khóa chặt HELD_FOR_REVIEW/HIDDEN với mọi User/Guest (kể cả tác giả), kiểm tra nhóm & BLOCKED (RULE-S02)
    private void authorizePostMedia(UUID postId, AuthenticatedUser viewer) {
        PostMediaContextProjection post = mediaFileRepository.findPostMediaContextByPostId(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tệp ảnh"));

        if (isModerator(viewer)) {
            requireModeratorEvidenceAccess(post.getReviewStatus());
            return;
        }

        String visibility = post.getVisibilityStatus();
        if (LOCKED_VISIBILITIES.contains(visibility)) {
            if (viewer != null && viewer.userId().equals(post.getAuthorId())) {
                throw new ForbiddenException("Ảnh này hiện đang bị khóa kiểm duyệt hoặc đã bị ẩn");
            }
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        if (!PUBLIC_VISIBILITIES.contains(visibility)) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        if (!UserStatus.ACTIVE.name().equals(post.getAuthorStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        if (viewer != null
                && !viewer.userId().equals(post.getAuthorId())
                && mediaFileRepository.isBlockedBetween(viewer.userId(), post.getAuthorId())) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        if (post.getGroupId() != null) {
            if (!GroupStatus.ACTIVE.name().equals(post.getGroupStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
            }
            if (GroupPrivacy.PRIVATE.name().equals(post.getGroupPrivacy())) {
                if (viewer == null || !groupPermissionGuard.hasApprovedPermission(
                        post.getGroupId(),
                        viewer.userId(),
                        GroupPermissionGuard.FUNC_GROUP_POST,
                        GroupPermissionGuard.CMD_READ
                )) {
                    throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
                }
            }
        }
    }

    // Nhánh 3: Ảnh gắn tin nhắn (DIRECT & GROUP) — chỉ thành viên hiện tại không bị BLOCKED (kèm Lớp 3 CHAT_GROUP_MESSAGE:READ cho GROUP); khóa chặt HELD_FOR_REVIEW/HIDDEN (RULE-S07)
    private void authorizeDirectMessageMedia(DirectMessageMediaContextProjection dm, AuthenticatedUser viewer) {
        if (isModerator(viewer)) {
            requireModeratorEvidenceAccess(dm.getReviewStatus());
            return;
        }

        if (viewer == null) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        if (ConversationType.GROUP.name().equals(dm.getConversationType())) {
            if (!conversationPermissionGuard.hasPermission(
                    dm.getConversationId(),
                    viewer.userId(),
                    ConversationPermissionGuard.FUNC_CHAT_GROUP_MESSAGE,
                    ConversationPermissionGuard.CMD_READ
            )) {
                throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
            }
        } else {
            boolean participant = mediaFileRepository.isConversationParticipant(dm.getConversationId(), viewer.userId());
            if (!participant) {
                throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
            }
        }

        if (!viewer.userId().equals(dm.getSenderId())
                && mediaFileRepository.isBlockedBetween(viewer.userId(), dm.getSenderId())) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }

        String visibility = dm.getVisibilityStatus();
        if (LOCKED_VISIBILITIES.contains(visibility)) {
            throw new ForbiddenException("Ảnh tin nhắn này hiện đang bị khóa kiểm duyệt hoặc đã bị ẩn");
        }

        if (!PUBLIC_VISIBILITIES.contains(visibility)) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh");
        }
    }

    // Nhánh 4: MODERATOR chỉ được tải ảnh bằng chứng khi thực thể đang/đã vào hàng chờ kiểm duyệt (chặn NOT_REQUIRED)
    private void requireModeratorEvidenceAccess(String reviewStatus) {
        if (reviewStatus == null || !MODERATOR_EVIDENCE_REVIEW_STATUSES.contains(reviewStatus)) {
            throw new ForbiddenException("Kiểm duyệt viên chỉ được tải ảnh bằng chứng thuộc hàng chờ kiểm duyệt");
        }
    }

    private static boolean isModerator(AuthenticatedUser viewer) {
        return viewer != null && Role.MODERATOR.name().equals(viewer.roleCode());
    }

    public static String computeOpaqueEtag(UUID mediaId, String sha256Checksum) {
        String digest = HashUtils.sha256Hex(mediaId + ":" + sha256Checksum);
        return "\"" + digest + "\"";
    }

    static boolean matchesIfNoneMatch(String ifNoneMatchHeader, String currentEtag) {
        if (ifNoneMatchHeader == null || ifNoneMatchHeader.isBlank()) {
            return false;
        }
        String trimmedHeader = ifNoneMatchHeader.trim();
        if ("*".equals(trimmedHeader)) {
            return true;
        }
        String normalizedCurrent = stripWeakPrefix(currentEtag);
        for (String token : trimmedHeader.split(",")) {
            String candidate = stripWeakPrefix(token.trim());
            if (!candidate.isEmpty() && candidate.equals(normalizedCurrent)) {
                return true;
            }
        }
        return false;
    }

    private static String stripWeakPrefix(String etag) {
        if (etag.startsWith("W/") || etag.startsWith("w/")) {
            return etag.substring(2).trim();
        }
        return etag;
    }
}
