package com.vikids.social.comment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.audit.AuditService;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.comment.dto.CommentDtos.CommentLikeResponse;
import com.vikids.social.comment.dto.CommentDtos.CommentResponse;
import com.vikids.social.comment.dto.CommentDtos.CreateCommentRequest;
import com.vikids.social.comment.dto.CommentDtos.UpdateCommentRequest;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentLikeRepository;
import com.vikids.social.comment.repository.CommentLikeRepository.CommentCountProjection;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.comment.repository.CommentRepository.CommentSummaryProjection;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfanityMasker;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.group.security.GroupPermissionGuard;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.ModerationClaimRepository;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostCacheService.PublicPostSnapshot;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class CommentService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;
    private static final int MAX_COMMENT_DEPTH = 32;
    private static final int MAX_PAGE_SIZE = 50;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );

    public record CreateCommentResult(CommentResponse comment, boolean replayed) {}

    private final CommentRepository commentRepository;
    private final CommentLikeRepository commentLikeRepository;
    private final PostRepository postRepository;
    private final PostCacheService postCacheService;
    private final GroupRepository groupRepository;
    private final GroupPermissionGuard groupPermissionGuard;
    private final UserRepository userRepository;
    private final ModerationJobRepository moderationJobRepository;
    private final ModerationClaimRepository moderationClaimRepository;
    private final AuditService auditService;
    private final ProfanityMasker profanityMasker;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;

    public CommentService(
            CommentRepository commentRepository,
            CommentLikeRepository commentLikeRepository,
            PostRepository postRepository,
            PostCacheService postCacheService,
            GroupRepository groupRepository,
            GroupPermissionGuard groupPermissionGuard,
            UserRepository userRepository,
            ModerationJobRepository moderationJobRepository,
            ModerationClaimRepository moderationClaimRepository,
            AuditService auditService,
            ProfanityMasker profanityMasker,
            ObjectMapper objectMapper,
            Validator validator,
            PlatformTransactionManager transactionManager
    ) {
        this.commentRepository = commentRepository;
        this.commentLikeRepository = commentLikeRepository;
        this.postRepository = postRepository;
        this.postCacheService = postCacheService;
        this.groupRepository = groupRepository;
        this.groupPermissionGuard = groupPermissionGuard;
        this.userRepository = userRepository;
        this.moderationJobRepository = moderationJobRepository;
        this.moderationClaimRepository = moderationClaimRepository;
        this.auditService = auditService;
        this.profanityMasker = profanityMasker;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
    }

    // =========================================================================
    // Read Flows
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<CommentResponse> getPostComments(
            UUID postId,
            AuthenticatedUser viewer,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        // Kiểm tra RBAC bài viết giống hệt GET /api/v1/posts/{postId} (RULE-S02)
        PublicPostSnapshot snapshot = postCacheService.getPostSnapshot(postId);
        verifyReadablePost(snapshot, viewer);

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<CommentSummaryProjection> rawPage = viewer == null
                ? commentRepository.findVisibleCommentsForGuest(postId, pageable)
                : commentRepository.findVisibleCommentsForUser(postId, viewer.userId(), pageable);

        boolean postInteractable = isPubliclyVisibleStatus(snapshot.visibilityStatus());
        List<CommentResponse> items = assembleCommentResponses(rawPage.getContent(), viewer, postInteractable);
        return new PageResponse<>(
                items,
                rawPage.getNumber() + 1,
                rawPage.getSize(),
                rawPage.getTotalElements(),
                rawPage.getTotalPages(),
                rawPage.hasNext()
        );
    }

    // =========================================================================
    // Write Flows
    // =========================================================================

    public CreateCommentResult createComment(
            AuthenticatedUser currentUser,
            UUID postId,
            String rawIdempotencyKey,
            JsonNode rawPayload
    ) {
        if (rawPayload == null || !rawPayload.isObject()) {
            throw new BadRequestException("Dữ liệu tạo bình luận phải là JSON object hợp lệ");
        }

        String createKey = parseAndValidateIdempotencyKey(rawIdempotencyKey);
        // Băm trực tiếp trên rawPayload JSON chuẩn hóa để khớp 100% với RateLimitFilter (RULE-S06)
        String requestHash = HashUtils.canonicalJsonSha256(rawPayload, objectMapper);
        CreateCommentRequest request = parseAndValidateCreateRequest(rawPayload);

        try {
            return transactionTemplate.execute(
                    status -> createCommentInTransaction(currentUser, postId, createKey, requestHash, request)
            );
        } catch (DataIntegrityViolationException ex) {
            // Xử lý an toàn race condition khi 2 request cùng Idempotency-Key đến đồng thời
            if (createKey != null) {
                CreateCommentResult replay = readOnlyTransactionTemplate.execute(
                        status -> resolveIdempotencyReplayOrConflict(currentUser, postId, createKey, requestHash)
                );
                if (replay != null) {
                    return replay;
                }
            }
            throw ex;
        }
    }

    @Transactional
    public CommentResponse updateComment(
            AuthenticatedUser currentUser,
            UUID commentId,
            UpdateCommentRequest request
    ) {
        CommentEntity comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bình luận"));

        if (!comment.getAuthorId().equals(currentUser.userId())) {
            throw new ForbiddenException("Bạn chỉ có thể chỉnh sửa bình luận của chính mình");
        }

        // Cấm sửa bình luận đang HELD_FOR_REVIEW / HIDDEN / DELETED_BY_AUTHOR để không vượt kiểm duyệt (RULE-A02)
        if (!isPubliclyVisibleStatus(comment.getVisibilityStatus())) {
            throw new ConflictException(
                    "CONFLICT",
                    "Không thể chỉnh sửa bình luận ở trạng thái hiện tại (" + comment.getVisibilityStatus() + ")"
            );
        }

        PostEntity post = loadInteractablePostOrThrow(currentUser, comment.getPostId());

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String currentVisibility = comment.getVisibilityStatus();
        int nextRevision = comment.getContentRevision() + 1;

        // Luôn lưu nguyên văn bản gốc chưa che *** vào PostgreSQL (RULE-A06)
        comment.setBody(request.body());
        comment.setContentRevision(nextRevision);
        comment.setUpdatedAt(now);
        commentRepository.saveAndFlush(comment);

        enqueueCommentModerationJob(comment, now);

        auditService.record(
                EntityType.COMMENT.name(),
                comment.getId(),
                nextRevision,
                comment.getDecisionVersion(),
                currentUser.userId(),
                currentUser.roleCode(),
                "COMMENT_UPDATED",
                "Tác giả chỉnh sửa nội dung bình luận",
                currentVisibility,
                currentVisibility,
                comment.getPolicyVersion(),
                buildCommentAuditDetails(post.getId(), comment.getParentId(), comment.getDepth(), post.getGroupId())
        );

        return loadAndAssembleSingleComment(comment.getId(), currentUser);
    }

    @Transactional
    public void deleteComment(AuthenticatedUser currentUser, UUID commentId) {
        CommentEntity comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bình luận"));

        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(comment.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bình luận");
        }

        PostEntity post = postRepository.findById(comment.getPostId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String beforeVisibility = comment.getVisibilityStatus();

        if (comment.getAuthorId().equals(currentUser.userId())) {
            // Cấm tác giả tự xóa bình luận đang HELD_FOR_REVIEW hoặc HIDDEN để tránh kẹt claim/né strike (docs/04)
            if (VisibilityStatus.HELD_FOR_REVIEW.name().equals(beforeVisibility)
                    || VisibilityStatus.HIDDEN.name().equals(beforeVisibility)) {
                throw new ForbiddenException("Không thể xóa bình luận đang được kiểm duyệt hoặc đã bị ẩn");
            }
            if (post.getGroupId() != null) {
                GroupEntity group = groupRepository.findById(post.getGroupId())
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
                if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                    throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể thao tác bình luận");
                }
            }

            boolean hasOpenReview = ReviewStatus.QUEUED.name().equals(comment.getReviewStatus())
                    || ReviewStatus.UNDER_REVIEW.name().equals(comment.getReviewStatus());
            if (hasOpenReview) {
                comment.setReviewStatus(ReviewStatus.RESOLVED.name());
            }
            comment.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
            comment.setDecisionVersion(comment.getDecisionVersion() + 1);
            comment.setUpdatedAt(now);
            commentRepository.save(comment);

            if (hasOpenReview) {
                moderationClaimRepository.deleteByEntityTypeAndEntityId(EntityType.COMMENT.name(), comment.getId());
            }

            auditService.record(
                    EntityType.COMMENT.name(),
                    comment.getId(),
                    comment.getContentRevision(),
                    comment.getDecisionVersion(),
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "COMMENT_DELETED_BY_AUTHOR",
                    "Tác giả xóa mềm bình luận",
                    beforeVisibility,
                    VisibilityStatus.DELETED_BY_AUTHOR.name(),
                    comment.getPolicyVersion(),
                    buildCommentAuditDetails(post.getId(), comment.getParentId(), comment.getDepth(), post.getGroupId())
            );

            evictPostDetailsAfterCommit(post.getId());
            return;
        }

        // Chủ nhóm có quyền GROUP_POST:DELETE_ANY (qua ma trận group_role_permissions, không hard-code OWNER - RULE-S01)
        // Kiểm tra quyền Chủ nhóm trước khi kiểm tra trạng thái nhóm để không lộ trạng thái SUSPENDED/ARCHIVED cho người ngoài
        if (post.getGroupId() != null
                && groupPermissionGuard.canDeleteAnyGroupPost(post.getGroupId(), currentUser.userId())) {
            GroupEntity group = groupRepository.findById(post.getGroupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động");
            }
            if (VisibilityStatus.HIDDEN.name().equals(beforeVisibility)) {
                throw new ConflictException("CONFLICT", "Bình luận đã ở trạng thái ẩn");
            }

            if (!ReviewStatus.NOT_REQUIRED.name().equals(comment.getReviewStatus())) {
                comment.setReviewStatus(ReviewStatus.RESOLVED.name());
            }
            comment.setVisibilityStatus(VisibilityStatus.HIDDEN.name());
            comment.setDecisionVersion(comment.getDecisionVersion() + 1);
            comment.setUpdatedAt(now);
            commentRepository.save(comment);

            // Nhả moderation_claims đang mở (nếu có) để tránh kẹt hàng chờ Moderator
            moderationClaimRepository.deleteByEntityTypeAndEntityId(EntityType.COMMENT.name(), comment.getId());

            auditService.record(
                    EntityType.COMMENT.name(),
                    comment.getId(),
                    comment.getContentRevision(),
                    comment.getDecisionVersion(),
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "GROUP_OWNER_COMMENT_HIDDEN",
                    "Chủ nhóm ẩn bình luận vi phạm nội quy nhóm",
                    beforeVisibility,
                    VisibilityStatus.HIDDEN.name(),
                    comment.getPolicyVersion(),
                    buildCommentAuditDetails(post.getId(), comment.getParentId(), comment.getDepth(), post.getGroupId())
            );

            evictPostDetailsAfterCommit(post.getId());
            return;
        }

        throw new ForbiddenException("Bạn không có quyền xóa bình luận này");
    }

    @Transactional
    public CommentLikeResponse likeComment(AuthenticatedUser currentUser, UUID commentId) {
        CommentEntity comment = loadInteractableCommentOrThrow(currentUser, commentId);
        commentLikeRepository.insertIfNotExists(
                comment.getId(),
                currentUser.userId(),
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        long likeCount = commentLikeRepository.countByIdCommentId(comment.getId());
        return new CommentLikeResponse(comment.getId(), likeCount, true);
    }

    @Transactional
    public CommentLikeResponse unlikeComment(AuthenticatedUser currentUser, UUID commentId) {
        CommentEntity comment = loadInteractableCommentOrThrow(currentUser, commentId);
        commentLikeRepository.deleteByCommentIdAndUserId(comment.getId(), currentUser.userId());
        long likeCount = commentLikeRepository.countByIdCommentId(comment.getId());
        return new CommentLikeResponse(comment.getId(), likeCount, false);
    }

    // =========================================================================
    // Internal transactional & RBAC validation helpers
    // =========================================================================

    private CreateCommentResult createCommentInTransaction(
            AuthenticatedUser currentUser,
            UUID postId,
            String createKey,
            String requestHash,
            CreateCommentRequest request
    ) {
        if (createKey != null) {
            CreateCommentResult replay = resolveIdempotencyReplayOrConflict(currentUser, postId, createKey, requestHash);
            if (replay != null) {
                return replay;
            }
        }

        PostEntity post = loadInteractablePostOrThrow(currentUser, postId);

        UUID parentId = request.parentId();
        int depth = 0;
        if (parentId != null) {
            CommentEntity parent = validateAndLoadParentComment(currentUser, post.getId(), parentId);
            depth = parent.getDepth() + 1;
            if (depth > MAX_COMMENT_DEPTH) {
                throw new BadRequestException("Độ sâu bình luận phản hồi không được vượt quá " + MAX_COMMENT_DEPTH + " cấp");
            }
        }

        UUID commentId = UUID.randomUUID();
        if (commentId.equals(parentId)) {
            commentId = UUID.randomUUID();
        }

        // 100% Publish-First: lưu nguyên bản gốc (không trim/mask để khớp RateLimitFilter) + ModerationJob + AuditLog cùng 1 TX (RULE-A02/RULE-A06)
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        CommentEntity comment = new CommentEntity(
                commentId,
                post.getId(),
                parentId,
                currentUser.userId(),
                request.body(),
                depth,
                createKey,
                requestHash,
                now
        );
        commentRepository.saveAndFlush(comment);

        enqueueCommentModerationJob(comment, now);

        auditService.record(
                EntityType.COMMENT.name(),
                comment.getId(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                currentUser.userId(),
                currentUser.roleCode(),
                "COMMENT_CREATED",
                "Người dùng tạo bình luận mới",
                null,
                VisibilityStatus.PUBLISHED.name(),
                comment.getPolicyVersion(),
                buildCommentAuditDetails(post.getId(), parentId, depth, post.getGroupId())
        );

        // Evict cache postDetails sau commit để cập nhật commentCount trên PostResponse (RULE-P01)
        evictPostDetailsAfterCommit(post.getId());

        CommentResponse response = loadAndAssembleSingleComment(comment.getId(), currentUser);
        return new CreateCommentResult(response, false);
    }

    private CreateCommentResult resolveIdempotencyReplayOrConflict(
            AuthenticatedUser currentUser,
            UUID postId,
            String createKey,
            String requestHash
    ) {
        Optional<CommentEntity> existingOpt = commentRepository.findByAuthorIdAndCreateKey(currentUser.userId(), createKey);
        if (existingOpt.isEmpty()) {
            return null;
        }
        CommentEntity existing = existingOpt.get();
        // Phải khớp đồng thời post_id và request_hash để đồng bộ 100% với RateLimitFilter.isValidIdempotentReplay (RULE-S06)
        if (Objects.equals(existing.getPostId(), postId)
                && existing.getRequestHash() != null
                && requestHash != null
                && existing.getRequestHash().equalsIgnoreCase(requestHash)) {
            return new CreateCommentResult(loadAndAssembleSingleComment(existing.getId(), currentUser), true);
        }
        throw new ConflictException(
                "IDEMPOTENCY_CONFLICT",
                "Idempotency-Key đã được sử dụng cho một yêu cầu có nội dung hoặc bài viết khác"
        );
    }

    private PostEntity loadInteractablePostOrThrow(AuthenticatedUser currentUser, UUID postId) {
        PostEntity post = postRepository.findById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));

        boolean isAuthor = post.getAuthorId().equals(currentUser.userId());
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(post.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bài viết");
        }
        if (!isPubliclyVisibleStatus(post.getVisibilityStatus())) {
            // Không rò rỉ sự tồn tại của bài HELD_FOR_REVIEW/HIDDEN cho người khác (RULE-S02)
            if (isAuthor) {
                throw new ForbiddenException("Không thể tương tác với bài viết hiện không ở trạng thái công khai");
            }
            throw new ResourceNotFoundException("Không tìm thấy bài viết");
        }

        if (!isAuthor) {
            UserEntity author = userRepository.findById(post.getAuthorId()).orElse(null);
            if (author == null || !UserStatus.ACTIVE.name().equals(author.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
            if (isBlockedTwoWay(currentUser.userId(), post.getAuthorId())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
        }

        if (post.getGroupId() != null) {
            GroupEntity group = groupRepository.findById(post.getGroupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                // Nhóm bị SUSPENDED / ARCHIVED chặn mọi thao tác ghi/tương tác mới -> 403 FORBIDDEN (docs/02 Mục 4.4)
                throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể thao tác trên bài viết này");
            }
            if (GroupPrivacy.PRIVATE.name().equals(group.getPrivacy())) {
                groupPermissionGuard.requireCanReadGroupPosts(group.getId(), currentUser.userId());
            }
        }

        return post;
    }

    private CommentEntity validateAndLoadParentComment(
            AuthenticatedUser currentUser,
            UUID postId,
            UUID parentId
    ) {
        CommentEntity parent = commentRepository.findById(parentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bình luận cha"));

        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(parent.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bình luận cha");
        }

        // Kiểm tra trạng thái bình luận cha, tác giả ACTIVE và không BLOCKED 2 chiều trước khi so sánh postId (chặn existence oracle)
        boolean isParentAuthor = parent.getAuthorId().equals(currentUser.userId());
        if (!isPubliclyVisibleStatus(parent.getVisibilityStatus())) {
            if (isParentAuthor && Objects.equals(parent.getPostId(), postId)) {
                throw new ForbiddenException("Không thể phản hồi bình luận hiện không ở trạng thái công khai");
            }
            throw new ResourceNotFoundException("Không tìm thấy bình luận cha");
        }

        if (!isParentAuthor) {
            UserEntity parentAuthor = userRepository.findById(parent.getAuthorId()).orElse(null);
            if (parentAuthor == null || !UserStatus.ACTIVE.name().equals(parentAuthor.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bình luận cha");
            }
            if (isBlockedTwoWay(currentUser.userId(), parent.getAuthorId())) {
                throw new ResourceNotFoundException("Không tìm thấy bình luận cha");
            }
        }

        if (!Objects.equals(parent.getPostId(), postId)) {
            if (isParentPostReadableByUser(currentUser, parent.getPostId())) {
                throw new BadRequestException("Bình luận cha không thuộc bài viết này");
            }
            throw new ResourceNotFoundException("Không tìm thấy bình luận cha");
        }

        return parent;
    }

    private boolean isParentPostReadableByUser(AuthenticatedUser currentUser, UUID parentPostId) {
        PostEntity parentPost = postRepository.findById(parentPostId).orElse(null);
        if (parentPost == null || !isPubliclyVisibleStatus(parentPost.getVisibilityStatus())) {
            return false;
        }

        if (!parentPost.getAuthorId().equals(currentUser.userId())) {
            UserEntity parentPostAuthor = userRepository.findById(parentPost.getAuthorId()).orElse(null);
            if (parentPostAuthor == null || !UserStatus.ACTIVE.name().equals(parentPostAuthor.getStatus())) {
                return false;
            }
            if (isBlockedTwoWay(currentUser.userId(), parentPost.getAuthorId())) {
                return false;
            }
        }

        if (parentPost.getGroupId() != null) {
            GroupEntity group = groupRepository.findById(parentPost.getGroupId()).orElse(null);
            if (group == null || !GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                return false;
            }
            if (GroupPrivacy.PRIVATE.name().equals(group.getPrivacy())
                    && !groupPermissionGuard.hasApprovedPermission(
                            group.getId(),
                            currentUser.userId(),
                            GroupPermissionGuard.FUNC_GROUP_POST,
                            GroupPermissionGuard.CMD_READ
                    )) {
                return false;
            }
        }

        return true;
    }

    private CommentEntity loadInteractableCommentOrThrow(AuthenticatedUser currentUser, UUID commentId) {
        CommentEntity comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bình luận"));

        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(comment.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bình luận");
        }

        boolean isCommentAuthor = comment.getAuthorId().equals(currentUser.userId());
        if (!isPubliclyVisibleStatus(comment.getVisibilityStatus())) {
            if (isCommentAuthor) {
                throw new ForbiddenException("Không thể tương tác với bình luận hiện không ở trạng thái công khai");
            }
            throw new ResourceNotFoundException("Không tìm thấy bình luận");
        }

        if (!isCommentAuthor) {
            UserEntity commentAuthor = userRepository.findById(comment.getAuthorId()).orElse(null);
            if (commentAuthor == null || !UserStatus.ACTIVE.name().equals(commentAuthor.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bình luận");
            }
            if (isBlockedTwoWay(currentUser.userId(), comment.getAuthorId())) {
                throw new ResourceNotFoundException("Không tìm thấy bình luận");
            }
        }

        // Kiểm tra đầy đủ RBAC của bài viết gốc, nhóm PRIVATE/SUSPENDED và chặn 2 chiều với tác giả bài viết
        loadInteractablePostOrThrow(currentUser, comment.getPostId());
        return comment;
    }

    private void enqueueCommentModerationJob(CommentEntity comment, OffsetDateTime now) {
        ModerationJobEntity job = new ModerationJobEntity(
                UUID.randomUUID(),
                resolveUniqueJobRequestId(),
                EntityType.COMMENT.name(),
                comment.getId(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                comment.getPolicyVersion(),
                now
        );
        moderationJobRepository.save(job);
    }

    private UUID resolveUniqueJobRequestId() {
        String mdcRequestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (mdcRequestId != null && !mdcRequestId.isBlank()) {
            try {
                UUID parsed = UUID.fromString(mdcRequestId.trim());
                if (!moderationJobRepository.existsByRequestId(parsed)) {
                    return parsed;
                }
            } catch (IllegalArgumentException ignored) {
                // X-Request-Id không phải UUID -> sinh UUID mới cho cột request_id
            }
        }
        return UUID.randomUUID();
    }

    private CreateCommentRequest parseAndValidateCreateRequest(JsonNode rawPayload) {
        CreateCommentRequest request;
        try {
            request = objectMapper.treeToValue(rawPayload, CreateCommentRequest.class);
        } catch (JsonProcessingException ex) {
            throw new BadRequestException("Dữ liệu tạo bình luận không hợp lệ");
        }
        if (request == null) {
            throw new BadRequestException("Dữ liệu tạo bình luận không hợp lệ");
        }

        Set<ConstraintViolation<CreateCommentRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            ConstraintViolation<CreateCommentRequest> first = violations.iterator().next();
            throw new BadRequestException(first.getPropertyPath() + ": " + first.getMessage());
        }
        return request;
    }

    private String parseAndValidateIdempotencyKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH || !UUID_PATTERN.matcher(trimmed).matches()) {
            throw new BadRequestException("Idempotency-Key phải là chuỗi UUID hợp lệ (tối đa 64 ký tự)");
        }
        return trimmed;
    }

    // =========================================================================
    // DTO assembly & helpers
    // =========================================================================

    private void verifyReadablePost(PublicPostSnapshot snapshot, AuthenticatedUser viewer) {
        if (snapshot == null || VisibilityStatus.DELETED_BY_AUTHOR.name().equals(snapshot.visibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bài viết");
        }

        UUID viewerId = viewer != null ? viewer.userId() : null;
        boolean isAuthor = viewerId != null && viewerId.equals(snapshot.authorId());

        if (!isPubliclyVisibleStatus(snapshot.visibilityStatus())) {
            // Không rò rỉ sự tồn tại của bài PENDING_MODERATION / HELD_FOR_REVIEW / HIDDEN cho Guest hoặc User khác (RULE-S02)
            if (!isAuthor) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
        }

        if (!isAuthor) {
            if (!UserStatus.ACTIVE.name().equals(snapshot.authorStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
            if (viewerId != null && isBlockedTwoWay(viewerId, snapshot.authorId())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
        }

        if (snapshot.groupId() != null) {
            if (!GroupStatus.ACTIVE.name().equals(snapshot.groupStatus())) {
                // Nhóm bị SUSPENDED / ARCHIVED ẩn toàn bộ bài viết & bình luận với Guest/User (RULE-S02)
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
            if (GroupPrivacy.PRIVATE.name().equals(snapshot.groupPrivacy())) {
                if (viewerId == null) {
                    throw new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm riêng tư để xem bình luận bài viết này");
                }
                groupPermissionGuard.requireCanReadGroupPosts(snapshot.groupId(), viewerId);
            }
        }
    }

    private CommentResponse loadAndAssembleSingleComment(UUID commentId, AuthenticatedUser viewer) {
        CommentSummaryProjection row = commentRepository.findProjectionById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bình luận"));

        UUID viewerId = viewer != null ? viewer.userId() : null;
        boolean isAuthor = viewerId != null && viewerId.equals(row.getAuthorId());
        boolean canEdit = isAuthor && isPubliclyVisibleStatus(row.getVisibilityStatus());
        boolean appealableVisibility = VisibilityStatus.HELD_FOR_REVIEW.name().equals(row.getVisibilityStatus())
                || VisibilityStatus.HIDDEN.name().equals(row.getVisibilityStatus());
        boolean canAppeal = isAuthor
                && appealableVisibility
                && !commentRepository.hasBlockingAppeal(row.getId(), row.getContentRevision(), row.getDecisionVersion())
                && !commentRepository.isHiddenByGroupOwner(row.getId(), row.getDecisionVersion());

        long likeCount = commentLikeRepository.countByIdCommentId(row.getId());
        boolean likedByMe = viewerId != null
                && commentLikeRepository.existsByIdCommentIdAndIdUserId(row.getId(), viewerId);

        return toCommentResponse(row, likeCount, likedByMe, canEdit, canAppeal);
    }

    private List<CommentResponse> assembleCommentResponses(
            List<CommentSummaryProjection> rows,
            AuthenticatedUser viewer,
            boolean postInteractable
    ) {
        if (rows.isEmpty()) {
            return List.of();
        }

        UUID viewerId = viewer != null ? viewer.userId() : null;
        List<UUID> commentIds = new ArrayList<>(rows.size());
        for (CommentSummaryProjection row : rows) {
            commentIds.add(row.getId());
        }

        // Batch-load likeCount và likedByMe trong 1–2 truy vấn cho cả trang (chống N+1 - RULE-P01)
        Map<UUID, Long> likeCountByCommentId = toLikeCountMap(commentLikeRepository.countByCommentIds(commentIds));
        Set<UUID> likedCommentIds = viewerId != null
                ? new HashSet<>(commentLikeRepository.findLikedCommentIdsByUser(viewerId, commentIds))
                : Set.of();

        List<CommentResponse> result = new ArrayList<>(rows.size());
        for (CommentSummaryProjection row : rows) {
            boolean isAuthor = viewerId != null && viewerId.equals(row.getAuthorId());
            boolean canEdit = isAuthor && postInteractable && isPubliclyVisibleStatus(row.getVisibilityStatus());
            // Danh sách công khai chỉ gồm PUBLISHED/PUBLISHED_FLAGGED nên canAppeal = false
            boolean canAppeal = false;

            result.add(toCommentResponse(
                    row,
                    likeCountByCommentId.getOrDefault(row.getId(), 0L),
                    likedCommentIds.contains(row.getId()),
                    canEdit,
                    canAppeal
            ));
        }
        return result;
    }

    private CommentResponse toCommentResponse(
            CommentSummaryProjection row,
            long likeCount,
            boolean likedByMe,
            boolean canEdit,
            boolean canAppeal
    ) {
        UserSummaryDto author = new UserSummaryDto(
                row.getAuthorId(),
                row.getAuthorUsername(),
                row.getAuthorDisplayName(),
                row.getAuthorAvatarUrl()
        );

        // Che từ chửi tục nặng chỉ ở tầng DTO cho USER/GUEST; giữ nguyên rawBody khi canEdit == true (RULE-A06)
        String maskedBody = profanityMasker.mask(row.getBody());
        String rawBody = canEdit ? row.getBody() : null;

        return new CommentResponse(
                row.getId(),
                row.getPostId(),
                row.getParentId(),
                author,
                maskedBody,
                rawBody,
                row.getDepth(),
                row.getContentRevision(),
                row.getDecisionVersion(),
                row.getVisibilityStatus(),
                row.getReviewStatus(),
                row.getRiskTier(),
                likeCount,
                likedByMe,
                canEdit,
                canAppeal,
                toUtcOffsetDateTime(row.getCreatedAt()),
                toUtcOffsetDateTime(row.getUpdatedAt())
        );
    }

    private Map<UUID, Long> toLikeCountMap(List<CommentCountProjection> rows) {
        Map<UUID, Long> map = new HashMap<>(rows.size());
        for (CommentCountProjection row : rows) {
            map.put(row.getCommentId(), row.getCount());
        }
        return map;
    }

    private boolean isBlockedTwoWay(UUID userA, UUID userB) {
        if (userA == null || userB == null || Objects.equals(userA, userB)) {
            return false;
        }
        return postCacheService.getBlockedUserIds(userA).contains(userB);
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

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    static boolean isPubliclyVisibleStatus(String visibilityStatus) {
        return VisibilityStatus.PUBLISHED.name().equals(visibilityStatus)
                || VisibilityStatus.PUBLISHED_FLAGGED.name().equals(visibilityStatus);
    }

    private Map<String, Object> buildCommentAuditDetails(UUID postId, UUID parentId, int depth, UUID groupId) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (postId != null) {
            details.put("postId", postId.toString());
        }
        if (parentId != null) {
            details.put("parentId", parentId.toString());
        }
        details.put("depth", depth);
        if (groupId != null) {
            details.put("groupId", groupId.toString());
        }
        return details.isEmpty() ? Collections.emptyMap() : details;
    }
}
