package com.vikids.social.chat.security;

import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.service.ConversationPermissionService;
import com.vikids.social.common.exception.ForbiddenException;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Kiểm tra phân quyền Lớp 3 fail-closed (403 FORBIDDEN) cho Nhóm chat bằng đối chiếu
// (conversation_participants.role_code, function_code, command_code) trên bảng conversation_role_permissions,
// tuyệt đối không hard-code if (role == OWNER) (RULE-S01 / RULE-S07)
@Component
public class ConversationPermissionGuard {

    public static final String FUNC_CHAT_GROUP_MESSAGE = "CHAT_GROUP_MESSAGE";
    public static final String FUNC_CHAT_GROUP_MEMBER = "CHAT_GROUP_MEMBER";
    public static final String FUNC_CHAT_GROUP_INFO = "CHAT_GROUP_INFO";

    public static final String CMD_READ = "READ";
    public static final String CMD_SEND = "SEND";
    public static final String CMD_INVITE = "INVITE";
    public static final String CMD_REMOVE = "REMOVE";
    public static final String CMD_UPDATE = "UPDATE";

    private final ConversationParticipantRepository conversationParticipantRepository;
    private final ConversationPermissionService conversationPermissionService;

    public ConversationPermissionGuard(
            ConversationParticipantRepository conversationParticipantRepository,
            ConversationPermissionService conversationPermissionService
    ) {
        this.conversationParticipantRepository = conversationParticipantRepository;
        this.conversationPermissionService = conversationPermissionService;
    }

    public ConversationParticipantEntity requireParticipant(UUID conversationId, UUID userId) {
        if (conversationId == null || userId == null) {
            throw new ForbiddenException("Bạn không phải thành viên của cuộc trò chuyện này");
        }
        return conversationParticipantRepository.findByIdConversationIdAndIdUserId(conversationId, userId)
                .orElseThrow(() -> new ForbiddenException("Bạn không phải thành viên của cuộc trò chuyện này"));
    }

    public boolean hasPermission(UUID conversationId, UUID userId, String functionCode, String commandCode) {
        if (conversationId == null || userId == null || functionCode == null || commandCode == null) {
            return false;
        }
        Optional<ConversationParticipantEntity> participantOpt =
                conversationParticipantRepository.findByIdConversationIdAndIdUserId(conversationId, userId);
        if (participantOpt.isEmpty()) {
            return false;
        }
        return hasRolePermission(participantOpt.get().getRoleCode(), functionCode, commandCode);
    }

    public boolean hasRolePermission(String roleCode, String functionCode, String commandCode) {
        if (roleCode == null || roleCode.isBlank() || functionCode == null || commandCode == null) {
            return false;
        }
        Set<String> permissions = conversationPermissionService.getPermissionsForRole(roleCode);
        return permissions.contains(functionCode + ":" + commandCode);
    }

    public ConversationParticipantEntity requirePermission(
            UUID conversationId,
            UUID userId,
            String functionCode,
            String commandCode,
            String forbiddenMessage
    ) {
        ConversationParticipantEntity participant = requireParticipant(conversationId, userId);
        return requirePermission(participant, functionCode, commandCode, forbiddenMessage);
    }

    public ConversationParticipantEntity requirePermission(
            ConversationParticipantEntity participant,
            String functionCode,
            String commandCode,
            String forbiddenMessage
    ) {
        if (participant == null || !hasRolePermission(participant.getRoleCode(), functionCode, commandCode)) {
            throw new ForbiddenException(forbiddenMessage);
        }
        return participant;
    }

    // 1. CHAT_GROUP_MESSAGE:READ
    public ConversationParticipantEntity requireCanReadGroupMessages(UUID conversationId, UUID userId) {
        return requireCanReadGroupMessages(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanReadGroupMessages(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_MESSAGE,
                CMD_READ,
                "Bạn không có quyền xem tin nhắn trong nhóm chat này"
        );
    }

    // 2. CHAT_GROUP_MESSAGE:SEND
    public ConversationParticipantEntity requireCanSendGroupMessage(UUID conversationId, UUID userId) {
        return requireCanSendGroupMessage(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanSendGroupMessage(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_MESSAGE,
                CMD_SEND,
                "Bạn không có quyền gửi tin nhắn trong nhóm chat này"
        );
    }

    // 3. CHAT_GROUP_MEMBER:READ
    public ConversationParticipantEntity requireCanReadGroupMembers(UUID conversationId, UUID userId) {
        return requireCanReadGroupMembers(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanReadGroupMembers(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_MEMBER,
                CMD_READ,
                "Bạn không có quyền xem danh sách thành viên nhóm chat này"
        );
    }

    // 4. CHAT_GROUP_MEMBER:INVITE
    public ConversationParticipantEntity requireCanInviteGroupMembers(UUID conversationId, UUID userId) {
        return requireCanInviteGroupMembers(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanInviteGroupMembers(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_MEMBER,
                CMD_INVITE,
                "Bạn không có quyền mời thêm thành viên vào nhóm chat này"
        );
    }

    // 5. CHAT_GROUP_MEMBER:REMOVE
    public ConversationParticipantEntity requireCanRemoveGroupMember(UUID conversationId, UUID userId) {
        return requireCanRemoveGroupMember(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanRemoveGroupMember(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_MEMBER,
                CMD_REMOVE,
                "Chỉ người có quyền quản lý thành viên mới được gỡ thành viên khỏi nhóm chat"
        );
    }

    // 6. CHAT_GROUP_INFO:UPDATE
    public ConversationParticipantEntity requireCanUpdateGroupInfo(UUID conversationId, UUID userId) {
        return requireCanUpdateGroupInfo(requireParticipant(conversationId, userId));
    }

    public ConversationParticipantEntity requireCanUpdateGroupInfo(ConversationParticipantEntity participant) {
        return requirePermission(
                participant,
                FUNC_CHAT_GROUP_INFO,
                CMD_UPDATE,
                "Bạn không có quyền chỉnh sửa thông tin nhóm chat này"
        );
    }
}
