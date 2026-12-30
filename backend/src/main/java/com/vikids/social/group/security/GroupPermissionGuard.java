package com.vikids.social.group.security;

import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.repository.GroupMemberRepository;
import com.vikids.social.group.service.GroupPermissionService;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Kiểm tra phân quyền Lớp 3 fail-closed (403 FORBIDDEN) cho Nhóm cộng đồng bằng đối chiếu
// (group_members.role_code, function_code, command_code) trên bảng group_role_permissions (13 quyền, cache Spring Cache),
// tuyệt đối không hard-code if (role == OWNER) (RULE-S01)
@Component
public class GroupPermissionGuard {

    public static final String FUNC_GROUP_POST = "GROUP_POST";
    public static final String FUNC_GROUP_MEMBER = "GROUP_MEMBER";
    public static final String FUNC_GROUP_INFO = "GROUP_INFO";
    public static final String FUNC_GROUP_APPEAL = "GROUP_APPEAL";

    public static final String CMD_READ = "READ";
    public static final String CMD_READ_PENDING = "READ_PENDING";
    public static final String CMD_CREATE = "CREATE";
    public static final String CMD_DELETE_ANY = "DELETE_ANY";
    public static final String CMD_INVITE = "INVITE";
    public static final String CMD_APPROVE = "APPROVE";
    public static final String CMD_REMOVE = "REMOVE";
    public static final String CMD_UPDATE = "UPDATE";

    private final GroupMemberRepository groupMemberRepository;
    private final GroupPermissionService groupPermissionService;

    public GroupPermissionGuard(
            GroupMemberRepository groupMemberRepository,
            GroupPermissionService groupPermissionService
    ) {
        this.groupMemberRepository = groupMemberRepository;
        this.groupPermissionService = groupPermissionService;
    }

    public GroupMemberEntity requireApprovedMember(UUID groupId, UUID userId) {
        if (groupId == null || userId == null) {
            throw new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm để thực hiện thao tác này");
        }
        GroupMemberEntity member = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, userId)
                .orElseThrow(() -> new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm để thực hiện thao tác này"));
        if (!GroupMemberStatus.APPROVED.name().equals(member.getStatus())) {
            throw new ForbiddenException("Bạn cần là thành viên được duyệt của nhóm để thực hiện thao tác này");
        }
        return member;
    }

    public boolean hasRolePermission(String roleCode, String functionCode, String commandCode) {
        if (roleCode == null || roleCode.isBlank() || functionCode == null || commandCode == null) {
            return false;
        }
        Set<String> permissions = groupPermissionService.getPermissionsForRole(roleCode);
        return permissions.contains(functionCode + ":" + commandCode);
    }

    public boolean hasApprovedPermission(GroupMemberEntity member, String functionCode, String commandCode) {
        if (member == null || !GroupMemberStatus.APPROVED.name().equals(member.getStatus())) {
            return false;
        }
        return hasRolePermission(member.getRoleCode(), functionCode, commandCode);
    }

    public boolean hasApprovedPermission(UUID groupId, UUID userId, String functionCode, String commandCode) {
        if (groupId == null || userId == null || functionCode == null || commandCode == null) {
            return false;
        }
        Optional<GroupMemberEntity> memberOpt = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, userId);
        return memberOpt.filter(member -> hasApprovedPermission(member, functionCode, commandCode)).isPresent();
    }

    public GroupMemberEntity requireApprovedPermission(
            GroupMemberEntity member,
            String functionCode,
            String commandCode,
            String forbiddenMessage
    ) {
        if (!hasApprovedPermission(member, functionCode, commandCode)) {
            throw new ForbiddenException(forbiddenMessage);
        }
        return member;
    }

    public GroupMemberEntity requireApprovedPermission(
            UUID groupId,
            UUID userId,
            String functionCode,
            String commandCode,
            String forbiddenMessage
    ) {
        GroupMemberEntity member = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, userId)
                .orElseThrow(() -> new ForbiddenException(forbiddenMessage));
        return requireApprovedPermission(member, functionCode, commandCode, forbiddenMessage);
    }

    // 1. GROUP_POST:READ (OWNER, MEMBER)
    public GroupMemberEntity requireCanReadGroupPosts(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_POST,
                CMD_READ,
                "Bạn cần là thành viên được duyệt của nhóm để xem nội dung này"
        );
    }

    public GroupMemberEntity requireCanReadGroupPosts(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_POST,
                CMD_READ,
                "Bạn cần là thành viên được duyệt của nhóm để xem nội dung này"
        );
    }

    // 2. GROUP_POST:CREATE (OWNER, MEMBER)
    public GroupMemberEntity requireCanCreateGroupPost(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_POST,
                CMD_CREATE,
                "Bạn cần là thành viên được duyệt của nhóm để đăng bài"
        );
    }

    public GroupMemberEntity requireCanCreateGroupPost(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_POST,
                CMD_CREATE,
                "Bạn cần là thành viên được duyệt của nhóm để đăng bài"
        );
    }

    // 3. GROUP_POST:DELETE_ANY (OWNER)
    public boolean canDeleteAnyGroupPost(UUID groupId, UUID userId) {
        return hasApprovedPermission(groupId, userId, FUNC_GROUP_POST, CMD_DELETE_ANY);
    }

    public boolean canDeleteAnyGroupPost(GroupMemberEntity member) {
        return hasApprovedPermission(member, FUNC_GROUP_POST, CMD_DELETE_ANY);
    }

    // 4. GROUP_MEMBER:READ (OWNER, MEMBER)
    public GroupMemberEntity requireCanReadGroupMembers(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_MEMBER,
                CMD_READ,
                "Bạn cần là thành viên được duyệt của nhóm để xem danh sách thành viên"
        );
    }

    public GroupMemberEntity requireCanReadGroupMembers(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_MEMBER,
                CMD_READ,
                "Bạn cần là thành viên được duyệt của nhóm để xem danh sách thành viên"
        );
    }

    // 5. GROUP_MEMBER:READ_PENDING (OWNER)
    public GroupMemberEntity requireCanReadPendingMembers(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_MEMBER,
                CMD_READ_PENDING,
                "Bạn không có quyền xem danh sách đơn chờ duyệt của nhóm này"
        );
    }

    public GroupMemberEntity requireCanReadPendingMembers(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_MEMBER,
                CMD_READ_PENDING,
                "Bạn không có quyền xem danh sách đơn chờ duyệt của nhóm này"
        );
    }

    // 6. GROUP_MEMBER:INVITE (OWNER)
    public GroupMemberEntity requireCanInviteGroupMembers(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_MEMBER,
                CMD_INVITE,
                "Bạn không có quyền mời thành viên vào nhóm này"
        );
    }

    public GroupMemberEntity requireCanInviteGroupMembers(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_MEMBER,
                CMD_INVITE,
                "Bạn không có quyền mời thành viên vào nhóm này"
        );
    }

    // 7. GROUP_MEMBER:APPROVE (OWNER)
    public GroupMemberEntity requireCanApproveGroupMembers(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_MEMBER,
                CMD_APPROVE,
                "Bạn không có quyền duyệt yêu cầu tham gia nhóm này"
        );
    }

    public GroupMemberEntity requireCanApproveGroupMembers(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_MEMBER,
                CMD_APPROVE,
                "Bạn không có quyền duyệt yêu cầu tham gia nhóm này"
        );
    }

    // 8. GROUP_MEMBER:REMOVE (OWNER)
    public GroupMemberEntity requireCanRemoveGroupMembers(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_MEMBER,
                CMD_REMOVE,
                "Bạn không có quyền gỡ hoặc từ chối thành viên của nhóm này"
        );
    }

    public GroupMemberEntity requireCanRemoveGroupMembers(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_MEMBER,
                CMD_REMOVE,
                "Bạn không có quyền gỡ hoặc từ chối thành viên của nhóm này"
        );
    }

    // 9. GROUP_INFO:UPDATE (OWNER)
    public GroupMemberEntity requireCanUpdateGroupInfo(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_INFO,
                CMD_UPDATE,
                "Bạn không có quyền chỉnh sửa thông tin nhóm cộng đồng này"
        );
    }

    public GroupMemberEntity requireCanUpdateGroupInfo(GroupMemberEntity member) {
        return requireApprovedPermission(
                member,
                FUNC_GROUP_INFO,
                CMD_UPDATE,
                "Bạn không có quyền chỉnh sửa thông tin nhóm cộng đồng này"
        );
    }

    // 10. GROUP_APPEAL:CREATE (OWNER — dùng cho kháng nghị nhóm bị SUSPENDED ở Chặng 5 và cho phép chủ nhóm xem trạng thái SUSPENDED)
    public boolean canAppealGroup(UUID groupId, UUID userId) {
        return hasApprovedPermission(groupId, userId, FUNC_GROUP_APPEAL, CMD_CREATE);
    }

    public boolean canAppealGroup(GroupMemberEntity member) {
        return hasApprovedPermission(member, FUNC_GROUP_APPEAL, CMD_CREATE);
    }

    public GroupMemberEntity requireCanAppealGroup(UUID groupId, UUID userId) {
        return requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_APPEAL,
                CMD_CREATE,
                "Bạn không có quyền gửi kháng nghị cho nhóm cộng đồng này"
        );
    }

    // Batch kiểm tra quyền Lớp 3 cho nhiều nhóm cùng lúc trong 1 truy vấn group_members kết hợp cache group_role_permissions (chống N+1 - RULE-P01)
    public Set<UUID> findGroupIdsWithApprovedPermission(
            Collection<UUID> groupIds,
            UUID userId,
            String functionCode,
            String commandCode
    ) {
        if (groupIds == null || groupIds.isEmpty() || userId == null || functionCode == null || commandCode == null) {
            return Set.of();
        }
        String requiredKey = functionCode + ":" + commandCode;
        List<GroupMemberEntity> memberships = groupMemberRepository.findByIdGroupIdInAndIdUserIdAndStatus(
                groupIds,
                userId,
                GroupMemberStatus.APPROVED.name()
        );
        if (memberships.isEmpty()) {
            return Set.of();
        }
        Set<UUID> allowedGroupIds = new HashSet<>(memberships.size());
        for (GroupMemberEntity member : memberships) {
            Set<String> permissions = groupPermissionService.getPermissionsForRole(member.getRoleCode());
            if (permissions.contains(requiredKey)) {
                allowedGroupIds.add(member.getId().getGroupId());
            }
        }
        return allowedGroupIds;
    }
}
