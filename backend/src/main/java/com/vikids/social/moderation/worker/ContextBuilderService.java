package com.vikids.social.moderation.worker;

import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.chat.repository.DirectMessageRepository.DirectMessageContextProjection;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.comment.repository.CommentRepository.CommentContextProjection;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.MediaStorageService;
import com.vikids.social.moderation.ModerationDtos;
import com.vikids.social.moderation.ModerationDtos.AiContextCommentDto;
import com.vikids.social.moderation.ModerationDtos.AiContextDto;
import com.vikids.social.moderation.ModerationDtos.AiContextMessageDto;
import com.vikids.social.moderation.ModerationDtos.AiMediaItemDto;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.BuiltModerationContext;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.post.PostRepository.PostContextProjection;
import com.vikids.social.user.UserRepository;
import com.vikids.social.user.UserRepository.UserMentionProjection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Gom ngữ cảnh đầy đủ gửi sang Python AI Service (advisory-only - RULE-A01).
// Tuyệt đối KHÔNG gọi ProfanityMasker để giữ nguyên 100% văn bản gốc từ PostgreSQL (RULE-A06)
// và tuân thủ nghiêm cổng riêng tư RULE-S07 cho tin nhắn DIRECT_MESSAGE.
@Service
public class ContextBuilderService {

    private static final Logger log = LoggerFactory.getLogger(ContextBuilderService.class);

    public static final int MAX_RECENT_COMMENTS = 15;
    public static final int MAX_RECENT_MESSAGES = 10;
    public static final int MAX_MENTIONS = 20;

    // Khớp @username (3-30 ký tự, cho phép chữ, số, _, ., -); lookbehind chặn email như user1@vikids.local
    private static final Pattern MENTION_PATTERN = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])@([a-zA-Z0-9._-]{3,30})"
    );

    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final DirectMessageRepository directMessageRepository;
    private final MediaFileRepository mediaFileRepository;
    private final MediaStorageService mediaStorageService;
    private final UserRepository userRepository;

    public ContextBuilderService(
            PostRepository postRepository,
            CommentRepository commentRepository,
            DirectMessageRepository directMessageRepository,
            MediaFileRepository mediaFileRepository,
            MediaStorageService mediaStorageService,
            UserRepository userRepository
    ) {
        this.postRepository = postRepository;
        this.commentRepository = commentRepository;
        this.directMessageRepository = directMessageRepository;
        this.mediaFileRepository = mediaFileRepository;
        this.mediaStorageService = mediaStorageService;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public Optional<BuiltModerationContext> buildContext(ModerationJobEntity job) {
        if (job == null || job.getEntityId() == null || job.getEntityType() == null) {
            return Optional.empty();
        }

        final EntityType entityType;
        try {
            entityType = EntityType.valueOf(job.getEntityType());
        } catch (IllegalArgumentException ex) {
            log.warn("Bỏ qua ModerationJob {} có entity_type không hợp lệ: {}", job.getId(), job.getEntityType());
            return Optional.empty();
        }

        return switch (entityType) {
            case POST -> buildPostContext(job);
            case COMMENT -> buildCommentContext(job);
            case DIRECT_MESSAGE -> buildDirectMessageContext(job);
            default -> {
                log.warn("ModerationJob {} dùng entity_type không thuộc phạm vi AI: {}", job.getId(), entityType);
                yield Optional.empty();
            }
        };
    }

    private Optional<BuiltModerationContext> buildPostContext(ModerationJobEntity job) {
        Optional<PostEntity> optionalPost = postRepository.findById(job.getEntityId());
        if (optionalPost.isEmpty()) {
            return Optional.empty();
        }
        PostEntity post = optionalPost.get();
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(post.getVisibilityStatus())) {
            return Optional.empty();
        }

        Optional<BuiltModerationContext> stale = checkStaleState(
                job,
                post.getContentRevision(),
                post.getDecisionVersion(),
                post.getVisibilityStatus()
        );
        if (stale.isPresent()) {
            return stale;
        }

        String rawText = post.getBody() != null ? post.getBody() : "";
        List<String> mentionedUserIds = resolveMentionedUserIds(rawText);

        boolean complete = true;
        String parentId = null;
        String parentText = null;
        String contextPostId = null;
        String contextPostText = null;

        if (post.getSharedPostId() != null) {
            parentId = post.getSharedPostId().toString();
            contextPostId = post.getSharedPostId().toString();
            Optional<PostContextProjection> sharedOpt = postRepository.findContextById(post.getSharedPostId());
            if (sharedOpt.isPresent()
                    && !VisibilityStatus.DELETED_BY_AUTHOR.name().equals(sharedOpt.get().getVisibilityStatus())) {
                // Giữ nguyên body gốc của bài viết được chia sẻ (không mask - RULE-A06)
                String sharedBody = sharedOpt.get().getBody();
                parentText = sharedBody;
                contextPostText = sharedBody;
            } else {
                complete = false;
            }
        }

        List<MediaFileEntity> mediaEntities = mediaFileRepository.findByPostIdOrderByCreatedAtAsc(post.getId());
        MediaMappingResult mediaResult = mapMediaItems(mediaEntities);
        boolean hasMedia = !mediaEntities.isEmpty();
        boolean hasMediaResolutionError = !mediaResult.allResolved();
        if (hasMediaResolutionError) {
            complete = false;
        }

        AiContextDto context = new AiContextDto(
                contextPostId,
                contextPostText,
                List.of(),
                null,
                List.of(),
                complete
        );

        AiModerationPayload payload = new AiModerationPayload(
                ModerationDtos.AI_SCHEMA_VERSION,
                resolveRequestId(job),
                EntityType.POST.name(),
                post.getId().toString(),
                post.getContentRevision(),
                rawText,
                post.getAuthorId().toString(),
                parentId,
                parentText,
                mentionedUserIds,
                formatIsoUtc(post.getCreatedAt()),
                context,
                mediaResult.items()
        );

        return Optional.of(new BuiltModerationContext(
                payload,
                hasMedia,
                hasMediaResolutionError,
                false,
                false,
                null,
                post.getContentRevision(),
                post.getDecisionVersion(),
                post.getVisibilityStatus(),
                false
        ));
    }

    private Optional<BuiltModerationContext> buildCommentContext(ModerationJobEntity job) {
        Optional<CommentEntity> optionalComment = commentRepository.findById(job.getEntityId());
        if (optionalComment.isEmpty()) {
            return Optional.empty();
        }
        CommentEntity comment = optionalComment.get();
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(comment.getVisibilityStatus())) {
            return Optional.empty();
        }

        Optional<BuiltModerationContext> stale = checkStaleState(
                job,
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                comment.getVisibilityStatus()
        );
        if (stale.isPresent()) {
            return stale;
        }

        String rawText = comment.getBody() != null ? comment.getBody() : "";
        List<String> mentionedUserIds = resolveMentionedUserIds(rawText);

        boolean complete = true;

        // Nạp bài đăng gốc (giữ nguyên văn bản gốc - RULE-A06)
        String contextPostId = comment.getPostId().toString();
        String contextPostText = null;
        Optional<PostContextProjection> postOpt = postRepository.findContextById(comment.getPostId());
        if (postOpt.isPresent()
                && !VisibilityStatus.DELETED_BY_AUTHOR.name().equals(postOpt.get().getVisibilityStatus())) {
            contextPostText = postOpt.get().getBody();
        } else {
            complete = false;
        }

        // Nạp trực tiếp bình luận cha (kể cả khi nằm xa hơn cửa sổ 15 bình luận gần nhất)
        String parentId = comment.getParentId() != null ? comment.getParentId().toString() : null;
        String parentText = null;
        if (comment.getParentId() != null) {
            Optional<CommentContextProjection> parentOpt = commentRepository.findContextById(comment.getParentId());
            if (parentOpt.isPresent()
                    && !VisibilityStatus.DELETED_BY_AUTHOR.name().equals(parentOpt.get().getVisibilityStatus())) {
                parentText = parentOpt.get().getBody();
            } else {
                complete = false;
            }
        }

        // Truy vấn LIMIT 16 để vừa lấy tối đa 15 bình luận gần nhất vừa kiểm tra còn bình luận cũ hơn hay không
        List<CommentContextProjection> fetched = commentRepository.findRecentContextComments(
                comment.getPostId(),
                comment.getId(),
                comment.getCreatedAt(),
                MAX_RECENT_COMMENTS + 1
        );
        if (fetched.size() > MAX_RECENT_COMMENTS) {
            complete = false;
        }

        int windowSize = Math.min(fetched.size(), MAX_RECENT_COMMENTS);
        List<AiContextCommentDto> recentComments = new ArrayList<>(windowSize);
        // Đảo ngược danh sách (đang DESC) để trả về theo thứ tự thời gian tăng dần (created_at ASC, id ASC)
        for (int i = windowSize - 1; i >= 0; i--) {
            CommentContextProjection item = fetched.get(i);
            recentComments.add(new AiContextCommentDto(
                    item.getId().toString(),
                    item.getAuthorId().toString(),
                    item.getParentId() != null ? item.getParentId().toString() : null,
                    item.getBody() != null ? item.getBody() : "",
                    formatIsoUtc(item.getCreatedAt())
            ));
        }

        AiContextDto context = new AiContextDto(
                contextPostId,
                contextPostText,
                Collections.unmodifiableList(recentComments),
                null,
                List.of(),
                complete
        );

        AiModerationPayload payload = new AiModerationPayload(
                ModerationDtos.AI_SCHEMA_VERSION,
                resolveRequestId(job),
                EntityType.COMMENT.name(),
                comment.getId().toString(),
                comment.getContentRevision(),
                rawText,
                comment.getAuthorId().toString(),
                parentId,
                parentText,
                mentionedUserIds,
                formatIsoUtc(comment.getCreatedAt()),
                context,
                List.of()
        );

        return Optional.of(new BuiltModerationContext(
                payload,
                false,
                false,
                false,
                false,
                null,
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                comment.getVisibilityStatus(),
                false
        ));
    }

    private Optional<BuiltModerationContext> buildDirectMessageContext(ModerationJobEntity job) {
        Optional<DirectMessageEntity> optionalMessage = directMessageRepository.findById(job.getEntityId());
        if (optionalMessage.isEmpty()) {
            return Optional.empty();
        }
        DirectMessageEntity message = optionalMessage.get();
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(message.getVisibilityStatus())) {
            return Optional.empty();
        }

        Optional<BuiltModerationContext> stale = checkStaleState(
                job,
                message.getContentRevision(),
                message.getDecisionVersion(),
                message.getVisibilityStatus()
        );
        if (stale.isPresent()) {
            return stale;
        }

        String rawText = message.getBody() != null ? message.getBody() : "";
        List<String> mentionedUserIds = resolveMentionedUserIds(rawText);

        boolean complete = true;
        boolean hasMedia = message.getMediaId() != null;
        boolean hasMediaResolutionError = false;
        List<AiMediaItemDto> mediaItems = List.of();
        if (hasMedia) {
            Optional<MediaFileEntity> mediaOpt = mediaFileRepository.findById(message.getMediaId());
            if (mediaOpt.isPresent()) {
                MediaMappingResult mediaResult = mapMediaItems(List.of(mediaOpt.get()));
                mediaItems = mediaResult.items();
                if (!mediaResult.allResolved()) {
                    hasMediaResolutionError = true;
                    complete = false;
                }
            } else {
                hasMediaResolutionError = true;
                complete = false;
            }
        }

        // Chốt cứng RULE-S07: CHỈ mở cửa sổ tối đa 10 tin nhắn gần nhất khi tồn tại reports hoặc appeals cho DIRECT_MESSAGE này;
        // ca ảnh chat tự quét ban đầu (chưa có Report & chưa có Appeal) tuyệt đối không đọc tin xung quanh và giữ recent_messages = []
        boolean hasReportOrAppeal = directMessageRepository.existsReportOrAppealForDirectMessage(message.getId());
        List<AiContextMessageDto> recentMessages;
        if (hasReportOrAppeal) {
            List<DirectMessageContextProjection> fetched = directMessageRepository.findRecentContextMessages(
                    message.getConversationId(),
                    message.getId(),
                    message.getCreatedAt(),
                    MAX_RECENT_MESSAGES + 1
            );
            if (fetched.size() > MAX_RECENT_MESSAGES) {
                complete = false;
            }

            int windowSize = Math.min(fetched.size(), MAX_RECENT_MESSAGES);
            List<AiContextMessageDto> ordered = new ArrayList<>(windowSize);
            for (int i = windowSize - 1; i >= 0; i--) {
                DirectMessageContextProjection item = fetched.get(i);
                ordered.add(new AiContextMessageDto(
                        item.getId().toString(),
                        item.getSenderId().toString(),
                        item.getBody() != null ? item.getBody() : "",
                        item.getMediaId() != null,
                        formatIsoUtc(item.getCreatedAt())
                ));
            }
            recentMessages = Collections.unmodifiableList(ordered);
        } else {
            recentMessages = List.of();
            // Đánh dấu complete = false vì lịch sử hội thoại cố ý không được mở theo ranh giới riêng tư RULE-S07
            complete = false;
        }

        AiContextDto context = new AiContextDto(
                null,
                null,
                List.of(),
                message.getConversationId().toString(),
                recentMessages,
                complete
        );

        AiModerationPayload payload = new AiModerationPayload(
                ModerationDtos.AI_SCHEMA_VERSION,
                resolveRequestId(job),
                EntityType.DIRECT_MESSAGE.name(),
                message.getId().toString(),
                message.getContentRevision(),
                rawText,
                message.getSenderId().toString(),
                null,
                null,
                mentionedUserIds,
                formatIsoUtc(message.getCreatedAt()),
                context,
                mediaItems
        );

        return Optional.of(new BuiltModerationContext(
                payload,
                hasMedia,
                hasMediaResolutionError,
                false,
                false,
                null,
                message.getContentRevision(),
                message.getDecisionVersion(),
                message.getVisibilityStatus(),
                hasReportOrAppeal
        ));
    }

    private Optional<BuiltModerationContext> checkStaleState(
            ModerationJobEntity job,
            int currentContentRevision,
            int currentDecisionVersion,
            String currentVisibilityStatus
    ) {
        boolean revisionMismatch = currentContentRevision != job.getContentRevision();
        boolean decisionVersionMismatch = currentDecisionVersion != job.getExpectedDecisionVersion();
        StaleReason staleReason = StaleModerationGuard.evaluateStaleReason(
                currentVisibilityStatus,
                currentContentRevision,
                currentDecisionVersion,
                job
        );
        if (staleReason == null) {
            return Optional.empty();
        }
        // Dừng sớm không tốn query ngữ cảnh khi job đã cũ (Stale Revision / Human Decision Guard - RULE-A03)
        return Optional.of(new BuiltModerationContext(
                null,
                false,
                false,
                revisionMismatch,
                decisionVersionMismatch,
                staleReason,
                currentContentRevision,
                currentDecisionVersion,
                currentVisibilityStatus,
                false
        ));
    }

    // Trích @username theo thứ tự xuất hiện (tối đa MAX_MENTIONS), giải sang userId trong đúng 1 batch query (RULE-P01)
    List<String> resolveMentionedUserIds(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return List.of();
        }

        // Lưu cặp (rawLower -> fallbackDotTrimmedLower) giữ nguyên thứ tự xuất hiện và khử trùng
        Map<String, String> mentionCandidates = new LinkedHashMap<>();
        Matcher matcher = MENTION_PATTERN.matcher(rawText);
        while (matcher.find() && mentionCandidates.size() < MAX_MENTIONS) {
            String rawLower = matcher.group(1).toLowerCase(Locale.ROOT);
            String trimmedLower = stripTrailingDots(rawLower);
            String dedupKey = trimmedLower.length() >= 3 ? trimmedLower : rawLower;
            mentionCandidates.putIfAbsent(dedupKey, rawLower);
        }

        if (mentionCandidates.isEmpty()) {
            return List.of();
        }

        Set<String> lookupNames = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : mentionCandidates.entrySet()) {
            lookupNames.add(entry.getValue());
            lookupNames.add(entry.getKey());
        }

        List<UserMentionProjection> activeUsers = userRepository.findActiveUserIdsByLowerUsernames(lookupNames);
        if (activeUsers.isEmpty()) {
            return List.of();
        }

        Map<String, UUID> userIdByLowerUsername = new HashMap<>(activeUsers.size() * 2);
        for (UserMentionProjection user : activeUsers) {
            if (user.getUsername() != null && user.getId() != null) {
                userIdByLowerUsername.put(user.getUsername().toLowerCase(Locale.ROOT), user.getId());
            }
        }

        Set<String> resolvedIds = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : mentionCandidates.entrySet()) {
            UUID matched = userIdByLowerUsername.get(entry.getValue());
            if (matched == null) {
                matched = userIdByLowerUsername.get(entry.getKey());
            }
            if (matched != null) {
                resolvedIds.add(matched.toString());
            }
        }
        return List.copyOf(resolvedIds);
    }

    private MediaMappingResult mapMediaItems(List<MediaFileEntity> entities) {
        if (entities == null || entities.isEmpty()) {
            return new MediaMappingResult(List.of(), true);
        }
        List<AiMediaItemDto> items = new ArrayList<>(entities.size());
        boolean allResolved = true;
        for (MediaFileEntity media : entities) {
            try {
                String localPath = mediaStorageService.resolveLocalPath(media.getStoragePath());
                items.add(new AiMediaItemDto(
                        media.getId().toString(),
                        media.getMediaType(),
                        media.getSha256Checksum(),
                        localPath
                ));
            } catch (RuntimeException ex) {
                log.warn("Không thể phân giải local_path cho media {}: {}", media.getId(), ex.getMessage());
                allResolved = false;
            }
        }
        return new MediaMappingResult(Collections.unmodifiableList(items), allResolved);
    }

    private static String stripTrailingDots(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '.') {
            end--;
        }
        return end == value.length() ? value : value.substring(0, end);
    }

    private static String resolveRequestId(ModerationJobEntity job) {
        return job.getRequestId() != null ? job.getRequestId().toString() : job.getId().toString();
    }

    private static String formatIsoUtc(OffsetDateTime timestamp) {
        return timestamp != null ? DateTimeFormatter.ISO_INSTANT.format(timestamp.toInstant()) : null;
    }

    private static String formatIsoUtc(Instant timestamp) {
        return timestamp != null ? DateTimeFormatter.ISO_INSTANT.format(timestamp) : null;
    }

    private record MediaMappingResult(List<AiMediaItemDto> items, boolean allResolved) {}
}
