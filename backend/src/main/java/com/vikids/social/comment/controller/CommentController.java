package com.vikids.social.comment.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.comment.dto.CommentDtos.CommentLikeResponse;
import com.vikids.social.comment.dto.CommentDtos.CommentResponse;
import com.vikids.social.comment.dto.CommentDtos.CreateCommentRequest;
import com.vikids.social.comment.dto.CommentDtos.UpdateCommentRequest;
import com.vikids.social.comment.service.CommentService;
import com.vikids.social.comment.service.CommentService.CreateCommentResult;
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

@Tag(name = "Comments", description = "Bình luận đa cấp (tối đa 32 cấp) và thả tim bình luận")
@RestController
@RequestMapping("/api/v1")
public class CommentController {

    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";

    private final CommentService commentService;

    public CommentController(CommentService commentService) {
        this.commentService = commentService;
    }

    @Operation(
            summary = "Lấy danh sách bình luận công khai của bài viết theo thứ tự thời gian",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Kiểm tra RBAC bài viết/nhóm PRIVATE/SUSPENDED, loại trừ bình luận của tài khoản bị BLOCKED 2 chiều và áp dụng ProfanityMasker trên tầng DTO."
    )
    @GetMapping("/posts/{postId}/comments")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'COMMENT', 'READ')")
    public ResponseEntity<PageResponse<CommentResponse>> getPostComments(
            @PathVariable UUID postId,
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "50") int size
    ) {
        return ResponseEntity.ok(commentService.getPostComments(postId, viewer, page, size));
    }

    @Operation(
            summary = "Tạo bình luận hoặc phản hồi mới trên bài viết (100% Publish-First)",
            description = "Hỗ trợ header Idempotency-Key (UUID, <= 64 ký tự) và bình luận đa cấp qua parentId (depth <= 32).",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = CreateCommentRequest.class),
                            examples = @ExampleObject(
                                    name = "CreateCommentSample",
                                    value = """
                                            {
                                              "body": "Bức tranh bạn vẽ đẹp quá!",
                                              "parentId": null
                                            }
                                            """
                            )
                    )
            )
    )
    @PostMapping("/posts/{postId}/comments")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'COMMENT', 'CREATE')")
    public ResponseEntity<CommentResponse> createComment(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID postId,
            @Parameter(description = "Khóa chống tạo trùng định dạng UUID (tối đa 64 ký tự)")
            @RequestHeader(name = HEADER_IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestBody JsonNode rawPayload
    ) {
        CreateCommentResult result = commentService.createComment(currentUser, postId, idempotencyKey, rawPayload);
        if (result.replayed()) {
            return ResponseEntity.ok()
                    .header(HEADER_IDEMPOTENCY_REPLAYED, "true")
                    .body(result.comment());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(result.comment());
    }

    @Operation(
            summary = "Chỉnh sửa nội dung bình luận của chính tác giả",
            description = "Chỉ cho phép khi bình luận đang PUBLISHED hoặc PUBLISHED_FLAGGED; cấm sửa khi HELD_FOR_REVIEW, HIDDEN hoặc DELETED_BY_AUTHOR."
    )
    @PatchMapping("/comments/{commentId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'COMMENT', 'UPDATE')")
    public ResponseEntity<CommentResponse> updateComment(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID commentId,
            @Valid @RequestBody UpdateCommentRequest request
    ) {
        return ResponseEntity.ok(commentService.updateComment(currentUser, commentId, request));
    }

    @Operation(
            summary = "Xóa mềm bình luận (Tác giả) hoặc ẩn bình luận vi phạm nội quy trong nhóm (Chủ nhóm)",
            description = "Tác giả xóa mềm sang DELETED_BY_AUTHOR (cấm xóa khi HELD_FOR_REVIEW/HIDDEN); Chủ nhóm có quyền GROUP_POST:DELETE_ANY đặt HIDDEN và nhả moderation_claims."
    )
    @DeleteMapping("/comments/{commentId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'COMMENT', 'DELETE')")
    public ResponseEntity<Void> deleteComment(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID commentId
    ) {
        commentService.deleteComment(currentUser, commentId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Thả tim bình luận (idempotent)")
    @PostMapping("/comments/{commentId}/like")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'COMMENT', 'UPDATE')")
    public ResponseEntity<CommentLikeResponse> likeComment(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID commentId
    ) {
        return ResponseEntity.ok(commentService.likeComment(currentUser, commentId));
    }

    @Operation(summary = "Bỏ thả tim bình luận (idempotent)")
    @DeleteMapping("/comments/{commentId}/like")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'COMMENT', 'UPDATE')")
    public ResponseEntity<CommentLikeResponse> unlikeComment(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID commentId
    ) {
        return ResponseEntity.ok(commentService.unlikeComment(currentUser, commentId));
    }
}
