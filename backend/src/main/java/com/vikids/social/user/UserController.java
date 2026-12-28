package com.vikids.social.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.user.UserDtos.PresetsResponse;
import com.vikids.social.user.UserDtos.UserProfileResponse;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import org.springframework.http.CacheControl;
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

@RestController
@RequestMapping("/api/v1")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/presets")
    public ResponseEntity<PresetsResponse> getPresets() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(3600, TimeUnit.SECONDS).cachePublic())
                .body(userService.getPresets());
    }

    @PatchMapping("/users/me")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'PROFILE', 'UPDATE')")
    public ResponseEntity<UserProfileResponse> updateMyProfile(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @RequestBody JsonNode payload
    ) {
        return ResponseEntity.ok(userService.updateMyProfile(currentUser, payload));
    }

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

    @GetMapping("/users/{username}")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'PROFILE', 'READ')")
    public ResponseEntity<UserProfileResponse> getPublicProfile(
            @PathVariable String username,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return ResponseEntity.ok(userService.getPublicProfile(username, viewer));
    }
}
