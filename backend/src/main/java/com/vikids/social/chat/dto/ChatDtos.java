package com.vikids.social.chat.dto;

import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class ChatDtos {

    private ChatDtos() {}

    // =========================================================================
    // Request DTOs (camelCase khớp docs/04 Mục 5.1)
    // =========================================================================

    public record CreateConversationRequest(
            String type,
            UUID participantId,
            @Size(max = 120, message = "Tên nhóm chat không được vượt quá 120 ký tự")
            String name,
            @Size(max = 500, message = "Đường dẫn ảnh đại diện không được vượt quá 500 ký tự")
            String avatarUrl,
            @Size(max = 50, message = "Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm chat")
            List<UUID> participantIds
    ) {}

    public record UpdateConversationRequest(
            @Size(max = 120, message = "Tên nhóm chat không được vượt quá 120 ký tự")
            String name,
            @Size(max = 500, message = "Đường dẫn ảnh đại diện không được vượt quá 500 ký tự")
            String avatarUrl
    ) {}

    public record InviteConversationMembersRequest(
            @NotEmpty(message = "Danh sách bạn bè cần mời không được để trống")
            @Size(max = 50, message = "Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm chat")
            List<UUID> participantIds
    ) {}

    public record SendMessageRequest(
            @Size(max = 2000, message = "Nội dung tin nhắn không được vượt quá 2000 ký tự")
            String body,
            UUID mediaId
    ) {}

    // =========================================================================
    // Response DTOs (camelCase khớp docs/04 Mục 5.1 & Mục 8)
    // =========================================================================

    public record ChatMediaDto(
            UUID id,
            String mediaType,
            String mimeType,
            String url
    ) {}

    public record LastMessagePreviewDto(
            UUID id,
            UUID senderId,
            UserSummaryDto sender,
            String body,
            boolean hasMedia,
            String visibilityStatus,
            OffsetDateTime createdAt
    ) {}

    public record ConversationSummaryResponse(
            UUID id,
            String type,
            String name,
            String avatarUrl,
            String myRole,
            long memberCount,
            List<UserSummaryDto> previewParticipants,
            long unreadCount,
            LastMessagePreviewDto lastMessagePreview,
            OffsetDateTime lastMessageAt,
            OffsetDateTime createdAt
    ) {}

    // Trường JSON "role" ánh xạ từ conversation_participants.role_code ("OWNER" | "MEMBER") theo docs/04 Mục 5.1
    public record ConversationMemberResponse(
            UserSummaryDto user,
            String role,
            OffsetDateTime joinedAt
    ) {}

    // Đồng bộ giữa POST /messages, GET /messages (kèm redacted shell / block placeholder)
    public record DirectMessageResponse(
            UUID id,
            UUID conversationId,
            UUID senderId,
            UserSummaryDto sender,
            String body,
            ChatMediaDto media,
            String visibilityStatus,
            String riskTier,
            boolean canAppeal,
            OffsetDateTime createdAt
    ) {}

    public record MarkConversationReadResponse(
            UUID conversationId,
            OffsetDateTime lastReadAt
    ) {}

    // Payload chuẩn của sự kiện SSE "dm.message_received" (docs/04 Mục 8 — body đã đi qua ProfanityMasker)
    public record DmMessageReceivedSsePayload(
            UUID id,
            UUID conversationId,
            UserSummaryDto sender,
            String body,
            ChatMediaDto media,
            String visibilityStatus,
            OffsetDateTime createdAt
    ) {}

    // Sự kiện nội bộ phát sau khi lưu tin nhắn mới trong DB transaction (không phát lại khi Idempotency-Replayed):
    // mang sẵn payload dm.message_received (body đã qua ProfanityMasker) và danh sách recipientIds đã loại trừ sender + người BLOCKED 2 chiều
    public record DmMessageCreatedEvent(
            List<UUID> recipientIds,
            DmMessageReceivedSsePayload payload
    ) {}
}
