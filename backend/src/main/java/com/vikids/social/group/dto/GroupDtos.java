package com.vikids.social.group.dto;

import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class GroupDtos {

    private GroupDtos() {}

    // =========================================================================
    // Request DTOs (camelCase khớp docs/04 Mục 5.2)
    // =========================================================================

    public record CreateGroupRequest(
            @NotBlank(message = "Tên nhóm cộng đồng không được để trống")
            @Size(max = 120, message = "Tên nhóm cộng đồng không được vượt quá 120 ký tự")
            String name,
            @Size(max = 2000, message = "Mô tả nhóm cộng đồng không được vượt quá 2000 ký tự")
            String description,
            @Size(max = 500, message = "Đường dẫn ảnh đại diện không được vượt quá 500 ký tự")
            String avatarUrl,
            String privacy
    ) {}

    public record UpdateGroupRequest(
            @Size(max = 120, message = "Tên nhóm cộng đồng không được vượt quá 120 ký tự")
            String name,
            @Size(max = 2000, message = "Mô tả nhóm cộng đồng không được vượt quá 2000 ký tự")
            String description,
            @Size(max = 500, message = "Đường dẫn ảnh đại diện không được vượt quá 500 ký tự")
            String avatarUrl,
            String privacy
    ) {}

    public record InviteGroupMembersRequest(
            @NotEmpty(message = "Danh sách bạn bè cần mời không được để trống")
            @Size(max = 50, message = "Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm cộng đồng")
            List<UUID> userIds
    ) {}

    // =========================================================================
    // Response DTOs (camelCase khớp docs/04 Mục 5.2 — giữ nguyên myRole / role)
    // =========================================================================

    public record GroupResponse(
            UUID id,
            String name,
            String description,
            String avatarUrl,
            String privacy,
            String status,
            long memberCount,
            String membershipStatus,
            String myRole,
            UUID createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    // Trường JSON "role" ánh xạ từ group_members.role_code ("OWNER" | "MEMBER") theo docs/04 Mục 5.2
    public record GroupMemberResponse(
            UserSummaryDto user,
            String role,
            String status,
            OffsetDateTime joinedAt
    ) {}
}
