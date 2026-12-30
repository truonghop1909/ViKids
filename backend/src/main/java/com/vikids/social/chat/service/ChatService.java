package com.vikids.social.chat.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.audit.AuditService;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.chat.dto.ChatDtos.ChatMediaDto;
import com.vikids.social.chat.dto.ChatDtos.ConversationMemberResponse;
import com.vikids.social.chat.dto.ChatDtos.ConversationSummaryResponse;
import com.vikids.social.chat.dto.ChatDtos.CreateConversationRequest;
import com.vikids.social.chat.dto.ChatDtos.DirectMessageResponse;
import com.vikids.social.chat.dto.ChatDtos.DmMessageCreatedEvent;
import com.vikids.social.chat.dto.ChatDtos.DmMessageReceivedSsePayload;
import com.vikids.social.chat.dto.ChatDtos.InviteConversationMembersRequest;
import com.vikids.social.chat.dto.ChatDtos.LastMessagePreviewDto;
import com.vikids.social.chat.dto.ChatDtos.MarkConversationReadResponse;
import com.vikids.social.chat.dto.ChatDtos.SendMessageRequest;
import com.vikids.social.chat.entity.ConversationEntity;
import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.repository.ConversationParticipantRepository.ConversationMemberCountProjection;
import com.vikids.social.chat.repository.ConversationParticipantRepository.ConversationMemberProjection;
import com.vikids.social.chat.repository.ConversationParticipantRepository.PreviewParticipantProjection;
import com.vikids.social.chat.repository.ConversationRepository;
import com.vikids.social.chat.repository.ConversationRepository.UnreadCountProjection;
import com.vikids.social.chat.repository.ConversationRepository.UserConversationProjection;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.chat.repository.DirectMessageRepository.DirectMessageRowProjection;
import com.vikids.social.chat.security.ConversationPermissionGuard;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfanityMasker;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.ConversationRoleCode;
import com.vikids.social.common.enums.ConversationType;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.friendship.FriendshipEntity;
import com.vikids.social.friendship.FriendshipId;
import com.vikids.social.friendship.FriendshipRepository;
import com.vikids.social.friendship.FriendshipRepository.TargetUserSummaryProjection;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

// Tuyệt đối KHÔNG gắn @Cacheable lên danh sách hội thoại hay nội dung tin nhắn (RULE-S07 / RULE-P01)
@Service
public class ChatService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_GROUP_INVITE_PER_REQUEST = 50;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;
    private static final int PREVIEW_PARTICIPANTS_LIMIT = 4;
    private static final int PREVIEW_BODY_MAX_LENGTH = 160;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );

    public static final String BLOCKED_MESSAGE_PLACEHOLDER = "Tin nhắn từ người bạn đã chặn";
    private static final String HELD_IMAGE_PREVIEW_PLACEHOLDER = "Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra";
    private static final String HELD_TEXT_PREVIEW_PLACEHOLDER = "Tin nhắn đang chờ kiểm duyệt";
    private static final String HIDDEN_PREVIEW_PLACEHOLDER = "Tin nhắn đã bị ẩn do vi phạm tiêu chuẩn an toàn";
    private static final String IMAGE_ONLY_PREVIEW_PLACEHOLDER = "[Hình ảnh]";

    public record CreateConversationResult(ConversationSummaryResponse conversation, boolean created) {}

    public record SendMessageResult(DirectMessageResponse message, boolean replayed) {}

    private record MediaLockOutcome(MediaFileEntity media, SendMessageResult replay) {}

    private final ConversationRepository conversationRepository;
    private final ConversationParticipantRepository conversationParticipantRepository;
    private final DirectMessageRepository directMessageRepository;
    private final ConversationPermissionGuard conversationPermissionGuard;
    private final FriendshipRepository friendshipRepository;
    private final MediaFileRepository mediaFileRepository;
    private final ModerationJobRepository moderationJobRepository;
    private final AuditService auditService;
    private final PostCacheService postCacheService;
    private final ProfanityMasker profanityMasker;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;

    public ChatService(
            ConversationRepository conversationRepository,
            ConversationParticipantRepository conversationParticipantRepository,
            DirectMessageRepository directMessageRepository,
            ConversationPermissionGuard conversationPermissionGuard,
            FriendshipRepository friendshipRepository,
            MediaFileRepository mediaFileRepository,
            ModerationJobRepository moderationJobRepository,
            AuditService auditService,
            PostCacheService postCacheService,
            ProfanityMasker profanityMasker,
            ObjectMapper objectMapper,
            Validator validator,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager
    ) {
        this.conversationRepository = conversationRepository;
        this.conversationParticipantRepository = conversationParticipantRepository;
        this.directMessageRepository = directMessageRepository;
        this.conversationPermissionGuard = conversationPermissionGuard;
        this.friendshipRepository = friendshipRepository;
        this.mediaFileRepository = mediaFileRepository;
        this.moderationJobRepository = moderationJobRepository;
        this.auditService = auditService;
        this.postCacheService = postCacheService;
        this.profanityMasker = profanityMasker;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
    }

    // =========================================================================
    // 1. GET /api/v1/conversations
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<ConversationSummaryResponse> listConversations(
            AuthenticatedUser currentUser,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);

        Page<UserConversationProjection> rawPage =
                conversationRepository.findUserConversations(currentUser.userId(), pageable);
        List<ConversationSummaryResponse> items =
                assembleConversationSummaries(currentUser.userId(), rawPage.getContent());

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
    // 2. POST /api/v1/conversations (DIRECT 1-1 & GROUP)
    // =========================================================================

    @Transactional
    public CreateConversationResult createConversation(
            AuthenticatedUser currentUser,
            CreateConversationRequest request
    ) {
        if (request == null || request.type() == null || request.type().isBlank()) {
            throw new BadRequestException("Loại hội thoại (type) là bắt buộc (DIRECT hoặc GROUP)");
        }

        ConversationType type = parseConversationType(request.type());
        return switch (type) {
            case DIRECT -> createOrReuseDirectConversation(currentUser, request);
            case GROUP -> createGroupConversation(currentUser, request);
        };
    }

    // =========================================================================
    // 3. GET /api/v1/conversations/{conversationId}/members?q=&page=1&size=20
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<ConversationMemberResponse> listMembers(
            AuthenticatedUser currentUser,
            UUID conversationId,
            String q,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        // Kiểm tra tồn tại hội thoại trước (404 nếu không tồn tại), sau đó kiểm tra tư cách thành viên hiện tại (403 nếu người ngoài - RULE-S07)
        ConversationEntity conversation = loadConversationOrThrow(conversationId);
        ConversationParticipantEntity membership =
                conversationPermissionGuard.requireParticipant(conversationId, currentUser.userId());

        if (ConversationType.GROUP.name().equals(conversation.getType())) {
            conversationPermissionGuard.requireCanReadGroupMembers(membership);
        }

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<ConversationMemberProjection> rawPage = (q == null || q.isBlank())
                ? conversationParticipantRepository.findMembersWithoutQuery(conversationId, pageable)
                : conversationParticipantRepository.searchMembersByPattern(
                        conversationId,
                        "%" + escapeLikePattern(q.trim()) + "%",
                        pageable
                );

        Page<ConversationMemberResponse> mapped = rawPage.map(row -> new ConversationMemberResponse(
                new UserSummaryDto(
                        row.getUserId(),
                        row.getUsername(),
                        row.getDisplayName(),
                        row.getAvatarUrl()
                ),
                row.getRoleCode(),
                toUtcOffsetDateTime(row.getJoinedAt())
        ));
        return PageResponse.from(mapped);
    }

    // =========================================================================
    // 4. PATCH /api/v1/conversations/{conversationId}
    // =========================================================================

    @Transactional
    public ConversationSummaryResponse updateGroupConversation(
            AuthenticatedUser currentUser,
            UUID conversationId,
            JsonNode payload
    ) {
        if (payload == null || !payload.isObject()) {
            throw new BadRequestException("Dữ liệu cập nhật nhóm chat phải là JSON object hợp lệ");
        }

        ConversationEntity conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện"));
        ConversationParticipantEntity membership =
                conversationPermissionGuard.requireParticipant(conversationId, currentUser.userId());

        requireGroupConversation(conversation, "Không thể đổi tên hoặc ảnh đại diện cho hội thoại 1–1");

        // Phân quyền Lớp 3: đối chiếu CHAT_GROUP_INFO:UPDATE trong conversation_role_permissions, không hard-code OWNER (RULE-S01)
        conversationPermissionGuard.requireCanUpdateGroupInfo(membership);

        if (payload.has("name")) {
            String updatedName = parseRequiredGroupName(payload.get("name"));
            conversation.setName(updatedName);
        }

        if (payload.has("avatarUrl")) {
            String updatedAvatar = parseGroupAvatar(payload.get("avatarUrl"));
            conversation.setAvatarUrl(updatedAvatar);
        }

        conversationRepository.saveAndFlush(conversation);
        return loadSingleConversationSummary(currentUser.userId(), conversationId);
    }

    // =========================================================================
    // 5. POST /api/v1/conversations/{conversationId}/members
    // =========================================================================

    @Transactional
    public ConversationSummaryResponse inviteGroupMembers(
            AuthenticatedUser currentUser,
            UUID conversationId,
            InviteConversationMembersRequest request
    ) {
        if (request == null || request.participantIds() == null || request.participantIds().isEmpty()) {
            throw new BadRequestException("Danh sách bạn bè cần mời không được để trống");
        }

        ConversationEntity conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện"));
        ConversationParticipantEntity membership =
                conversationPermissionGuard.requireParticipant(conversationId, currentUser.userId());

        requireGroupConversation(conversation, "Không thể mời thêm thành viên vào hội thoại 1–1");

        conversationPermissionGuard.requireCanInviteGroupMembers(membership);

        List<UUID> distinctInvitees = sanitizeInviteeIds(currentUser.userId(), request.participantIds(), true);
        verifyAllAcceptedActiveFriends(currentUser.userId(), distinctInvitees);

        Set<UUID> existingMemberIds = new HashSet<>(
                conversationParticipantRepository.findUserIdsByConversationId(conversationId)
        );

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<ConversationParticipantEntity> toInsert = new ArrayList<>();
        int offsetNanos = 0;
        for (UUID inviteeId : distinctInvitees) {
            if (!existingMemberIds.contains(inviteeId)) {
                toInsert.add(new ConversationParticipantEntity(
                        conversationId,
                        inviteeId,
                        ConversationRoleCode.MEMBER.name(),
                        null,
                        now.plusNanos(offsetNanos++)
                ));
            }
        }

        if (!toInsert.isEmpty()) {
            conversationParticipantRepository.saveAllAndFlush(toInsert);
        }

        return loadSingleConversationSummary(currentUser.userId(), conversationId);
    }

    // =========================================================================
    // 6. DELETE /api/v1/conversations/{conversationId}/members/{userId}
    // =========================================================================

    @Transactional
    public void leaveOrRemoveGroupMember(
            AuthenticatedUser currentUser,
            UUID conversationId,
            UUID targetUserId
    ) {
        if (targetUserId == null) {
            throw new BadRequestException("Mã thành viên không hợp lệ");
        }

        ConversationEntity conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện"));
        ConversationParticipantEntity callerMembership =
                conversationPermissionGuard.requireParticipant(conversationId, currentUser.userId());

        requireGroupConversation(conversation, "Không thể rời hoặc gỡ thành viên khỏi hội thoại 1–1");

        // Khóa toàn bộ thành viên hiện tại theo ORDER BY joined_at ASC, user_id ASC để xử lý rời nhóm / chuyển OWNER nguyên tử
        List<ConversationParticipantEntity> lockedParticipants =
                conversationParticipantRepository.findAllByConversationIdOrderByJoinedAtAscForUpdate(conversationId);

        if (currentUser.userId().equals(targetUserId)) {
            ConversationParticipantEntity self = findParticipantInList(lockedParticipants, currentUser.userId())
                    .orElseThrow(() -> new ForbiddenException("Bạn không phải thành viên của cuộc trò chuyện này"));

            removeParticipantAndTransferOwnerIfNeeded(self, lockedParticipants);
            return;
        }

        // Gỡ thành viên khác: kiểm tra Lớp 3 CHAT_GROUP_MEMBER:REMOVE trên conversation_role_permissions (RULE-S01)
        conversationPermissionGuard.requireCanRemoveGroupMember(callerMembership);

        ConversationParticipantEntity targetMembership = findParticipantInList(lockedParticipants, targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên này trong nhóm chat"));

        removeParticipantAndTransferOwnerIfNeeded(targetMembership, lockedParticipants);
    }

    private void removeParticipantAndTransferOwnerIfNeeded(
            ConversationParticipantEntity departing,
            List<ConversationParticipantEntity> lockedParticipants
    ) {
        UUID departingUserId = departing.getId().getUserId();
        boolean departingWasOwner = ConversationRoleCode.OWNER.name().equals(departing.getRoleCode());
        conversationParticipantRepository.delete(departing);
        conversationParticipantRepository.flush();

        // Nếu thành viên rời hoặc bị gỡ đang giữ role_code = 'OWNER' và nhóm vẫn còn người khác chưa có OWNER
        // -> tự động chuyển role_code = 'OWNER' theo ORDER BY joined_at ASC, user_id ASC
        if (departingWasOwner) {
            boolean anotherOwnerExists = false;
            ConversationParticipantEntity earliestRemaining = null;
            for (ConversationParticipantEntity p : lockedParticipants) {
                if (p.getId().getUserId().equals(departingUserId)) {
                    continue;
                }
                if (earliestRemaining == null) {
                    earliestRemaining = p;
                }
                if (ConversationRoleCode.OWNER.name().equals(p.getRoleCode())) {
                    anotherOwnerExists = true;
                    break;
                }
            }
            if (!anotherOwnerExists && earliestRemaining != null) {
                earliestRemaining.setRoleCode(ConversationRoleCode.OWNER.name());
                conversationParticipantRepository.saveAndFlush(earliestRemaining);
            }
        }
    }

    // =========================================================================
    // 7. GET /api/v1/conversations/{conversationId}/messages?page=1&size=30
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<DirectMessageResponse> listMessages(
            AuthenticatedUser currentUser,
            UUID conversationId,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        UUID viewerId = currentUser.userId();

        ConversationEntity conversation = loadConversationOrThrow(conversationId);
        ConversationParticipantEntity membership =
                conversationPermissionGuard.requireParticipant(conversationId, viewerId);

        if (ConversationType.GROUP.name().equals(conversation.getType())) {
            conversationPermissionGuard.requireCanReadGroupMessages(membership);
        }

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<DirectMessageRowProjection> rawPage =
                directMessageRepository.findConversationMessages(conversationId, pageable);

        List<DirectMessageResponse> items =
                assembleMessageResponses(viewerId, rawPage.getContent());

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
    // 8. POST /api/v1/conversations/{conversationId}/messages
    // =========================================================================

    public SendMessageResult sendMessage(
            AuthenticatedUser currentUser,
            UUID conversationId,
            String rawIdempotencyKey,
            JsonNode rawPayload
    ) {
        if (rawPayload == null || !rawPayload.isObject()) {
            throw new BadRequestException("Dữ liệu gửi tin nhắn phải là JSON object hợp lệ");
        }

        String createKey = parseAndValidateIdempotencyKey(rawIdempotencyKey);
        String requestHash = HashUtils.canonicalJsonSha256(rawPayload, objectMapper);
        SendMessageRequest request = parseAndValidateSendMessageRequest(rawPayload);

        try {
            return transactionTemplate.execute(
                    status -> sendMessageInTransaction(currentUser, conversationId, createKey, requestHash, request)
            );
        } catch (DataIntegrityViolationException ex) {
            // Xử lý race condition trên uq_dm_sender_create_key khi 2 request cùng Idempotency-Key đến đồng thời
            if (createKey != null) {
                SendMessageResult replay = readOnlyTransactionTemplate.execute(
                        status -> resolveMessageIdempotencyReplayOrConflict(
                                currentUser.userId(),
                                conversationId,
                                createKey,
                                requestHash
                        )
                );
                if (replay != null) {
                    return replay;
                }
            }
            throw ex;
        }
    }

    // =========================================================================
    // 9. POST /api/v1/conversations/{conversationId}/read
    // =========================================================================

    @Transactional
    public MarkConversationReadResponse markConversationRead(
            AuthenticatedUser currentUser,
            UUID conversationId
    ) {
        loadConversationOrThrow(conversationId);
        conversationPermissionGuard.requireParticipant(conversationId, currentUser.userId());

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        conversationParticipantRepository.markReadUpTo(conversationId, currentUser.userId(), now);
        ConversationParticipantEntity updated = conversationParticipantRepository
                .findByIdConversationIdAndIdUserId(conversationId, currentUser.userId())
                .orElseThrow(() -> new ForbiddenException("Bạn không phải thành viên của cuộc trò chuyện này"));

        return new MarkConversationReadResponse(conversationId, updated.getLastReadAt());
    }

    // =========================================================================
    // Internal Helpers — Send Message, Media Lock, Redaction & Realtime Event
    // =========================================================================

    private SendMessageResult sendMessageInTransaction(
            AuthenticatedUser currentUser,
            UUID conversationId,
            String createKey,
            String requestHash,
            SendMessageRequest request
    ) {
        UUID senderId = currentUser.userId();

        // Kiểm tra tồn tại & quyền gửi tin trước khi replay Idempotency để chặn người đã rời nhóm / đã hủy kết bạn
        ConversationEntity conversation = loadConversationOrThrow(conversationId);
        ConversationParticipantEntity membership =
                conversationPermissionGuard.requireParticipant(conversationId, senderId);

        boolean isGroupConversation = ConversationType.GROUP.name().equals(conversation.getType());
        if (isGroupConversation) {
            conversationPermissionGuard.requireCanSendGroupMessage(membership);
        } else {
            verifyDirectPeerStillAcceptedActiveFriend(conversationId, senderId);
        }

        if (createKey != null) {
            SendMessageResult replay = resolveMessageIdempotencyReplayOrConflict(
                    senderId,
                    conversationId,
                    createKey,
                    requestHash
            );
            if (replay != null) {
                return replay;
            }
        }

        String rawBody = normalizeOriginalMessageBody(request.body());
        UUID mediaId = request.mediaId();
        if (rawBody == null && mediaId == null) {
            throw new BadRequestException("Tin nhắn phải có nội dung văn bản hoặc ảnh đính kèm");
        }

        // Khóa single-use media_files FOR UPDATE nếu gửi kèm ảnh (RULE-S05)
        MediaFileEntity attachedMedia = null;
        if (mediaId != null) {
            MediaLockOutcome mediaOutcome = validateAndLockAttachableChatMedia(
                    senderId,
                    conversationId,
                    mediaId,
                    createKey,
                    requestHash
            );
            if (mediaOutcome.replay() != null) {
                return mediaOutcome.replay();
            }
            attachedMedia = mediaOutcome.media();
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        // Luôn lưu nguyên văn bản gốc chưa che *** vào direct_messages.body (RULE-A06)
        DirectMessageEntity message = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                senderId,
                mediaId,
                rawBody,
                createKey,
                requestHash,
                now
        );
        directMessageRepository.saveAndFlush(message);

        // Phân tách nghiêm ngặt 2 nhánh kiểm duyệt theo RULE-S07:
        // - Tin thuần văn bản (mediaId == null): TUYỆT ĐỐI KHÔNG tạo moderation_jobs tự động (Zero-Human-Eyes).
        // - Tin có ảnh (mediaId != null): tạo moderation_jobs (DIRECT_MESSAGE, QUEUED) + AuditLog trong cùng @Transactional.
        if (attachedMedia != null) {
            ModerationJobEntity job = new ModerationJobEntity(
                    UUID.randomUUID(),
                    resolveUniqueJobRequestId(),
                    EntityType.DIRECT_MESSAGE.name(),
                    message.getId(),
                    message.getContentRevision(),
                    message.getDecisionVersion(),
                    message.getPolicyVersion(),
                    now
            );
            moderationJobRepository.save(job);

            auditService.record(
                    EntityType.DIRECT_MESSAGE.name(),
                    message.getId(),
                    message.getContentRevision(),
                    message.getDecisionVersion(),
                    senderId,
                    currentUser.roleCode(),
                    "DIRECT_MESSAGE_IMAGE_CREATED",
                    "Người dùng gửi tin nhắn có đính kèm ảnh (Publish-First, đẩy quét OCR + Visual Safety bất đồng bộ)",
                    null,
                    VisibilityStatus.PUBLISHED.name(),
                    message.getPolicyVersion(),
                    Map.of(
                            "conversationId", conversationId.toString(),
                            "conversationType", conversation.getType(),
                            "mediaId", attachedMedia.getId().toString()
                    )
            );
        }

        conversationRepository.touchLastMessageAt(conversationId, now);
        conversationParticipantRepository.markReadUpTo(conversationId, senderId, now);

        DirectMessageRowProjection row = directMessageRepository.findProjectionById(message.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tin nhắn vừa gửi"));
        DirectMessageResponse response = assembleMessageResponses(senderId, List.of(row))
                .getFirst();

        // Chuẩn bị danh sách người nhận hợp lệ (loại trừ sender & người có BLOCKED 2 chiều với sender)
        // và phát sự kiện để ChatRealtimeDispatcher chạy @Async ngoài @Transactional sau AFTER_COMMIT (RULE-P01 / RULE-S07)
        List<UUID> eligibleRecipientIds =
                conversationParticipantRepository.findEligibleRealtimeRecipientIds(conversationId, senderId);
        if (!eligibleRecipientIds.isEmpty()) {
            DmMessageReceivedSsePayload ssePayload = new DmMessageReceivedSsePayload(
                    response.id(),
                    response.conversationId(),
                    response.sender(),
                    response.body(),
                    response.media(),
                    response.visibilityStatus(),
                    response.createdAt()
            );
            eventPublisher.publishEvent(new DmMessageCreatedEvent(eligibleRecipientIds, ssePayload));
        }

        return new SendMessageResult(response, false);
    }

    private void verifyDirectPeerStillAcceptedActiveFriend(UUID conversationId, UUID senderId) {
        List<UUID> participantIds = conversationParticipantRepository.findUserIdsByConversationId(conversationId);
        UUID peerId = null;
        for (UUID uid : participantIds) {
            if (!senderId.equals(uid)) {
                peerId = uid;
                break;
            }
        }
        if (peerId == null) {
            throw new ForbiddenException("Cuộc trò chuyện 1–1 hiện không còn đối phương hợp lệ");
        }

        Optional<TargetUserSummaryProjection> peerOpt = friendshipRepository.findSocialUserSummaryById(peerId);
        if (peerOpt.isEmpty() || !UserStatus.ACTIVE.name().equals(peerOpt.get().getStatus())) {
            throw new ForbiddenException("Chỉ có thể gửi tin nhắn 1–1 cho bạn bè đang hoạt động");
        }

        FriendshipId pairId = FriendshipId.of(senderId, peerId);
        Optional<FriendshipEntity> friendshipOpt = friendshipRepository.findById(pairId);
        if (friendshipOpt.isEmpty() || !FriendshipEntity.STATUS_ACCEPTED.equals(friendshipOpt.get().getStatus())) {
            throw new ForbiddenException("Hai bên hiện không còn là bạn bè hoặc đã chặn nhau, không thể gửi tin nhắn 1–1");
        }
    }

    private MediaLockOutcome validateAndLockAttachableChatMedia(
            UUID senderId,
            UUID conversationId,
            UUID mediaId,
            String createKey,
            String requestHash
    ) {
        List<MediaFileEntity> locked = mediaFileRepository.findAllByIdInOrderByIdForUpdate(List.of(mediaId));
        if (locked.isEmpty()) {
            throw new ResourceNotFoundException("Không tìm thấy tệp ảnh đính kèm: " + mediaId);
        }
        MediaFileEntity media = locked.getFirst();
        if (!senderId.equals(media.getUploaderId())) {
            throw new ForbiddenException("Bạn không có quyền sử dụng tệp ảnh của người dùng khác");
        }
        if (media.getPostId() != null) {
            throw new ConflictException("CONFLICT", "Tệp ảnh đã được đính kèm vào một bài viết khác");
        }
        List<UUID> attachedInDm = mediaFileRepository.findMediaIdsAttachedToDirectMessages(List.of(mediaId));
        if (!attachedInDm.isEmpty()) {
            // Chống race condition 2 request gửi ảnh đồng thời cùng Idempotency-Key: sau khi khóa FOR UPDATE
            // trên media_files, kiểm tra lại bản ghi theo createKey trước khi ném 409 CONFLICT
            if (createKey != null) {
                SendMessageResult replay = resolveMessageIdempotencyReplayOrConflict(
                        senderId,
                        conversationId,
                        createKey,
                        requestHash
                );
                if (replay != null) {
                    return new MediaLockOutcome(null, replay);
                }
            }
            throw new ConflictException("CONFLICT", "Tệp ảnh đã được đính kèm vào một tin nhắn khác");
        }
        return new MediaLockOutcome(media, null);
    }

    private SendMessageResult resolveMessageIdempotencyReplayOrConflict(
            UUID senderId,
            UUID conversationId,
            String createKey,
            String requestHash
    ) {
        Optional<DirectMessageEntity> existingOpt =
                directMessageRepository.findBySenderIdAndCreateKey(senderId, createKey);
        if (existingOpt.isEmpty()) {
            return null;
        }
        DirectMessageEntity existing = existingOpt.get();
        if (Objects.equals(existing.getConversationId(), conversationId)
                && existing.getRequestHash() != null
                && requestHash != null
                && existing.getRequestHash().equalsIgnoreCase(requestHash)) {
            DirectMessageRowProjection row = directMessageRepository.findProjectionById(existing.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tin nhắn"));
            DirectMessageResponse response = assembleMessageResponses(senderId, List.of(row)).getFirst();
            return new SendMessageResult(response, true);
        }
        throw new ConflictException(
                "IDEMPOTENCY_CONFLICT",
                "Idempotency-Key đã được sử dụng cho một tin nhắn có nội dung hoặc cuộc trò chuyện khác"
        );
    }

    private List<DirectMessageResponse> assembleMessageResponses(
            UUID viewerId,
            List<DirectMessageRowProjection> rows
    ) {
        if (rows.isEmpty()) {
            return List.of();
        }

        boolean hasOtherSender = false;
        for (DirectMessageRowProjection row : rows) {
            if (!viewerId.equals(row.getSenderId())) {
                hasOtherSender = true;
                break;
            }
        }
        Set<UUID> blockedUserIds = hasOtherSender
                ? postCacheService.getBlockedUserIds(viewerId)
                : Set.of();

        // Batch kiểm tra kháng nghị chỉ cho các tin HELD_FOR_REVIEW / HIDDEN do chính viewer gửi (chống N+1)
        List<UUID> candidateAppealMessageIds = new ArrayList<>();
        for (DirectMessageRowProjection row : rows) {
            if (viewerId.equals(row.getSenderId()) && isAppealableVisibility(row.getVisibilityStatus())) {
                candidateAppealMessageIds.add(row.getId());
            }
        }
        Set<UUID> messageIdsWithBlockingAppeal = candidateAppealMessageIds.isEmpty()
                ? Set.of()
                : new HashSet<>(directMessageRepository.findMessageIdsWithBlockingAppeal(candidateAppealMessageIds));

        List<DirectMessageResponse> result = new ArrayList<>(rows.size());
        for (DirectMessageRowProjection row : rows) {
            UserSummaryDto sender = new UserSummaryDto(
                    row.getSenderId(),
                    row.getSenderUsername(),
                    row.getSenderDisplayName(),
                    row.getSenderAvatarUrl()
            );
            OffsetDateTime createdAt = toUtcOffsetDateTime(row.getCreatedAt());

            // Đồng nhất bảo vệ BLOCKED 2 chiều cho cả GROUP lẫn DIRECT (khớp toLastMessagePreview & MediaService - RULE-S07)
            if (!viewerId.equals(row.getSenderId())
                    && blockedUserIds.contains(row.getSenderId())) {
                result.add(new DirectMessageResponse(
                        row.getId(),
                        row.getConversationId(),
                        row.getSenderId(),
                        sender,
                        BLOCKED_MESSAGE_PLACEHOLDER,
                        null,
                        VisibilityStatus.PUBLISHED.name(),
                        RiskTier.UNKNOWN.name(),
                        false,
                        createdAt
                ));
                continue;
            }

            String visibility = row.getVisibilityStatus();
            // Tầng bảo vệ kiểm duyệt: HELD_FOR_REVIEW, HIDDEN, PENDING_MODERATION, DELETED_BY_AUTHOR -> trả redacted shell (RULE-S02)
            if (!isPubliclyVisibleStatus(visibility)) {
                boolean canAppeal = viewerId.equals(row.getSenderId())
                        && isAppealableVisibility(visibility)
                        && !messageIdsWithBlockingAppeal.contains(row.getId());
                result.add(new DirectMessageResponse(
                        row.getId(),
                        row.getConversationId(),
                        row.getSenderId(),
                        sender,
                        null,
                        null,
                        visibility,
                        row.getRiskTier(),
                        canAppeal,
                        createdAt
                ));
                continue;
            }

            // Tin PUBLISHED / PUBLISHED_FLAGGED hợp lệ -> áp dụng ProfanityMasker CHỈ trên DTO (RULE-A06)
            String maskedBody = row.getBody() != null ? profanityMasker.mask(row.getBody()) : null;
            ChatMediaDto mediaDto = row.getMediaId() != null
                    ? new ChatMediaDto(
                            row.getMediaId(),
                            row.getMediaType(),
                            row.getMediaMimeType(),
                            "/api/v1/media/" + row.getMediaId()
                    )
                    : null;

            result.add(new DirectMessageResponse(
                    row.getId(),
                    row.getConversationId(),
                    row.getSenderId(),
                    sender,
                    maskedBody,
                    mediaDto,
                    visibility,
                    row.getRiskTier(),
                    false,
                    createdAt
            ));
        }
        return result;
    }

    private SendMessageRequest parseAndValidateSendMessageRequest(JsonNode rawPayload) {
        SendMessageRequest request;
        try {
            request = objectMapper.treeToValue(rawPayload, SendMessageRequest.class);
        } catch (JsonProcessingException ex) {
            throw new BadRequestException("Dữ liệu gửi tin nhắn không hợp lệ");
        }
        if (request == null) {
            throw new BadRequestException("Dữ liệu gửi tin nhắn không hợp lệ");
        }

        Set<ConstraintViolation<SendMessageRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            ConstraintViolation<SendMessageRequest> first = violations.iterator().next();
            throw new BadRequestException(first.getPropertyPath() + ": " + first.getMessage());
        }
        return request;
    }

    private static String parseAndValidateIdempotencyKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty()
                || trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH
                || !UUID_PATTERN.matcher(trimmed).matches()) {
            throw new BadRequestException("Idempotency-Key phải là chuỗi UUID hợp lệ (tối đa 64 ký tự)");
        }
        return trimmed;
    }

    private static String normalizeOriginalMessageBody(String rawBody) {
        if (rawBody == null || rawBody.trim().isEmpty()) {
            return null;
        }
        return rawBody;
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

    private static boolean isAppealableVisibility(String visibilityStatus) {
        return VisibilityStatus.HELD_FOR_REVIEW.name().equals(visibilityStatus)
                || VisibilityStatus.HIDDEN.name().equals(visibilityStatus);
    }

    // =========================================================================
    // Internal Helpers — DIRECT & GROUP Creation, Validation & Batch Assembly
    // =========================================================================

    private CreateConversationResult createOrReuseDirectConversation(
            AuthenticatedUser currentUser,
            CreateConversationRequest request
    ) {
        UUID currentUserId = currentUser.userId();
        UUID targetUserId = request.participantId();
        if (targetUserId == null) {
            throw new BadRequestException("participantId là bắt buộc khi mở hội thoại 1–1 (DIRECT)");
        }
        if (currentUserId.equals(targetUserId)) {
            throw new BadRequestException("Không thể mở hội thoại 1–1 với chính mình");
        }
        if (request.name() != null && !request.name().isBlank()) {
            throw new BadRequestException("Hội thoại 1–1 (DIRECT) không sử dụng trường name");
        }
        if (request.avatarUrl() != null && !request.avatarUrl().isBlank()) {
            throw new BadRequestException("Hội thoại 1–1 (DIRECT) không sử dụng trường avatarUrl");
        }
        if (request.participantIds() != null && !request.participantIds().isEmpty()) {
            throw new BadRequestException("Hội thoại 1–1 (DIRECT) chỉ sử dụng trường participantId");
        }

        // Stranger DM Protection (RULE-S07): đối phương phải là tài khoản USER đang ACTIVE và đã kết bạn ACCEPTED (không BLOCKED)
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);
        Optional<TargetUserSummaryProjection> targetOpt = friendshipRepository.findSocialUserSummaryById(targetUserId);
        if (targetOpt.isEmpty() || !UserStatus.ACTIVE.name().equals(targetOpt.get().getStatus())) {
            throw new ForbiddenException("Chỉ có thể nhắn tin 1–1 với bạn bè đang hoạt động");
        }

        Optional<FriendshipEntity> friendshipOpt =
                friendshipRepository.findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId());
        if (friendshipOpt.isEmpty() || !FriendshipEntity.STATUS_ACCEPTED.equals(friendshipOpt.get().getStatus())) {
            throw new ForbiddenException("Chỉ hai người dùng đã kết bạn và không chặn nhau mới được nhắn tin 1–1");
        }

        // Tuần tự hóa theo cặp UUID chuẩn hóa để chống tạo trùng 2 phòng DIRECT khi 2 bên bấm nhắn tin cùng lúc
        String pairLockKey = "direct:" + pairId.getUserLowId() + ":" + pairId.getUserHighId();
        conversationRepository.acquireDirectPairLock(pairLockKey);

        Optional<UUID> existingIdOpt =
                conversationRepository.findDirectConversationIdBetween(currentUserId, targetUserId);
        if (existingIdOpt.isPresent()) {
            ConversationSummaryResponse existing = loadSingleConversationSummary(currentUserId, existingIdOpt.get());
            return new CreateConversationResult(existing, false);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ConversationEntity created = new ConversationEntity(
                UUID.randomUUID(),
                ConversationType.DIRECT.name(),
                null,
                null,
                currentUserId,
                null,
                now
        );
        conversationRepository.saveAndFlush(created);

        List<ConversationParticipantEntity> participants = List.of(
                new ConversationParticipantEntity(
                        created.getId(),
                        currentUserId,
                        ConversationRoleCode.MEMBER.name(),
                        now,
                        now
                ),
                new ConversationParticipantEntity(
                        created.getId(),
                        targetUserId,
                        ConversationRoleCode.MEMBER.name(),
                        null,
                        now.plusNanos(1)
                )
        );
        conversationParticipantRepository.saveAllAndFlush(participants);

        ConversationSummaryResponse summary = loadSingleConversationSummary(currentUserId, created.getId());
        return new CreateConversationResult(summary, true);
    }

    private CreateConversationResult createGroupConversation(
            AuthenticatedUser currentUser,
            CreateConversationRequest request
    ) {
        if (request.participantId() != null) {
            throw new BadRequestException("Tạo nhóm chat (GROUP) sử dụng mảng participantIds thay vì participantId");
        }

        String validatedName = validateGroupNameString(request.name());
        String validatedAvatar = validateGroupAvatarString(request.avatarUrl());
        List<UUID> inviteeIds = sanitizeInviteeIds(currentUser.userId(), request.participantIds(), false);

        if (!inviteeIds.isEmpty()) {
            verifyAllAcceptedActiveFriends(currentUser.userId(), inviteeIds);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ConversationEntity groupConv = new ConversationEntity(
                UUID.randomUUID(),
                ConversationType.GROUP.name(),
                validatedName,
                validatedAvatar,
                currentUser.userId(),
                null,
                now
        );
        conversationRepository.saveAndFlush(groupConv);

        List<ConversationParticipantEntity> participants = new ArrayList<>(1 + inviteeIds.size());
        participants.add(new ConversationParticipantEntity(
                groupConv.getId(),
                currentUser.userId(),
                ConversationRoleCode.OWNER.name(),
                now,
                now
        ));

        int offsetNanos = 1;
        for (UUID friendId : inviteeIds) {
            participants.add(new ConversationParticipantEntity(
                    groupConv.getId(),
                    friendId,
                    ConversationRoleCode.MEMBER.name(),
                    null,
                    now.plusNanos(offsetNanos++)
            ));
        }
        conversationParticipantRepository.saveAllAndFlush(participants);

        ConversationSummaryResponse summary = loadSingleConversationSummary(currentUser.userId(), groupConv.getId());
        return new CreateConversationResult(summary, true);
    }

    private List<UUID> sanitizeInviteeIds(UUID currentUserId, List<UUID> rawIds, boolean requireAtLeastOneOther) {
        if (rawIds == null || rawIds.isEmpty()) {
            if (requireAtLeastOneOther) {
                throw new BadRequestException("Danh sách bạn bè cần mời không được để trống");
            }
            return List.of();
        }
        if (rawIds.size() > MAX_GROUP_INVITE_PER_REQUEST) {
            throw new BadRequestException("Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm chat");
        }

        Set<UUID> deduplicated = new LinkedHashSet<>();
        for (UUID id : rawIds) {
            if (id == null) {
                throw new BadRequestException("Danh sách participantIds không được chứa phần tử null");
            }
            if (!currentUserId.equals(id)) {
                deduplicated.add(id);
            }
        }

        if (deduplicated.size() > MAX_GROUP_INVITE_PER_REQUEST) {
            throw new BadRequestException("Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm chat");
        }
        if (requireAtLeastOneOther && deduplicated.isEmpty()) {
            throw new BadRequestException("Vui lòng chọn ít nhất 1 người bạn khác chính mình để mời vào nhóm chat");
        }
        return new ArrayList<>(deduplicated);
    }

    private void verifyAllAcceptedActiveFriends(UUID currentUserId, List<UUID> inviteeIds) {
        if (inviteeIds.isEmpty()) {
            return;
        }
        List<UUID> validFriendIds = friendshipRepository.findActiveAcceptedSocialFriendIdsIn(currentUserId, inviteeIds);
        if (validFriendIds.size() != inviteeIds.size()) {
            throw new ForbiddenException(
                    "Chỉ được phép mời bạn bè đã kết bạn (ACCEPTED), đang hoạt động và không chặn nhau vào nhóm chat"
            );
        }
    }

    private ConversationSummaryResponse loadSingleConversationSummary(UUID viewerId, UUID conversationId) {
        UserConversationProjection row = conversationRepository.findUserConversationById(viewerId, conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện"));
        List<ConversationSummaryResponse> assembled = assembleConversationSummaries(viewerId, List.of(row));
        return assembled.getFirst();
    }

    private List<ConversationSummaryResponse> assembleConversationSummaries(
            UUID viewerId,
            List<UserConversationProjection> rows
    ) {
        if (rows.isEmpty()) {
            return List.of();
        }

        List<UUID> conversationIds = new ArrayList<>(rows.size());
        for (UserConversationProjection row : rows) {
            conversationIds.add(row.getId());
        }

        // Batch 4 truy vấn gọn cho toàn trang, tuyệt đối 0 N+1 và không nạp JSONB interests (RULE-P01)
        Map<UUID, Long> memberCountMap = new HashMap<>(rows.size());
        for (ConversationMemberCountProjection c :
                conversationParticipantRepository.countMembersByConversationIds(conversationIds)) {
            memberCountMap.put(c.getConversationId(), c.getMemberCount());
        }

        Map<UUID, List<UserSummaryDto>> previewParticipantsMap = new HashMap<>(rows.size());
        for (PreviewParticipantProjection p : conversationParticipantRepository.findPreviewParticipantsByConversationIds(
                conversationIds,
                viewerId,
                PREVIEW_PARTICIPANTS_LIMIT
        )) {
            previewParticipantsMap
                    .computeIfAbsent(p.getConversationId(), k -> new ArrayList<>(PREVIEW_PARTICIPANTS_LIMIT))
                    .add(new UserSummaryDto(p.getUserId(), p.getUsername(), p.getDisplayName(), p.getAvatarUrl()));
        }

        Map<UUID, Long> unreadCountMap = new HashMap<>(rows.size());
        for (UnreadCountProjection u : conversationRepository.countUnreadByConversationIds(viewerId, conversationIds)) {
            unreadCountMap.put(u.getConversationId(), u.getUnreadCount());
        }

        Map<UUID, DirectMessageRowProjection> latestMessageMap = new HashMap<>(rows.size());
        for (DirectMessageRowProjection m :
                directMessageRepository.findLatestMessagesByConversationIds(conversationIds)) {
            latestMessageMap.put(m.getConversationId(), m);
        }

        Set<UUID> blockedUserIds = postCacheService.getBlockedUserIds(viewerId);

        List<ConversationSummaryResponse> responses = new ArrayList<>(rows.size());
        for (UserConversationProjection row : rows) {
            UUID convId = row.getId();
            DirectMessageRowProjection latest = latestMessageMap.get(convId);
            LastMessagePreviewDto previewDto = toLastMessagePreview(viewerId, blockedUserIds, latest);

            responses.add(new ConversationSummaryResponse(
                    convId,
                    row.getType(),
                    row.getName(),
                    row.getAvatarUrl(),
                    row.getMyRoleCode(),
                    memberCountMap.getOrDefault(convId, 0L),
                    previewParticipantsMap.getOrDefault(convId, List.of()),
                    unreadCountMap.getOrDefault(convId, 0L),
                    previewDto,
                    toUtcOffsetDateTime(row.getLastMessageAt()),
                    toUtcOffsetDateTime(row.getCreatedAt())
            ));
        }
        return responses;
    }

    private LastMessagePreviewDto toLastMessagePreview(
            UUID viewerId,
            Set<UUID> blockedUserIds,
            DirectMessageRowProjection row
    ) {
        if (row == null) {
            return null;
        }

        UserSummaryDto sender = new UserSummaryDto(
                row.getSenderId(),
                row.getSenderUsername(),
                row.getSenderDisplayName(),
                row.getSenderAvatarUrl()
        );
        OffsetDateTime createdAt = toUtcOffsetDateTime(row.getCreatedAt());
        boolean senderBlocked = !viewerId.equals(row.getSenderId()) && blockedUserIds.contains(row.getSenderId());

        // 1. Tin nhắn từ người đã chặn / chặn mình -> ẩn cả nội dung lẫn trạng thái ảnh bằng placeholder chặn (RULE-S07)
        if (senderBlocked) {
            return new LastMessagePreviewDto(
                    row.getId(),
                    row.getSenderId(),
                    sender,
                    BLOCKED_MESSAGE_PLACEHOLDER,
                    false,
                    VisibilityStatus.PUBLISHED.name(),
                    createdAt
            );
        }

        String visibility = row.getVisibilityStatus();
        boolean hasMedia = row.getMediaId() != null;

        // 2. Tin nhắn HELD_FOR_REVIEW hoặc HIDDEN -> trả bản tóm tắt redacted, không lộ văn bản gốc hay URL ảnh (RULE-S02)
        if (VisibilityStatus.HELD_FOR_REVIEW.name().equals(visibility)) {
            return new LastMessagePreviewDto(
                    row.getId(),
                    row.getSenderId(),
                    sender,
                    hasMedia ? HELD_IMAGE_PREVIEW_PLACEHOLDER : HELD_TEXT_PREVIEW_PLACEHOLDER,
                    false,
                    visibility,
                    createdAt
            );
        }
        if (!isPubliclyVisibleStatus(visibility)) {
            return new LastMessagePreviewDto(
                    row.getId(),
                    row.getSenderId(),
                    sender,
                    HIDDEN_PREVIEW_PLACEHOLDER,
                    false,
                    visibility,
                    createdAt
            );
        }

        // 3. Tin nhắn công khai (PUBLISHED / PUBLISHED_FLAGGED) -> che từ tục nặng trên DTO bằng ProfanityMasker (RULE-A06)
        String rawBody = row.getBody();
        String previewBody;
        if (rawBody != null && !rawBody.isBlank()) {
            previewBody = truncatePreview(profanityMasker.mask(rawBody.trim()));
        } else if (hasMedia) {
            previewBody = IMAGE_ONLY_PREVIEW_PLACEHOLDER;
        } else {
            previewBody = "";
        }

        return new LastMessagePreviewDto(
                row.getId(),
                row.getSenderId(),
                sender,
                previewBody,
                hasMedia,
                visibility,
                createdAt
        );
    }

    private static ConversationType parseConversationType(String rawType) {
        try {
            return ConversationType.valueOf(rawType.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Loại hội thoại không hợp lệ (chỉ chấp nhận DIRECT hoặc GROUP)");
        }
    }

    private ConversationEntity loadConversationOrThrow(UUID conversationId) {
        return conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện"));
    }

    private static void requireGroupConversation(ConversationEntity conversation, String badRequestMessage) {
        if (!ConversationType.GROUP.name().equals(conversation.getType())) {
            throw new BadRequestException(badRequestMessage);
        }
    }

    private static String validateGroupNameString(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            throw new BadRequestException("Tên nhóm chat không được để trống");
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > 120) {
            throw new BadRequestException("Tên nhóm chat không được vượt quá 120 ký tự");
        }
        if (ProfilePresets.containsForbiddenTerms(trimmed)) {
            throw new BadRequestException("Tên nhóm chat chứa từ ngữ không phù hợp");
        }
        return trimmed;
    }

    private static String validateGroupAvatarString(String rawAvatar) {
        if (rawAvatar == null) {
            return null;
        }
        String trimmed = rawAvatar.trim();
        if (trimmed.isEmpty()) {
            throw new BadRequestException("avatarUrl không được để chuỗi rỗng (gửi null nếu không chọn ảnh nhóm)");
        }
        if (trimmed.length() > 500 || !ProfilePresets.isValidGroupAvatar(trimmed)) {
            throw new BadRequestException("Ảnh đại diện nhóm chat phải thuộc danh mục groupAvatars preset an toàn");
        }
        return trimmed;
    }

    private static String parseRequiredGroupName(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            throw new BadRequestException("Tên nhóm chat không được để trống và phải là chuỗi ký tự");
        }
        return validateGroupNameString(node.asText());
    }

    private static String parseGroupAvatar(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new BadRequestException("avatarUrl phải là chuỗi ký tự hoặc null");
        }
        return validateGroupAvatarString(node.asText());
    }

    private static Optional<ConversationParticipantEntity> findParticipantInList(
            List<ConversationParticipantEntity> participants,
            UUID targetUserId
    ) {
        for (ConversationParticipantEntity p : participants) {
            if (p.getId().getUserId().equals(targetUserId)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    private static boolean isPubliclyVisibleStatus(String visibilityStatus) {
        return VisibilityStatus.PUBLISHED.name().equals(visibilityStatus)
                || VisibilityStatus.PUBLISHED_FLAGGED.name().equals(visibilityStatus);
    }

    private static String truncatePreview(String text) {
        if (text == null || text.length() <= PREVIEW_BODY_MAX_LENGTH) {
            return text;
        }
        return text.substring(0, PREVIEW_BODY_MAX_LENGTH - 1) + "…";
    }

    private static String escapeLikePattern(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
