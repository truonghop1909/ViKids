package com.vikids.social.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.user.UserDtos.PresetsResponse;
import com.vikids.social.user.UserDtos.UserProfileResponse;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

@Tag(name = "Users & Profiles", description = "Danh mục preset an toàn, hồ sơ cá nhân và tìm kiếm người dùng")
@RestController
@RequestMapping("/api/v1")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @Operation(summary = "Lấy danh mục preset ảnh đại diện, ảnh bìa, ảnh nhóm và sở thích an toàn")
    @SecurityRequirements
    @GetMapping("/presets")
    public ResponseEntity<PresetsResponse> getPresets() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(3600, TimeUnit.SECONDS).cachePublic())
                .body(userService.getPresets());
    }

    @Operation(
            summary = "Cập nhật hồ sơ cá nhân (partial update)",
            description = "Trường không gửi sẽ giữ nguyên; gửi giá trị null để xóa các trường cho phép null.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            examples = @ExampleObject(
                                    name = "UpdateProfileSample",
                                    value = """
                                            {
                                              "displayName": "Minh Anh",
                                              "bio": "Mình thích vẽ tranh và đọc sách",
                                              "gradeLevel": "PRIMARY",
                                              "gender": "FEMALE",
                                              "interests": ["DRAWING", "READING"]
                                            }
                                            """
                            )
                    )
            )
    )
    @PatchMapping("/users/me")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'PROFILE', 'UPDATE')")
    public ResponseEntity<UserProfileResponse> updateMyProfile(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @RequestBody JsonNode payload
    ) {
        return ResponseEntity.ok(userService.updateMyProfile(currentUser, payload));
    }

    @Operation(summary = "Tìm kiếm người dùng theo username hoặc tên hiển thị")
    @GetMapping("/users/search")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'PROFILE', 'READ')")
    public ResponseEntity<PageResponse<UserSummaryDto>> searchUsers(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(userService.searchUsers(currentUser, q, page, size));
    }

    @Operation(
            summary = "Xem hồ sơ công khai của người dùng theo username",
            description = "Hỗ trợ cả Guest (không gửi JWT) lẫn người dùng vai trò USER đã đăng nhập."
    )
    @GetMapping("/users/{username}")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'PROFILE', 'READ')")
    public ResponseEntity<UserProfileResponse> getPublicProfile(
            @PathVariable String username,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return ResponseEntity.ok(userService.getPublicProfile(username, viewer));
    }
}
