package com.vikids.social.chat.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.chat.dto.ChatDtos.ConversationMemberResponse;
import com.vikids.social.chat.dto.ChatDtos.ConversationSummaryResponse;
import com.vikids.social.chat.dto.ChatDtos.CreateConversationRequest;
import com.vikids.social.chat.dto.ChatDtos.DirectMessageResponse;
import com.vikids.social.chat.dto.ChatDtos.InviteConversationMembersRequest;
import com.vikids.social.chat.dto.ChatDtos.MarkConversationReadResponse;
import com.vikids.social.chat.dto.ChatDtos.SendMessageRequest;
import com.vikids.social.chat.dto.ChatDtos.UpdateConversationRequest;
import com.vikids.social.chat.service.ChatService;
import com.vikids.social.chat.service.ChatService.CreateConversationResult;
import com.vikids.social.chat.service.ChatService.SendMessageResult;
import com.vikids.social.common.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Chat & Conversations", description = "Nhắn tin 1–1 (DIRECT) và Nhóm chat (GROUP — phân quyền Lớp 3)")
@RestController
@RequestMapping("/api/v1/conversations")
public class ChatController {

    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @Operation(
            summary = "Lấy danh sách hội thoại (DIRECT & GROUP) của người dùng hiện tại",
            description = "Sắp theo COALESCE(lastMessageAt, createdAt) DESC. Chỉ trả memberCount, tối đa 4 previewParticipants, unreadCount và lastMessagePreview (không cache danh sách hội thoại theo RULE-S07)."
    )
    @GetMapping
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'READ')")
    public ResponseEntity<PageResponse<ConversationSummaryResponse>> listConversations(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(chatService.listConversations(currentUser, page, size));
    }

    @Operation(
            summary = "Mở hội thoại 1–1 (DIRECT) hoặc tạo Nhóm chat mới (GROUP)",
            description = "Stranger DM Protection: chỉ cho phép mở DIRECT hoặc mời vào GROUP đối với bạn bè ACCEPTED không BLOCKED (403). Phòng DIRECT đã tồn tại trả 200 OK; phòng tạo mới trả 201 Created."
    )
    @PostMapping
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'CREATE')")
    public ResponseEntity<ConversationSummaryResponse> createConversation(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Valid @RequestBody CreateConversationRequest request
    ) {
        CreateConversationResult result = chatService.createConversation(currentUser, request);
        if (result.created()) {
            return ResponseEntity.status(HttpStatus.CREATED).body(result.conversation());
        }
        return ResponseEntity.ok(result.conversation());
    }

    @Operation(
            summary = "Phân trang và tìm kiếm danh sách thành viên trong hội thoại",
            description = "Với GROUP kiểm tra quyền Lớp 3 CHAT_GROUP_MEMBER:READ. Hỗ trợ tìm kiếm từ khóa q qua 2 GIN index pg_trgm tách biệt trên username và display_name."
    )
    @GetMapping("/{conversationId}/members")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'READ')")
    public ResponseEntity<PageResponse<ConversationMemberResponse>> listMembers(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @Parameter(description = "Từ khóa tìm kiếm theo username hoặc displayName")
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(chatService.listMembers(currentUser, conversationId, q, page, size));
    }

    @Operation(
            summary = "Cập nhật tên hoặc ảnh đại diện preset của Nhóm chat (partial update)",
            description = "Chỉ áp dụng cho GROUP; kiểm tra quyền Lớp 3 CHAT_GROUP_INFO:UPDATE trong conversation_role_permissions. Trường không gửi giữ nguyên; gửi avatarUrl: null để gỡ ảnh nhóm.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = UpdateConversationRequest.class),
                            examples = @ExampleObject(
                                    name = "UpdateGroupConversationSample",
                                    value = """
                                            {
                                              "name": "Nhóm Học Toán Lớp 5A",
                                              "avatarUrl": "/presets/groups/science-lab.png"
                                            }
                                            """
                            )
                    )
            )
    )
    @PatchMapping("/{conversationId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'UPDATE')")
    public ResponseEntity<ConversationSummaryResponse> updateGroupConversation(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @RequestBody JsonNode payload
    ) {
        return ResponseEntity.ok(chatService.updateGroupConversation(currentUser, conversationId, payload));
    }

    @Operation(
            summary = "Mời thêm bạn bè vào Nhóm chat (tối đa 50 người/lượt)",
            description = "Chỉ áp dụng cho GROUP; kiểm tra quyền Lớp 3 CHAT_GROUP_MEMBER:INVITE. Mọi người được mời phải là bạn bè ACCEPTED không BLOCKED."
    )
    @PostMapping("/{conversationId}/members")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'CREATE')")
    public ResponseEntity<ConversationSummaryResponse> inviteGroupMembers(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @Valid @RequestBody InviteConversationMembersRequest request
    ) {
        return ResponseEntity.ok(chatService.inviteGroupMembers(currentUser, conversationId, request));
    }

    @Operation(
            summary = "Tự rời Nhóm chat hoặc Chủ nhóm gỡ thành viên khác",
            description = "Khi OWNER rời nhóm mà vẫn còn thành viên khác, hệ thống tự động chuyển role_code = 'OWNER' cho thành viên tham gia sớm nhất (ORDER BY joined_at ASC). Khi gỡ người khác, kiểm tra quyền Lớp 3 CHAT_GROUP_MEMBER:REMOVE."
    )
    @DeleteMapping("/{conversationId}/members/{userId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'DELETE')")
    public ResponseEntity<Void> leaveOrRemoveGroupMember(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @PathVariable UUID userId
    ) {
        chatService.leaveOrRemoveGroupMember(currentUser, conversationId, userId);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Tải lịch sử tin nhắn trong hội thoại (DIRECT & GROUP)",
            description = "Với GROUP kiểm tra quyền Lớp 3 CHAT_GROUP_MESSAGE:READ. Trả redacted shell cho tin HELD_FOR_REVIEW/HIDDEN, placeholder chặn 2 chiều trong GROUP, và áp dụng ProfanityMasker ở tầng DTO (không cache nội dung chat theo RULE-S07)."
    )
    @GetMapping("/{conversationId}/messages")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'READ')")
    public ResponseEntity<PageResponse<DirectMessageResponse>> listMessages(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "30") int size
    ) {
        return ResponseEntity.ok(chatService.listMessages(currentUser, conversationId, page, size));
    }

    @Operation(
            summary = "Gửi tin nhắn văn bản và/hoặc ảnh vào hội thoại (100% Publish-First)",
            description = "Hỗ trợ header Idempotency-Key (UUID <= 64 ký tự). Tin thuần văn bản không tạo moderation_jobs (Zero-Human-Eyes); tin có mediaId tự tạo moderation_jobs (DIRECT_MESSAGE, QUEUED) trong cùng @Transactional và bắn sự kiện realtime @Async sau AFTER_COMMIT.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = SendMessageRequest.class),
                            examples = @ExampleObject(
                                    name = "SendMessageSample",
                                    value = """
                                            {
                                              "body": "Xem tranh mình mới vẽ nè!",
                                              "mediaId": null
                                            }
                                            """
                            )
                    )
            )
    )
    @PostMapping("/{conversationId}/messages")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'CREATE')")
    public ResponseEntity<DirectMessageResponse> sendMessage(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId,
            @Parameter(description = "Khóa chống gửi trùng định dạng UUID (tối đa 64 ký tự)")
            @RequestHeader(name = HEADER_IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestBody JsonNode rawPayload
    ) {
        SendMessageResult result = chatService.sendMessage(currentUser, conversationId, idempotencyKey, rawPayload);
        if (result.replayed()) {
            return ResponseEntity.ok()
                    .header(HEADER_IDEMPOTENCY_REPLAYED, "true")
                    .body(result.message());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(result.message());
    }

    @Operation(
            summary = "Đánh dấu đã đọc tin nhắn mới nhất trong hội thoại",
            description = "Cập nhật conversation_participants.last_read_at cho thành viên hiện tại."
    )
    @PostMapping("/{conversationId}/read")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'CHAT', 'UPDATE')")
    public ResponseEntity<MarkConversationReadResponse> markConversationRead(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID conversationId
    ) {
        return ResponseEntity.ok(chatService.markConversationRead(currentUser, conversationId));
    }
}
