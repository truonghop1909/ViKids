package com.vikids.social.group.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.group.dto.GroupDtos.CreateGroupRequest;
import com.vikids.social.group.dto.GroupDtos.GroupMemberResponse;
import com.vikids.social.group.dto.GroupDtos.GroupResponse;
import com.vikids.social.group.dto.GroupDtos.InviteGroupMembersRequest;
import com.vikids.social.group.dto.GroupDtos.UpdateGroupRequest;
import com.vikids.social.group.service.GroupService;
import com.vikids.social.post.PostDtos.PostResponse;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Community Groups", description = "Nhóm cộng đồng (PUBLIC / PRIVATE — phân quyền Lớp 3 group_role_permissions)")
@RestController
@RequestMapping("/api/v1/groups")
public class GroupController {

    private final GroupService groupService;

    public GroupController(GroupService groupService) {
        this.groupService = groupService;
    }

    @Operation(
            summary = "Tìm kiếm và khám phá danh sách nhóm cộng đồng đang ACTIVE",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Dùng GIN pg_trgm trên groups(name), ẩn hoàn toàn nhóm SUSPENDED/ARCHIVED; nhóm PRIVATE chỉ trả metadata cơ bản để tìm và xin tham gia."
    )
    @GetMapping
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'GROUP', 'READ')")
    public ResponseEntity<PageResponse<GroupResponse>> listGroups(
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @Parameter(description = "Từ khóa tìm kiếm theo tên nhóm")
            @RequestParam(name = "q", required = false) String q,
            @Parameter(description = "Bộ lọc danh sách: all (tất cả nhóm ACTIVE) hoặc joined (nhóm đã tham gia)")
            @RequestParam(name = "filter", defaultValue = "all") String filter,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(groupService.listGroups(viewer, q, filter, page, size));
    }

    @Operation(
            summary = "Tạo nhóm cộng đồng mới",
            description = "Kiểm duyệt từ cấm cho name & description, validate preset whitelist cho avatarUrl và chế độ PUBLIC|PRIVATE. Người tạo tự động trở thành OWNER (APPROVED)."
    )
    @PostMapping
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'CREATE')")
    public ResponseEntity<GroupResponse> createGroup(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Valid @RequestBody CreateGroupRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(groupService.createGroup(currentUser, request));
    }

    @Operation(
            summary = "Xem chi tiết metadata nhóm cộng đồng",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Trả kèm memberCount (APPROVED), membershipStatus (NONE|PENDING|APPROVED) và myRole (OWNER|MEMBER|null). Ẩn nhóm ARCHIVED/SUSPENDED với Guest và người ngoài (chủ nhóm SUSPENDED vẫn xem được trạng thái để gửi kháng nghị)."
    )
    @GetMapping("/{groupId}")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'GROUP', 'READ')")
    public ResponseEntity<GroupResponse> getGroupDetail(
            @PathVariable UUID groupId,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return ResponseEntity.ok(groupService.getGroupDetail(groupId, viewer));
    }

    @Operation(
            summary = "Cập nhật thông tin hoặc chế độ riêng tư của nhóm cộng đồng (partial update)",
            description = "Kiểm tra phân quyền Lớp 3 GROUP_INFO:UPDATE trên group_role_permissions (fail-closed 403). Chặn 403 nếu nhóm đang SUSPENDED/ARCHIVED. Trường không gửi giữ nguyên; gửi description/avatarUrl: null để xóa. Đổi PRIVATE -> PUBLIC tự động duyệt đơn PENDING; đổi name hoặc privacy tự động evict cache chi tiết bài viết sau commit.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = UpdateGroupRequest.class),
                            examples = @ExampleObject(
                                    name = "UpdateGroupSample",
                                    value = """
                                            {
                                              "name": "Câu lạc bộ Khoa học vui",
                                              "description": "Nơi chia sẻ thí nghiệm khoa học an toàn cho học sinh",
                                              "avatarUrl": "/presets/groups/science-lab.png",
                                              "privacy": "PRIVATE"
                                            }
                                            """
                            )
                    )
            )
    )
    @PatchMapping("/{groupId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'UPDATE')")
    public ResponseEntity<GroupResponse> updateGroup(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId,
            @RequestBody JsonNode payload
    ) {
        return ResponseEntity.ok(groupService.updateGroup(currentUser, groupId, payload));
    }

    @Operation(
            summary = "Tham gia hoặc gửi đơn xin tham gia nhóm cộng đồng",
            description = "Nhóm PUBLIC vào ngay (APPROVED); nhóm PRIVATE tạo đơn chờ duyệt (PENDING). Trả 403 nếu nhóm đang SUSPENDED/ARCHIVED; trả 409 nếu đã tham gia hoặc đang chờ duyệt."
    )
    @PostMapping("/{groupId}/join")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'CREATE')")
    public ResponseEntity<GroupResponse> joinGroup(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId
    ) {
        return ResponseEntity.ok(groupService.joinGroup(currentUser, groupId));
    }

    @Operation(
            summary = "Rời nhóm cộng đồng hoặc hủy đơn xin tham gia đang chờ duyệt",
            description = "Nếu OWNER rời nhóm mà vẫn còn thành viên APPROVED khác, tự động chuyển role_code = 'OWNER' cho thành viên tham gia sớm nhất (ORDER BY joined_at ASC, user_id ASC). Nếu là thành viên APPROVED cuối cùng, chuyển nhóm sang ARCHIVED, dọn đơn PENDING còn sót và evict cache bài viết."
    )
    @DeleteMapping("/{groupId}/leave")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'DELETE')")
    public ResponseEntity<Void> leaveGroup(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId
    ) {
        groupService.leaveGroup(currentUser, groupId);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Phân trang và tìm kiếm thành viên trong nhóm cộng đồng",
            description = "Hỗ trợ status=APPROVED|PENDING và tìm kiếm từ khóa q qua 2 GIN index pg_trgm tách biệt trên username và display_name. Với status=PENDING kiểm tra Lớp 3 GROUP_MEMBER:READ_PENDING; với nhóm PRIVATE kiểm tra Lớp 3 GROUP_MEMBER:READ."
    )
    @GetMapping("/{groupId}/members")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'READ')")
    public ResponseEntity<PageResponse<GroupMemberResponse>> listMembers(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId,
            @Parameter(description = "Trạng thái thành viên: APPROVED (mặc định) hoặc PENDING")
            @RequestParam(name = "status", defaultValue = "APPROVED") String status,
            @Parameter(description = "Từ khóa tìm kiếm theo username hoặc displayName")
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(groupService.listMembers(currentUser, groupId, status, q, page, size));
    }

    @Operation(
            summary = "Mời bạn bè vào nhóm cộng đồng (tối đa 50 người/lượt)",
            description = "Kiểm tra Lớp 3 GROUP_MEMBER:INVITE trên group_role_permissions. Chặn 403 nếu nhóm SUSPENDED/ARCHIVED hoặc có người được mời không phải bạn bè ACCEPTED (hoặc bị BLOCKED). Áp dụng Rate Limit 429."
    )
    @PostMapping("/{groupId}/members")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'CREATE')")
    public ResponseEntity<GroupResponse> inviteMembers(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId,
            @Valid @RequestBody InviteGroupMembersRequest request
    ) {
        return ResponseEntity.ok(groupService.inviteMembers(currentUser, groupId, request));
    }

    @Operation(
            summary = "Duyệt đơn xin tham gia nhóm cộng đồng (PENDING -> APPROVED)",
            description = "Kiểm tra Lớp 3 GROUP_MEMBER:APPROVE trên group_role_permissions. Trả 403 nếu nhóm SUSPENDED/ARCHIVED; trả 404 nếu không có đơn PENDING."
    )
    @PostMapping("/{groupId}/members/{userId}/approve")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'UPDATE')")
    public ResponseEntity<GroupMemberResponse> approveMember(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId,
            @PathVariable UUID userId
    ) {
        return ResponseEntity.ok(groupService.approveMember(currentUser, groupId, userId));
    }

    @Operation(
            summary = "Từ chối đơn PENDING hoặc gỡ thành viên khỏi nhóm cộng đồng",
            description = "Kiểm tra Lớp 3 GROUP_MEMBER:REMOVE trên group_role_permissions. Chặn 403 nếu nhóm SUSPENDED/ARCHIVED; trả 400 nếu tự gỡ chính mình (dùng DELETE /leave)."
    )
    @DeleteMapping("/{groupId}/members/{userId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'GROUP', 'DELETE')")
    public ResponseEntity<Void> removeMember(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID groupId,
            @PathVariable UUID userId
    ) {
        groupService.removeMember(currentUser, groupId, userId);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Bảng tin và tìm kiếm bài viết trong nhóm cộng đồng",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Ẩn hoàn toàn bài viết của nhóm SUSPENDED/ARCHIVED (404); với nhóm PRIVATE bắt buộc kiểm tra Lớp 3 GROUP_POST:READ (403); hỗ trợ tìm kiếm q dùng GIN pg_trgm trên posts(body) và loại trừ chặn 2 chiều BLOCKED."
    )
    @GetMapping("/{groupId}/posts")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'GROUP', 'READ')")
    public ResponseEntity<PageResponse<PostResponse>> listGroupPosts(
            @PathVariable UUID groupId,
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @Parameter(description = "Từ khóa tìm kiếm theo nội dung bài viết trong nhóm")
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(groupService.listGroupPosts(groupId, viewer, q, page, size));
    }
}
