package com.vikids.social.moderation.controller;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.moderation.dto.MyModerationDtos.MyModerationItemResponse;
import com.vikids.social.moderation.service.MyModerationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "My Moderation Items", description = "Theo dõi trạng thái kiểm duyệt nội dung cá nhân và khả năng gửi kháng nghị")
@RestController
@RequestMapping("/api/v1")
public class MyModerationController {

    private final MyModerationService myModerationService;

    public MyModerationController(MyModerationService myModerationService) {
        this.myModerationService = myModerationService;
    }

    @Operation(
            summary = "Lấy danh sách nội dung cá nhân đang/đã bị kiểm duyệt (Bài viết, Bình luận, Tin nhắn)",
            description = "Độc quyền USER (APPEAL:READ). Mặc định lọc PUBLISHED_FLAGGED, HELD_FOR_REVIEW, HIDDEN; hỗ trợ lọc theo visibilityStatus (enum VisibilityStatus) và tính canAppeal."
    )
    @GetMapping("/me/moderation-items")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'APPEAL', 'READ')")
    public ResponseEntity<PageResponse<MyModerationItemResponse>> getMyModerationItems(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Parameter(description = "Lọc theo visibilityStatus (ví dụ: HIDDEN hoặc HELD_FOR_REVIEW,HIDDEN)")
            @RequestParam(name = "visibilityStatus", required = false) String visibilityStatus,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(myModerationService.getMyModerationItems(currentUser, visibilityStatus, page, size));
    }
}
