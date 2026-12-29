package com.vikids.social.friendship;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.friendship.FriendshipDtos.FriendshipItemDto;
import com.vikids.social.friendship.FriendshipDtos.SendFriendRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Friends & Block", description = "Danh sách bạn bè, lời mời kết bạn và chặn/bỏ chặn người dùng")
@RestController
@RequestMapping("/api/v1")
public class FriendshipController {

    private final FriendshipService friendshipService;

    public FriendshipController(FriendshipService friendshipService) {
        this.friendshipService = friendshipService;
    }

    @Operation(
            summary = "Lấy danh sách bạn bè, lời mời đến/đi hoặc danh sách người đã chặn",
            description = "Hỗ trợ status=ACCEPTED|PENDING_INCOMING|PENDING_OUTGOING|BLOCKED (mặc định ACCEPTED). Với BLOCKED chỉ trả các tài khoản do chính người gọi chặn."
    )
    @GetMapping("/friends")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'READ')")
    public ResponseEntity<PageResponse<FriendshipItemDto>> listFriendships(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Parameter(description = "ACCEPTED | PENDING_INCOMING | PENDING_OUTGOING | BLOCKED")
            @RequestParam(name = "status", defaultValue = "ACCEPTED") String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(friendshipService.listFriendships(currentUser, status, page, size));
    }

    @Operation(
            summary = "Gửi lời mời kết bạn tới một tài khoản USER đang ACTIVE",
            description = "Chặn tự kết bạn (400), chặn khi đang BLOCKED 2 chiều (403), chặn trùng khi đã PENDING hoặc ACCEPTED (409)."
    )
    @PostMapping("/friends/requests")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'CREATE')")
    public ResponseEntity<FriendshipItemDto> sendFriendRequest(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Valid @RequestBody SendFriendRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(friendshipService.sendFriendRequest(currentUser, request));
    }

    @Operation(
            summary = "Chấp nhận lời mời kết bạn đến từ targetUserId",
            description = "Chỉ người nhận lời mời (requester_id == targetUserId) mới được chấp nhận; tự động evict cache friendIds cho cả 2 phía sau commit."
    )
    @PostMapping("/friends/requests/{targetUserId}/accept")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'UPDATE')")
    public ResponseEntity<FriendshipItemDto> acceptFriendRequest(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID targetUserId
    ) {
        return ResponseEntity.ok(friendshipService.acceptFriendRequest(currentUser, targetUserId));
    }

    @Operation(
            summary = "Từ chối lời mời đến, hủy lời mời đi hoặc hủy kết bạn",
            description = "Tuyệt đối không xóa bản ghi đang ở trạng thái BLOCKED; evict cache friendIds của cả 2 phía sau commit khi hủy kết bạn."
    )
    @DeleteMapping("/friends/{targetUserId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'DELETE')")
    public ResponseEntity<Void> removeFriendshipOrRequest(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID targetUserId
    ) {
        friendshipService.removeFriendshipOrRequest(currentUser, targetUserId);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Chặn người dùng (chấm dứt quan hệ bạn bè/lời mời hiện có nếu có)",
            description = "UPSERT nguyên tử theo cặp (user_low_id, user_high_id), không ghi đè requester_id nếu đối phương đã chặn trước đó; evict cache blockedUserIds và friendIds cho cả 2 phía sau commit."
    )
    @PostMapping("/users/{targetUserId}/block")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'UPDATE')")
    public ResponseEntity<FriendshipItemDto> blockUser(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID targetUserId
    ) {
        return ResponseEntity.ok(friendshipService.blockUser(currentUser, targetUserId));
    }

    @Operation(
            summary = "Bỏ chặn người dùng đã chặn trước đó",
            description = "Chỉ cho phép chính người đã thực hiện chặn (requester_id == currentUserId) bỏ chặn; evict cache blockedUserIds và friendIds cho cả 2 phía sau commit."
    )
    @DeleteMapping("/users/{targetUserId}/block")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'FRIEND', 'DELETE')")
    public ResponseEntity<Void> unblockUser(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID targetUserId
    ) {
        friendshipService.unblockUser(currentUser, targetUserId);
        return ResponseEntity.noContent().build();
    }
}
