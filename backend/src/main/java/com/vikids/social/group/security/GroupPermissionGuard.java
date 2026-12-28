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

// Kiểm tra phân quyền Lớp 3 fail-closed (403) cho Nhóm cộng đồng bằng đối chiếu bảng group_role_permissions (cache Spring Cache),
// tuyệt đối không hard-code if (role == OWNER) (RULE-S01)
@Component
public class GroupPermissionGuard {

    public static final String FUNC_GROUP_POST = "GROUP_POST";
    public static final String FUNC_GROUP_MEMBER = "GROUP_MEMBER";
    public static final String FUNC_GROUP_INFO = "GROUP_INFO";
    public static final String FUNC_GROUP_APPEAL = "GROUP_APPEAL";

    public static final String CMD_READ = "READ";
    public static final String CMD_CREATE = "CREATE";
    public static final String CMD_DELETE_ANY = "DELETE_ANY";

    private final GroupMemberRepository groupMemberRepository;
    private final GroupPermissionService groupPermissionService;

    public GroupPermissionGuard(
            GroupMemberRepository groupMemberRepository,
            GroupPermissionService groupPermissionService
    ) {
        this.groupMemberRepository = groupMemberRepository;
        this.groupPermissionService = groupPermissionService;
    }

    public boolean hasApprovedPermission(UUID groupId, UUID userId, String functionCode, String commandCode) {
        if (groupId == null || userId == null || functionCode == null || commandCode == null) {
            return false;
        }
        Optional<GroupMemberEntity> memberOpt = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, userId);
        if (memberOpt.isEmpty()) {
            return false;
        }
        GroupMemberEntity member = memberOpt.get();
        if (!GroupMemberStatus.APPROVED.name().equals(member.getStatus())) {
            return false;
        }
        Set<String> permissions = groupPermissionService.getPermissionsForRole(member.getRoleCode());
        return permissions.contains(functionCode + ":" + commandCode);
    }

    public void requireApprovedPermission(
            UUID groupId,
            UUID userId,
            String functionCode,
            String commandCode,
            String forbiddenMessage
    ) {
        if (!hasApprovedPermission(groupId, userId, functionCode, commandCode)) {
            throw new ForbiddenException(forbiddenMessage);
        }
    }

    public void requireCanReadGroupPosts(UUID groupId, UUID userId) {
        requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_POST,
                CMD_READ,
                "Bạn cần là thành viên được duyệt của nhóm để xem nội dung này"
        );
    }

    public void requireCanCreateGroupPost(UUID groupId, UUID userId) {
        requireApprovedPermission(
                groupId,
                userId,
                FUNC_GROUP_POST,
                CMD_CREATE,
                "Bạn cần là thành viên được duyệt của nhóm để đăng bài"
        );
    }

    public boolean canDeleteAnyGroupPost(UUID groupId, UUID userId) {
        return hasApprovedPermission(groupId, userId, FUNC_GROUP_POST, CMD_DELETE_ANY);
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
