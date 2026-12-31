package com.vikids.social.post;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.audit.AuditService;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfanityMasker;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.group.security.GroupPermissionGuard;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.policy.PriorityScoreService;
import com.vikids.social.moderation.repository.ModerationClaimRepository;
import com.vikids.social.moderation.service.ModerationJobEnqueueService;
import com.vikids.social.post.PostCacheService.PublicPostSnapshot;
import com.vikids.social.post.PostDtos.CreatePostRequest;
import com.vikids.social.post.PostDtos.PostGroupSummaryDto;
import com.vikids.social.post.PostDtos.PostLikeResponse;
import com.vikids.social.post.PostDtos.PostMediaDto;
import com.vikids.social.post.PostDtos.PostResponse;
import com.vikids.social.post.PostDtos.PostViewResponse;
import com.vikids.social.post.PostDtos.SharedPostDto;
import com.vikids.social.post.PostDtos.UpdatePostRequest;
import com.vikids.social.post.PostLikeRepository.PostCountProjection;
import com.vikids.social.post.PostRepository.EntityCountProjection;
import com.vikids.social.post.PostRepository.PostSummaryProjection;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class PostService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;
    private static final int MAX_MEDIA_PER_POST = 4;
    private static final int MAX_PAGE_SIZE = 50;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );

    public record CreatePostResult(PostResponse post, boolean replayed) {}

    private final PostRepository postRepository;
    private final PostLikeRepository postLikeRepository;
    private final PostCacheService postCacheService;
    private final MediaFileRepository mediaFileRepository;
    private final GroupRepository groupRepository;
    private final GroupPermissionGuard groupPermissionGuard;
    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final ModerationJobEnqueueService moderationJobEnqueueService;
    private final ModerationClaimRepository moderationClaimRepository;
    private final PriorityScoreService priorityScoreService;
    private final AuditService auditService;
    private final ProfanityMasker profanityMasker;
    private final CacheManager cacheManager;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;

    public PostService(
            PostRepository postRepository,
            PostLikeRepository postLikeRepository,
            PostCacheService postCacheService,
            MediaFileRepository mediaFileRepository,
            GroupRepository groupRepository,
            GroupPermissionGuard groupPermissionGuard,
            UserRepository userRepository,
            UserRoleRepository userRoleRepository,
            ModerationJobEnqueueService moderationJobEnqueueService,
            ModerationClaimRepository moderationClaimRepository,
            PriorityScoreService priorityScoreService,
            AuditService auditService,
            ProfanityMasker profanityMasker,
            CacheManager cacheManager,
            ObjectMapper objectMapper,
            Validator validator,
            PlatformTransactionManager transactionManager
    ) {
        this.postRepository = postRepository;
        this.postLikeRepository = postLikeRepository;
        this.postCacheService = postCacheService;
        this.mediaFileRepository = mediaFileRepository;
        this.groupRepository = groupRepository;
        this.groupPermissionGuard = groupPermissionGuard;
        this.userRepository = userRepository;
        this.userRoleRepository = userRoleRepository;
        this.moderationJobEnqueueService = moderationJobEnqueueService;
        this.moderationClaimRepository = moderationClaimRepository;
        this.priorityScoreService = priorityScoreService;
        this.auditService = auditService;
        this.profanityMasker = profanityMasker;
        this.cacheManager = cacheManager;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
    }

    // =========================================================================
    // Read Flows & View Count
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<PostResponse> getFeed(
            AuthenticatedUser viewer,
            String tab,
            String q,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        String normalizedTab = (tab == null || tab.isBlank()) ? "all" : tab.trim().toLowerCase(Locale.ROOT);
        if (!"all".equals(normalizedTab) && !"friends".equals(normalizedTab)) {
            throw new BadRequestException("Tham số tab không hợp lệ (chỉ chấp nhận all hoặc friends)");
        }

        String trimmedQuery = (q == null || q.isBlank()) ? null : q.trim();
        String likePattern = trimmedQuery != null ? "%" + escapeLikePattern(trimmedQuery) + "%" : null;
        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);

        // Tuyệt đối không cache bài nhóm PRIVATE vào cache Feed công khai (RULE-P01 / RULE-S02)
        if (viewer == null) {
            if ("friends".equals(normalizedTab)) {
                return emptyPage(safePage, safeSize);
            }
            Page<PostSummaryProjection> guestPage = likePattern == null
                    ? postRepository.findGuestFeed(pageable)
                    : postRepository.findGuestFeedByQuery(likePattern, pageable);
            return toPageResponse(guestPage, null);
        }

        UUID viewerId = viewer.userId();
        Set<UUID> blockedIds = postCacheService.getBlockedUserIds(viewerId);

        Page<PostSummaryProjection> rawPage;
        if ("friends".equals(normalizedTab)) {
            Set<UUID> friendIds = postCacheService.getFriendIds(viewerId);
            Set<UUID> allowedAuthors = friendIds.stream()
                    .filter(id -> !blockedIds.contains(id))
                    .collect(Collectors.toSet());
            if (allowedAuthors.isEmpty()) {
                return emptyPage(safePage, safeSize);
            }
            rawPage = likePattern == null
                    ? postRepository.findUserFeedByAuthors(viewerId, allowedAuthors, pageable)
                    : postRepository.findUserFeedByAuthorsAndQuery(viewerId, allowedAuthors, likePattern, pageable);
        } else {
            rawPage = likePattern == null
                    ? postRepository.findUserFeedAll(viewerId, pageable)
                    : postRepository.findUserFeedAllByQuery(viewerId, likePattern, pageable);
        }

        return toPageResponse(rawPage, viewer);
    }

    @Transactional(readOnly = true)
    public PostResponse getPostById(UUID postId, AuthenticatedUser viewer) {
        // PostCacheService chỉ cache bài công khai (ngoài nhóm hoặc nhóm PUBLIC ACTIVE); bài nhóm PRIVATE không bao giờ vào cache (RULE-P01)
        PublicPostSnapshot snapshot = postCacheService.getPostSnapshot(postId);
        verifyReadablePost(snapshot, viewer);
        return assembleFromSnapshot(snapshot, viewer);
    }

    @Transactional(readOnly = true)
    public PageResponse<PostResponse> getUserPosts(
            String username,
            AuthenticatedUser viewer,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        if (username == null || username.isBlank()) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        UserEntity target = userRepository.findByUsernameIgnoreCase(username.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
        if (!UserStatus.ACTIVE.name().equals(target.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }
        List<String> roles = userRoleRepository.findRoleCodesByUserId(target.getId());
        if (roles.size() != 1 || !Role.USER.name().equals(roles.getFirst())) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        UUID viewerId = viewer != null ? viewer.userId() : null;
        boolean isSelf = viewerId != null && viewerId.equals(target.getId());
        if (viewerId != null && !isSelf && isBlockedTwoWay(viewerId, target.getId())) {
            // Bảo vệ quyền riêng tư 2 chiều BLOCKED đồng nhất với GET /users/{username} (docs/04)
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<PostSummaryProjection> rawPage;
        if (isSelf) {
            rawPage = postRepository.findSelfProfilePosts(target.getId(), pageable);
        } else if (viewerId == null) {
            rawPage = postRepository.findGuestProfilePosts(target.getId(), pageable);
        } else {
            rawPage = postRepository.findUserProfilePosts(target.getId(), viewerId, pageable);
        }

        return toPageResponse(rawPage, viewer);
    }

    // Tái sử dụng toàn bộ bộ dựng PostResponse (chống N+1, ProfanityMasker, rawBody, sharedPost, media) cho bảng tin Nhóm cộng đồng (P2-14)
    // Bảo vệ chiều sâu (defense-in-depth): luôn tự kiểm tra nhóm ACTIVE và quyền GROUP_POST:READ khi PRIVATE ngay tại đây (RULE-S01/S02)
    @Transactional(readOnly = true)
    public PageResponse<PostResponse> getPostsForActiveGroup(
            UUID groupId,
            AuthenticatedUser viewer,
            String q,
            int page,
            int size
    ) {
        if (groupId == null) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng");
        }
        GroupEntity group = groupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Ẩn toàn bộ bài viết/ảnh của nhóm bị SUSPENDED hoặc ARCHIVED đối với Guest & User (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng");
        }

        // Nhóm PRIVATE: tuyệt đối không lộ bài viết cho Guest hoặc người không có quyền GROUP_POST:READ (RULE-S01/S02)
        if (GroupPrivacy.PRIVATE.name().equals(group.getPrivacy())) {
            if (viewer == null) {
                throw new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm riêng tư để xem bài viết");
            }
            groupPermissionGuard.requireCanReadGroupPosts(groupId, viewer.userId());
        }

        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        String trimmedQuery = (q == null || q.isBlank()) ? null : q.trim();
        String likePattern = trimmedQuery != null ? "%" + escapeLikePattern(trimmedQuery) + "%" : null;
        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);

        Page<PostSummaryProjection> rawPage;
        if (viewer == null) {
            rawPage = likePattern == null
                    ? postRepository.findGuestGroupPosts(groupId, pageable)
                    : postRepository.findGuestGroupPostsByQuery(groupId, likePattern, pageable);
        } else {
            rawPage = likePattern == null
                    ? postRepository.findUserGroupPosts(groupId, viewer.userId(), pageable)
                    : postRepository.findUserGroupPostsByQuery(groupId, viewer.userId(), likePattern, pageable);
        }

        return toPageResponse(rawPage, viewer);
    }

    @Transactional
    public PostViewResponse recordPostView(UUID postId, AuthenticatedUser viewer, String clientIp) {
        PublicPostSnapshot snapshot = postCacheService.getPostSnapshot(postId);
        verifyReadablePost(snapshot, viewer);

        // Chỉ tăng lượt xem cho bài PUBLISHED / PUBLISHED_FLAGGED (tác giả xem bài HELD_FOR_REVIEW/HIDDEN không tăng view)
        if (!isPubliclyVisibleStatus(snapshot.visibilityStatus())) {
            return new PostViewResponse(postId, snapshot.viewCount());
        }

        String dedupKey = viewer != null
                ? "u:" + viewer.userId() + ":" + postId
                : "ip:" + normalizeClientIp(clientIp) + ":" + postId;

        if (!tryClaimViewDedupSlot(dedupKey)) {
            return new PostViewResponse(postId, snapshot.viewCount());
        }

        postRepository.incrementViewCount(postId);
        // Cập nhật lại priority_score cho bài viết (và bình luận con nếu đang trong hàng chờ) và tái sử dụng view_count mới nhất (P3-05)
        long updatedViewCount = priorityScoreService.recalculateForPostId(postId)
                .orElse(snapshot.viewCount() + 1);
        evictPostDetailsAfterCommit(postId);
        return new PostViewResponse(postId, updatedViewCount);
    }

    // =========================================================================
    // Write Flows
    // =========================================================================

    public CreatePostResult createPost(
            AuthenticatedUser currentUser,
            String rawIdempotencyKey,
            JsonNode rawPayload
    ) {
        if (rawPayload == null || !rawPayload.isObject()) {
            throw new BadRequestException("Dữ liệu tạo bài viết phải là JSON object hợp lệ");
        }

        String createKey = parseAndValidateIdempotencyKey(rawIdempotencyKey);
        // Băm trực tiếp trên rawPayload JSON chuẩn hóa để khớp 100% với RateLimitFilter (RULE-S06)
        String requestHash = HashUtils.canonicalJsonSha256(rawPayload, objectMapper);
        CreatePostRequest request = parseAndValidateCreateRequest(rawPayload);

        try {
            return transactionTemplate.execute(
                    status -> createPostInTransaction(currentUser, createKey, requestHash, request)
            );
        } catch (DataIntegrityViolationException ex) {
            // Xử lý an toàn race condition khi 2 request cùng Idempotency-Key đến đồng thời
            if (createKey != null) {
                CreatePostResult replay = readOnlyTransactionTemplate.execute(
                        status -> resolveIdempotencyReplayOrConflict(currentUser, createKey, requestHash)
                );
                if (replay != null) {
                    return replay;
                }
            }
            throw ex;
        }
    }

    @Transactional
    public PostResponse updatePost(
            AuthenticatedUser currentUser,
            UUID postId,
            UpdatePostRequest request
    ) {
        // Khóa PESSIMISTIC_WRITE chống race condition giữa 2 request PATCH đồng thời hoặc với ModerationWorker (RULE-A03)
        PostEntity post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));

        if (!post.getAuthorId().equals(currentUser.userId())) {
            throw new ForbiddenException("Bạn chỉ có thể chỉnh sửa bài viết của chính mình");
        }

        // Cấm sửa bài đang HELD_FOR_REVIEW / HIDDEN / DELETED_BY_AUTHOR để không vượt khung mờ cứng (RULE-A02)
        if (!isPubliclyVisibleStatus(post.getVisibilityStatus())) {
            throw new ConflictException(
                    "CONFLICT",
                    "Không thể chỉnh sửa bài viết ở trạng thái hiện tại (" + post.getVisibilityStatus() + ")"
            );
        }

        if (post.getGroupId() != null) {
            GroupEntity group = groupRepository.findById(post.getGroupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể chỉnh sửa bài viết");
            }
            groupPermissionGuard.requireCanCreateGroupPost(post.getGroupId(), currentUser.userId());
        }

        String normalizedBody = normalizeOriginalBody(request != null ? request.body() : null);
        if (normalizedBody == null
                && post.getSharedPostId() == null
                && !mediaFileRepository.existsByPostId(postId)) {
            throw new BadRequestException("Bài viết phải có nội dung văn bản, hình ảnh hoặc bài viết chia sẻ");
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String currentVisibility = post.getVisibilityStatus();
        int nextRevision = post.getContentRevision() + 1;

        // Luôn lưu nguyên văn bản gốc chưa che *** vào PostgreSQL (RULE-A06)
        post.setBody(normalizedBody);
        post.setContentRevision(nextRevision);
        post.setUpdatedAt(now);
        postRepository.saveAndFlush(post);

        // Giữ nguyên PUBLISHED hoặc PUBLISHED_FLAGGED, supersede job cũ (QUEUED/RETRY_WAIT) và tạo job mới (RULE-A02 / RULE-A03)
        moderationJobEnqueueService.enqueueForPost(post, now);

        auditService.record(
                EntityType.POST.name(),
                post.getId(),
                nextRevision,
                post.getDecisionVersion(),
                currentUser.userId(),
                currentUser.roleCode(),
                "POST_UPDATED",
                "Tác giả chỉnh sửa nội dung bài viết",
                currentVisibility,
                currentVisibility,
                post.getPolicyVersion(),
                buildPostAuditDetails(post.getGroupId(), post.getSharedPostId())
        );

        evictPostDetailsAfterCommit(post.getId());
        return loadAndAssembleSinglePost(post.getId(), currentUser);
    }

    @Transactional
    public void deletePost(AuthenticatedUser currentUser, UUID postId) {
        // Khóa PESSIMISTIC_WRITE đồng bộ thứ tự khóa với PATCH và ModerationWorker, tránh lost update (RULE-A03)
        PostEntity post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));

        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(post.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bài viết");
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String beforeVisibility = post.getVisibilityStatus();

        if (post.getAuthorId().equals(currentUser.userId())) {
            // Cấm tác giả tự xóa bài đang HELD_FOR_REVIEW hoặc HIDDEN để tránh kẹt claim/né strike (docs/04)
            if (VisibilityStatus.HELD_FOR_REVIEW.name().equals(beforeVisibility)
                    || VisibilityStatus.HIDDEN.name().equals(beforeVisibility)) {
                throw new ForbiddenException("Không thể xóa bài viết đang được kiểm duyệt hoặc đã bị ẩn");
            }
            if (post.getGroupId() != null) {
                GroupEntity group = groupRepository.findById(post.getGroupId())
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
                if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                    throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể thao tác bài viết");
                }
            }

            boolean hasOpenReview = ReviewStatus.QUEUED.name().equals(post.getReviewStatus())
                    || ReviewStatus.UNDER_REVIEW.name().equals(post.getReviewStatus());
            if (hasOpenReview) {
                post.setReviewStatus(ReviewStatus.RESOLVED.name());
            }
            post.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
            post.setDecisionVersion(post.getDecisionVersion() + 1);
            post.setUpdatedAt(now);
            postRepository.save(post);

            if (hasOpenReview) {
                moderationClaimRepository.deleteByEntityTypeAndEntityId(EntityType.POST.name(), post.getId());
            }

            // Dọn các job QUEUED/RETRY_WAIT để Worker không tốn lượt gọi AI cho bài đã xóa mềm (giữ nguyên PROCESSING - RULE-A03)
            moderationJobEnqueueService.supersedePendingJobsForRemovedContent(
                    EntityType.POST,
                    post.getId(),
                    post.getContentRevision(),
                    now
            );

            auditService.record(
                    EntityType.POST.name(),
                    post.getId(),
                    post.getContentRevision(),
                    post.getDecisionVersion(),
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "POST_DELETED_BY_AUTHOR",
                    "Tác giả xóa mềm bài viết",
                    beforeVisibility,
                    VisibilityStatus.DELETED_BY_AUTHOR.name(),
                    post.getPolicyVersion(),
                    buildPostAuditDetails(post.getGroupId(), post.getSharedPostId())
            );

            evictPostDetailsAfterCommit(post.getId());
            if (post.getSharedPostId() != null) {
                evictPostDetailsAfterCommit(post.getSharedPostId());
            }
            return;
        }

        // Chủ nhóm có quyền GROUP_POST:DELETE_ANY (qua ma trận group_role_permissions, không hard-code OWNER - RULE-S01)
        if (post.getGroupId() != null) {
            GroupEntity group = groupRepository.findById(post.getGroupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động");
            }
            if (groupPermissionGuard.canDeleteAnyGroupPost(post.getGroupId(), currentUser.userId())) {
                if (VisibilityStatus.HIDDEN.name().equals(beforeVisibility)) {
                    throw new ConflictException("CONFLICT", "Bài viết đã ở trạng thái ẩn");
                }

                if (!ReviewStatus.NOT_REQUIRED.name().equals(post.getReviewStatus())) {
                    post.setReviewStatus(ReviewStatus.RESOLVED.name());
                }
                post.setVisibilityStatus(VisibilityStatus.HIDDEN.name());
                post.setDecisionVersion(post.getDecisionVersion() + 1);
                post.setUpdatedAt(now);
                postRepository.save(post);

                // Nhả moderation_claims đang mở (nếu có) để tránh kẹt hàng chờ Moderator
                moderationClaimRepository.deleteByEntityTypeAndEntityId(EntityType.POST.name(), post.getId());

                // Dọn các job QUEUED/RETRY_WAIT để Worker không tốn lượt gọi AI cho bài đã bị ẩn (giữ nguyên PROCESSING - RULE-A03)
                moderationJobEnqueueService.supersedePendingJobsForRemovedContent(
                        EntityType.POST,
                        post.getId(),
                        post.getContentRevision(),
                        now
                );

                auditService.record(
                        EntityType.POST.name(),
                        post.getId(),
                        post.getContentRevision(),
                        post.getDecisionVersion(),
                        currentUser.userId(),
                        currentUser.roleCode(),
                        "GROUP_OWNER_POST_HIDDEN",
                        "Chủ nhóm ẩn bài viết vi phạm nội quy nhóm",
                        beforeVisibility,
                        VisibilityStatus.HIDDEN.name(),
                        post.getPolicyVersion(),
                        buildPostAuditDetails(post.getGroupId(), post.getSharedPostId())
                );

                evictPostDetailsAfterCommit(post.getId());
                if (post.getSharedPostId() != null) {
                    evictPostDetailsAfterCommit(post.getSharedPostId());
                }
                return;
            }
        }

        throw new ForbiddenException("Bạn không có quyền xóa bài viết này");
    }

    @Transactional
    public PostLikeResponse likePost(AuthenticatedUser currentUser, UUID postId) {
        PostEntity post = loadInteractablePostOrThrow(currentUser, postId);
        postLikeRepository.insertIfNotExists(post.getId(), currentUser.userId(), OffsetDateTime.now(ZoneOffset.UTC));
        evictPostDetailsAfterCommit(post.getId());
        long likeCount = postLikeRepository.countByIdPostId(post.getId());
        return new PostLikeResponse(post.getId(), likeCount, true);
    }

    @Transactional
    public PostLikeResponse unlikePost(AuthenticatedUser currentUser, UUID postId) {
        PostEntity post = loadInteractablePostOrThrow(currentUser, postId);
        postLikeRepository.deleteByPostIdAndUserId(post.getId(), currentUser.userId());
        evictPostDetailsAfterCommit(post.getId());
        long likeCount = postLikeRepository.countByIdPostId(post.getId());
        return new PostLikeResponse(post.getId(), likeCount, false);
    }

    // =========================================================================
    // Internal transactional & RBAC validation helpers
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
                // Nhóm bị SUSPENDED / ARCHIVED ẩn toàn bộ bài viết ở tầng truy vấn với Guest/User (RULE-S02)
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
            if (GroupPrivacy.PRIVATE.name().equals(snapshot.groupPrivacy())) {
                if (viewerId == null) {
                    throw new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm riêng tư để xem bài viết này");
                }
                groupPermissionGuard.requireCanReadGroupPosts(snapshot.groupId(), viewerId);
            }
        }
    }

    private CreatePostResult createPostInTransaction(
            AuthenticatedUser currentUser,
            String createKey,
            String requestHash,
            CreatePostRequest request
    ) {
        if (createKey != null) {
            CreatePostResult replay = resolveIdempotencyReplayOrConflict(currentUser, createKey, requestHash);
            if (replay != null) {
                return replay;
            }
        }

        UUID currentUserId = currentUser.userId();
        String originalBody = normalizeOriginalBody(request.body());
        List<UUID> mediaIds = request.mediaIds() == null ? List.of() : request.mediaIds();

        // 1. Kiểm tra nhóm cộng đồng (nếu đăng trong nhóm): nhóm phải ACTIVE và người gọi có quyền GROUP_POST:CREATE
        if (request.groupId() != null) {
            GroupEntity group = groupRepository.findById(request.groupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể đăng bài");
            }
            groupPermissionGuard.requireCanCreateGroupPost(group.getId(), currentUserId);
        }

        // 2. Kiểm tra bài viết gốc (nếu là bài chia sẻ) & cấm chia sẻ bài nhóm PRIVATE ra ngoài (RULE-S02)
        if (request.sharedPostId() != null) {
            validateSharedPost(currentUserId, request.sharedPostId());
        }

        // 3. Kiểm tra quyền sở hữu & ràng buộc single-use của danh sách ảnh đính kèm (RULE-S05)
        List<MediaFileEntity> mediaToAttach = validateAndLoadAttachableMedia(currentUserId, mediaIds);

        // 4. 100% Publish-First: lưu PostEntity (PUBLISHED) + gắn media + tạo ModerationJob (QUEUED) + AuditLog cùng 1 TX (RULE-A02)
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        PostEntity post = new PostEntity(
                UUID.randomUUID(),
                currentUserId,
                request.sharedPostId(),
                request.groupId(),
                originalBody,
                createKey,
                requestHash,
                now
        );
        postRepository.saveAndFlush(post);

        if (!mediaToAttach.isEmpty()) {
            for (MediaFileEntity media : mediaToAttach) {
                int updated = mediaFileRepository.attachToPostIfAvailable(media.getId(), currentUserId, post.getId());
                if (updated != 1) {
                    throw new ConflictException("CONFLICT", "Tệp ảnh đã được đính kèm vào một nội dung khác");
                }
            }
        }

        moderationJobEnqueueService.enqueueForPost(post, now);

        auditService.record(
                EntityType.POST.name(),
                post.getId(),
                post.getContentRevision(),
                post.getDecisionVersion(),
                currentUserId,
                currentUser.roleCode(),
                "POST_CREATED",
                "Người dùng tạo bài viết mới",
                null,
                VisibilityStatus.PUBLISHED.name(),
                post.getPolicyVersion(),
                buildPostAuditDetails(post.getGroupId(), post.getSharedPostId())
        );

        if (request.sharedPostId() != null) {
            evictPostDetailsAfterCommit(request.sharedPostId());
        }

        PostResponse response = loadAndAssembleSinglePost(post.getId(), currentUser);
        return new CreatePostResult(response, false);
    }

    private CreatePostResult resolveIdempotencyReplayOrConflict(
            AuthenticatedUser currentUser,
            String createKey,
            String requestHash
    ) {
        Optional<PostEntity> existingOpt = postRepository.findByAuthorIdAndCreateKey(currentUser.userId(), createKey);
        if (existingOpt.isEmpty()) {
            return null;
        }
        PostEntity existing = existingOpt.get();
        if (existing.getRequestHash() != null
                && requestHash != null
                && existing.getRequestHash().equalsIgnoreCase(requestHash)) {
            return new CreatePostResult(loadAndAssembleSinglePost(existing.getId(), currentUser), true);
        }
        throw new ConflictException(
                "IDEMPOTENCY_CONFLICT",
                "Idempotency-Key đã được sử dụng cho một yêu cầu có nội dung khác"
        );
    }

    private void validateSharedPost(UUID sharerId, UUID sharedPostId) {
        PostEntity original = postRepository.findById(sharedPostId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ"));

        boolean isAuthor = sharerId.equals(original.getAuthorId());
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(original.getVisibilityStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ");
        }
        if (!isPubliclyVisibleStatus(original.getVisibilityStatus())) {
            // Không rò rỉ sự tồn tại của bài HELD_FOR_REVIEW/HIDDEN/PENDING_MODERATION cho người khác (RULE-S02)
            if (isAuthor) {
                throw new ForbiddenException("Bài viết gốc hiện không khả dụng để chia sẻ");
            }
            throw new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ");
        }

        if (!isAuthor) {
            UserEntity originalAuthor = userRepository.findById(original.getAuthorId()).orElse(null);
            if (originalAuthor == null || !UserStatus.ACTIVE.name().equals(originalAuthor.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ");
            }
            if (isBlockedTwoWay(sharerId, original.getAuthorId())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ");
            }
        }

        if (original.getGroupId() != null) {
            GroupEntity origGroup = groupRepository.findById(original.getGroupId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ"));
            if (!GroupStatus.ACTIVE.name().equals(origGroup.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết gốc để chia sẻ");
            }
            // Tuyệt đối cấm chia sẻ bài viết từ nhóm cộng đồng kín PRIVATE ra ngoài (RULE-S02)
            if (GroupPrivacy.PRIVATE.name().equals(origGroup.getPrivacy())) {
                throw new ForbiddenException("Không được phép chia sẻ bài viết từ nhóm riêng tư ra ngoài");
            }
        }
    }

    private List<MediaFileEntity> validateAndLoadAttachableMedia(UUID currentUserId, List<UUID> mediaIds) {
        if (mediaIds.isEmpty()) {
            return List.of();
        }
        if (mediaIds.size() > MAX_MEDIA_PER_POST) {
            throw new BadRequestException("Mỗi bài viết chỉ được đính kèm tối đa 4 ảnh");
        }

        Set<UUID> uniqueIds = new HashSet<>();
        for (UUID id : mediaIds) {
            if (id == null) {
                throw new BadRequestException("Danh sách mediaIds chứa giá trị không hợp lệ");
            }
            if (!uniqueIds.add(id)) {
                throw new BadRequestException("Danh sách mediaIds không được chứa phần tử trùng lặp");
            }
        }

        // Khóa hàng theo thứ tự UUID cố định để chống deadlock & TOCTOU single-use media (RULE-S05)
        List<MediaFileEntity> loaded = mediaFileRepository.findAllByIdInOrderByIdForUpdate(mediaIds);
        Map<UUID, MediaFileEntity> byId = new HashMap<>(loaded.size());
        for (MediaFileEntity media : loaded) {
            byId.put(media.getId(), media);
        }

        List<MediaFileEntity> ordered = new ArrayList<>(mediaIds.size());
        for (UUID mediaId : mediaIds) {
            MediaFileEntity media = byId.get(mediaId);
            if (media == null) {
                throw new ResourceNotFoundException("Không tìm thấy tệp ảnh đính kèm: " + mediaId);
            }
            if (!currentUserId.equals(media.getUploaderId())) {
                throw new ForbiddenException("Bạn không có quyền sử dụng tệp ảnh của người dùng khác");
            }
            if (media.getPostId() != null) {
                throw new ConflictException("CONFLICT", "Tệp ảnh đã được đính kèm vào một bài viết khác");
            }
            ordered.add(media);
        }

        List<UUID> attachedToMessages = mediaFileRepository.findMediaIdsAttachedToDirectMessages(mediaIds);
        if (!attachedToMessages.isEmpty()) {
            throw new ConflictException("CONFLICT", "Tệp ảnh đã được đính kèm vào một tin nhắn khác");
        }

        return ordered;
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
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));
            if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
                throw new ResourceNotFoundException("Không tìm thấy bài viết");
            }
            if (GroupPrivacy.PRIVATE.name().equals(group.getPrivacy())) {
                groupPermissionGuard.requireCanReadGroupPosts(group.getId(), currentUser.userId());
            }
        }

        return post;
    }

    private CreatePostRequest parseAndValidateCreateRequest(JsonNode rawPayload) {
        CreatePostRequest request;
        try {
            request = objectMapper.treeToValue(rawPayload, CreatePostRequest.class);
        } catch (JsonProcessingException ex) {
            throw new BadRequestException("Dữ liệu tạo bài viết không hợp lệ");
        }
        if (request == null) {
            throw new BadRequestException("Dữ liệu tạo bài viết không hợp lệ");
        }

        Set<ConstraintViolation<CreatePostRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            ConstraintViolation<CreatePostRequest> first = violations.iterator().next();
            throw new BadRequestException(first.getPropertyPath() + ": " + first.getMessage());
        }

        String normalizedBody = normalizeOriginalBody(request.body());
        boolean hasMedia = request.mediaIds() != null && !request.mediaIds().isEmpty();
        if (normalizedBody == null && !hasMedia && request.sharedPostId() == null) {
            throw new BadRequestException("Bài viết phải có ít nhất nội dung văn bản, hình ảnh hoặc bài viết chia sẻ");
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

    private String normalizeOriginalBody(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        return body;
    }

    // =========================================================================
    // DTO assembly, cache helpers & anti-N+1 batch loaders
    // =========================================================================

    private PostResponse assembleFromSnapshot(PublicPostSnapshot snapshot, AuthenticatedUser viewer) {
        UUID viewerId = viewer != null ? viewer.userId() : null;
        boolean isAuthor = viewerId != null && viewerId.equals(snapshot.authorId());
        boolean canEdit = isAuthor && isPubliclyVisibleStatus(snapshot.visibilityStatus());
        boolean canAppeal = isAuthor
                && (VisibilityStatus.HELD_FOR_REVIEW.name().equals(snapshot.visibilityStatus())
                        || VisibilityStatus.HIDDEN.name().equals(snapshot.visibilityStatus()));

        boolean likedByMe = viewerId != null && postLikeRepository.existsByIdPostIdAndIdUserId(snapshot.id(), viewerId);

        SharedPostDto sharedPostDto = null;
        if (snapshot.sharedPostId() != null) {
            Set<UUID> blockedIds = viewerId != null ? postCacheService.getBlockedUserIds(viewerId) : Set.of();
            List<PostSummaryProjection> origList = postRepository.findProjectionsByIdIn(List.of(snapshot.sharedPostId()));
            PostSummaryProjection orig = origList.isEmpty() ? null : origList.getFirst();
            if (orig != null && canViewSharedPost(orig, viewerId, blockedIds)) {
                Map<UUID, List<PostMediaDto>> origMedia = loadMediaByPostIds(List.of(orig.getId()));
                sharedPostDto = toVisibleSharedPostDto(orig, origMedia.getOrDefault(orig.getId(), List.of()));
            } else {
                sharedPostDto = SharedPostDto.unavailable(snapshot.sharedPostId());
            }
        }

        UserSummaryDto author = new UserSummaryDto(
                snapshot.authorId(),
                snapshot.authorUsername(),
                snapshot.authorDisplayName(),
                snapshot.authorAvatarUrl()
        );
        PostGroupSummaryDto group = snapshot.groupId() != null
                ? new PostGroupSummaryDto(snapshot.groupId(), snapshot.groupName(), snapshot.groupPrivacy())
                : null;

        // Che từ chửi tục nặng chỉ ở tầng DTO cho USER/GUEST; giữ nguyên rawBody khi canEdit == true (RULE-A06)
        String maskedBody = profanityMasker.mask(snapshot.rawBody());
        String rawBody = canEdit ? snapshot.rawBody() : null;

        return new PostResponse(
                snapshot.id(),
                author,
                maskedBody,
                rawBody,
                group,
                sharedPostDto,
                snapshot.media(),
                snapshot.contentRevision(),
                snapshot.decisionVersion(),
                snapshot.visibilityStatus(),
                snapshot.reviewStatus(),
                snapshot.riskTier(),
                snapshot.viewCount(),
                snapshot.likeCount(),
                snapshot.commentCount(),
                snapshot.shareCount(),
                likedByMe,
                canEdit,
                canAppeal,
                snapshot.createdAt(),
                snapshot.updatedAt()
        );
    }

    private PageResponse<PostResponse> toPageResponse(Page<PostSummaryProjection> rawPage, AuthenticatedUser viewer) {
        List<PostResponse> items = assemblePostResponses(rawPage.getContent(), viewer);
        return new PageResponse<>(
                items,
                rawPage.getNumber() + 1,
                rawPage.getSize(),
                rawPage.getTotalElements(),
                rawPage.getTotalPages(),
                rawPage.hasNext()
        );
    }

    private PageResponse<PostResponse> emptyPage(int page, int size) {
        return new PageResponse<>(List.of(), page, size, 0L, 0, false);
    }

    private PostResponse loadAndAssembleSinglePost(UUID postId, AuthenticatedUser viewer) {
        PostSummaryProjection projection = postRepository.findProjectionById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bài viết"));
        return assemblePostResponses(List.of(projection), viewer).getFirst();
    }

    private List<PostResponse> assemblePostResponses(List<PostSummaryProjection> rows, AuthenticatedUser viewer) {
        if (rows.isEmpty()) {
            return List.of();
        }

        UUID viewerId = viewer != null ? viewer.userId() : null;
        Set<UUID> blockedIds = viewerId != null ? postCacheService.getBlockedUserIds(viewerId) : Set.of();

        List<UUID> postIds = new ArrayList<>(rows.size());
        Set<UUID> sharedPostIds = new HashSet<>();
        for (PostSummaryProjection row : rows) {
            postIds.add(row.getId());
            if (row.getSharedPostId() != null) {
                sharedPostIds.add(row.getSharedPostId());
            }
        }

        // Batch-load bài gốc được chia sẻ (1 query cho cả trang) và kiểm tra quyền nhóm PRIVATE 1 lần (chống N+1 - RULE-P01)
        Map<UUID, PostSummaryProjection> sharedPostMap = new HashMap<>();
        Set<UUID> viewableSharedPostIds = new HashSet<>();
        Set<UUID> mediaQueryPostIds = new HashSet<>(postIds);
        if (!sharedPostIds.isEmpty()) {
            List<PostSummaryProjection> sharedProjections = postRepository.findProjectionsByIdIn(sharedPostIds);
            Set<UUID> privateSharedGroupIds = new HashSet<>();
            for (PostSummaryProjection shared : sharedProjections) {
                sharedPostMap.put(shared.getId(), shared);
                if (shared.getGroupId() != null
                        && GroupStatus.ACTIVE.name().equals(shared.getGroupStatus())
                        && GroupPrivacy.PRIVATE.name().equals(shared.getGroupPrivacy())) {
                    privateSharedGroupIds.add(shared.getGroupId());
                }
            }

            Set<UUID> readablePrivateGroupIds = (viewerId != null && !privateSharedGroupIds.isEmpty())
                    ? groupPermissionGuard.findGroupIdsWithApprovedPermission(
                            privateSharedGroupIds,
                            viewerId,
                            GroupPermissionGuard.FUNC_GROUP_POST,
                            GroupPermissionGuard.CMD_READ
                    )
                    : Set.of();

            for (PostSummaryProjection shared : sharedProjections) {
                if (canViewSharedPost(shared, viewerId, blockedIds, readablePrivateGroupIds)) {
                    viewableSharedPostIds.add(shared.getId());
                    mediaQueryPostIds.add(shared.getId());
                }
            }
        }

        // Batch-load ảnh đính kèm, likeCount, likedByMe, commentCount, shareCount (O(1) số truy vấn - RULE-P01)
        Map<UUID, List<PostMediaDto>> mediaByPostId = loadMediaByPostIds(mediaQueryPostIds);
        Map<UUID, Long> likeCountByPostId = toLikeCountMap(postLikeRepository.countByPostIds(postIds));
        Set<UUID> likedPostIds = viewerId != null
                ? new HashSet<>(postLikeRepository.findLikedPostIdsByUser(viewerId, postIds))
                : Set.of();
        Map<UUID, Long> commentCountByPostId = toEntityCountMap(postRepository.countVisibleCommentsByPostIds(postIds));
        Map<UUID, Long> shareCountByPostId = toEntityCountMap(postRepository.countVisibleSharesByPostIds(postIds));

        List<PostResponse> result = new ArrayList<>(rows.size());
        for (PostSummaryProjection row : rows) {
            boolean isAuthor = viewerId != null && viewerId.equals(row.getAuthorId());
            boolean canEdit = isAuthor && isPubliclyVisibleStatus(row.getVisibilityStatus());
            boolean canAppeal = isAuthor
                    && (VisibilityStatus.HELD_FOR_REVIEW.name().equals(row.getVisibilityStatus())
                            || VisibilityStatus.HIDDEN.name().equals(row.getVisibilityStatus()));

            UserSummaryDto author = new UserSummaryDto(
                    row.getAuthorId(),
                    row.getAuthorUsername(),
                    row.getAuthorDisplayName(),
                    row.getAuthorAvatarUrl()
            );
            PostGroupSummaryDto group = row.getGroupId() != null
                    ? new PostGroupSummaryDto(row.getGroupId(), row.getGroupName(), row.getGroupPrivacy())
                    : null;

            SharedPostDto sharedPostDto = null;
            if (row.getSharedPostId() != null) {
                PostSummaryProjection orig = sharedPostMap.get(row.getSharedPostId());
                if (orig != null && viewableSharedPostIds.contains(orig.getId())) {
                    sharedPostDto = toVisibleSharedPostDto(orig, mediaByPostId.getOrDefault(orig.getId(), List.of()));
                } else {
                    sharedPostDto = SharedPostDto.unavailable(row.getSharedPostId());
                }
            }

            // Che từ chửi tục nặng chỉ ở tầng DTO cho USER/GUEST; giữ nguyên rawBody khi canEdit == true (RULE-A06)
            String maskedBody = profanityMasker.mask(row.getBody());
            String rawBody = canEdit ? row.getBody() : null;

            result.add(new PostResponse(
                    row.getId(),
                    author,
                    maskedBody,
                    rawBody,
                    group,
                    sharedPostDto,
                    mediaByPostId.getOrDefault(row.getId(), List.of()),
                    row.getContentRevision(),
                    row.getDecisionVersion(),
                    row.getVisibilityStatus(),
                    row.getReviewStatus(),
                    row.getRiskTier(),
                    row.getViewCount(),
                    likeCountByPostId.getOrDefault(row.getId(), 0L),
                    commentCountByPostId.getOrDefault(row.getId(), 0L),
                    shareCountByPostId.getOrDefault(row.getId(), 0L),
                    likedPostIds.contains(row.getId()),
                    canEdit,
                    canAppeal,
                    toUtcOffsetDateTime(row.getCreatedAt()),
                    toUtcOffsetDateTime(row.getUpdatedAt())
            ));
        }

        return result;
    }

    private SharedPostDto toVisibleSharedPostDto(PostSummaryProjection orig, List<PostMediaDto> media) {
        UserSummaryDto origAuthor = new UserSummaryDto(
                orig.getAuthorId(),
                orig.getAuthorUsername(),
                orig.getAuthorDisplayName(),
                orig.getAuthorAvatarUrl()
        );
        PostGroupSummaryDto origGroup = orig.getGroupId() != null
                ? new PostGroupSummaryDto(orig.getGroupId(), orig.getGroupName(), orig.getGroupPrivacy())
                : null;
        return new SharedPostDto(
                orig.getId(),
                true,
                origAuthor,
                profanityMasker.mask(orig.getBody()),
                origGroup,
                media,
                orig.getVisibilityStatus(),
                toUtcOffsetDateTime(orig.getCreatedAt())
        );
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private boolean canViewSharedPost(PostSummaryProjection shared, UUID viewerId, Set<UUID> blockedIds) {
        return canViewSharedPost(shared, viewerId, blockedIds, null);
    }

    private boolean canViewSharedPost(
            PostSummaryProjection shared,
            UUID viewerId,
            Set<UUID> blockedIds,
            Set<UUID> preloadedReadablePrivateGroupIds
    ) {
        if (!isPubliclyVisibleStatus(shared.getVisibilityStatus())) {
            return false;
        }
        if (!UserStatus.ACTIVE.name().equals(shared.getAuthorStatus())) {
            return false;
        }
        if (viewerId != null && !viewerId.equals(shared.getAuthorId()) && blockedIds.contains(shared.getAuthorId())) {
            return false;
        }
        if (shared.getGroupId() != null) {
            if (!GroupStatus.ACTIVE.name().equals(shared.getGroupStatus())) {
                return false;
            }
            if (GroupPrivacy.PRIVATE.name().equals(shared.getGroupPrivacy())) {
                if (preloadedReadablePrivateGroupIds != null) {
                    return preloadedReadablePrivateGroupIds.contains(shared.getGroupId());
                }
                return viewerId != null && groupPermissionGuard.hasApprovedPermission(
                        shared.getGroupId(),
                        viewerId,
                        GroupPermissionGuard.FUNC_GROUP_POST,
                        GroupPermissionGuard.CMD_READ
                );
            }
        }
        return true;
    }

    private Map<UUID, List<PostMediaDto>> loadMediaByPostIds(Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return Map.of();
        }
        List<MediaFileEntity> files = mediaFileRepository.findByPostIdInOrderByCreatedAtAsc(postIds);
        if (files.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<PostMediaDto>> map = new HashMap<>();
        for (MediaFileEntity file : files) {
            if (file.getPostId() == null) {
                continue;
            }
            map.computeIfAbsent(file.getPostId(), k -> new ArrayList<>())
                    .add(new PostMediaDto(
                            file.getId(),
                            file.getMediaType(),
                            file.getMimeType(),
                            "/api/v1/media/" + file.getId()
                    ));
        }
        return map;
    }

    private Map<UUID, Long> toLikeCountMap(List<PostCountProjection> rows) {
        Map<UUID, Long> map = new HashMap<>(rows.size());
        for (PostCountProjection row : rows) {
            map.put(row.getPostId(), row.getCount());
        }
        return map;
    }

    private Map<UUID, Long> toEntityCountMap(List<EntityCountProjection> rows) {
        Map<UUID, Long> map = new HashMap<>(rows.size());
        for (EntityCountProjection row : rows) {
            map.put(row.getEntityId(), row.getCount());
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private boolean tryClaimViewDedupSlot(String dedupKey) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_POST_VIEW_DEDUP);
        if (cache == null) {
            return true;
        }
        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            return ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache)
                    .asMap()
                    .putIfAbsent(dedupKey, Boolean.TRUE) == null;
        }
        return cache.putIfAbsent(dedupKey, Boolean.TRUE) == null;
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

    private String normalizeClientIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        return clientIp.trim();
    }

    private String escapeLikePattern(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    static boolean isPubliclyVisibleStatus(String visibilityStatus) {
        return VisibilityStatus.PUBLISHED.name().equals(visibilityStatus)
                || VisibilityStatus.PUBLISHED_FLAGGED.name().equals(visibilityStatus);
    }

    private Map<String, Object> buildPostAuditDetails(UUID groupId, UUID sharedPostId) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (groupId != null) {
            details.put("groupId", groupId.toString());
        }
        if (sharedPostId != null) {
            details.put("sharedPostId", sharedPostId.toString());
        }
        return details.isEmpty() ? Collections.emptyMap() : details;
    }
}
