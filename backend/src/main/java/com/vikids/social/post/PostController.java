package com.vikids.social.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.post.PostDtos.CreatePostRequest;
import com.vikids.social.post.PostDtos.PostLikeResponse;
import com.vikids.social.post.PostDtos.PostResponse;
import com.vikids.social.post.PostDtos.PostViewResponse;
import com.vikids.social.post.PostDtos.UpdatePostRequest;
import com.vikids.social.post.PostService.CreatePostResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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

@Tag(name = "Posts & Feed", description = "Bảng tin, bài viết trang cá nhân, tạo/sửa/xóa/chia sẻ, lượt xem và thả tim bài viết")
@RestController
@RequestMapping("/api/v1")
public class PostController {

    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";

    private final PostService postService;

    public PostController(PostService postService) {
        this.postService = postService;
    }

    @Operation(
            summary = "Lấy bảng tin công khai (Feed) theo tab=all|friends và tìm kiếm từ khóa q",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Ẩn bài nhóm PRIVATE với người không phải thành viên APPROVED, ẩn nhóm SUSPENDED và ẩn 2 chiều BLOCKED."
    )
    @GetMapping("/feed")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'FEED', 'READ')")
    public ResponseEntity<PageResponse<PostResponse>> getFeed(
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @RequestParam(name = "tab", defaultValue = "all") String tab,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(postService.getFeed(viewer, tab, q, page, size));
    }

    @Operation(
            summary = "Lấy danh sách bài viết trên trang cá nhân của người dùng theo username",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Tuân thủ RBAC nhóm PRIVATE/SUSPENDED và ẩn 2 chiều BLOCKED; chính tác giả thấy thêm bài đang HELD_FOR_REVIEW/HIDDEN của mình."
    )
    @GetMapping("/users/{username}/posts")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'POST', 'READ')")
    public ResponseEntity<PageResponse<PostResponse>> getUserPosts(
            @PathVariable String username,
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(postService.getUserPosts(username, viewer, page, size));
    }

    @Operation(
            summary = "Xem chi tiết bài viết",
            description = "Hỗ trợ Guest và USER (MODERATOR/ADMIN nhận 403). Ẩn bài chưa công khai với người ngoài, kiểm tra thành viên APPROVED cho nhóm PRIVATE và ẩn 2 chiều BLOCKED."
    )
    @GetMapping("/posts/{postId}")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'POST', 'READ')")
    public ResponseEntity<PostResponse> getPostById(
            @PathVariable UUID postId,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return ResponseEntity.ok(postService.getPostById(postId, viewer));
    }

    @Operation(
            summary = "Ghi nhận lượt xem bài viết (khử trùng 15 phút chống spam F5)",
            description = "Kiểm tra RBAC giống GET /posts/{postId}, chỉ tăng lượt xem cho bài PUBLISHED/PUBLISHED_FLAGGED."
    )
    @PostMapping("/posts/{postId}/view")
    @PreAuthorize("@permissionGuard.isGuestOrHasRoleAndPermission('USER', 'POST', 'READ')")
    public ResponseEntity<PostViewResponse> recordPostView(
            @PathVariable UUID postId,
            @AuthenticationPrincipal AuthenticatedUser viewer,
            HttpServletRequest request
    ) {
        return ResponseEntity.ok(postService.recordPostView(postId, viewer, request.getRemoteAddr()));
    }

    @Operation(
            summary = "Tạo bài viết mới, bài trong nhóm cộng đồng hoặc bài chia sẻ (100% Publish-First)",
            description = "Hỗ trợ header Idempotency-Key (UUID, <= 64 ký tự). Bắt buộc có ít nhất một trong body, mediaIds (tối đa 4 ảnh) hoặc sharedPostId.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = CreatePostRequest.class),
                            examples = @ExampleObject(
                                    name = "CreatePostSample",
                                    value = """
                                            {
                                              "body": "Hôm nay trời đẹp quá mọi người ơi!",
                                              "mediaIds": [],
                                              "sharedPostId": null,
                                              "groupId": null
                                            }
                                            """
                            )
                    )
            )
    )
    @PostMapping("/posts")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'POST', 'CREATE')")
    public ResponseEntity<PostResponse> createPost(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Parameter(description = "Khóa chống tạo trùng định dạng UUID (tối đa 64 ký tự)")
            @RequestHeader(name = HEADER_IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestBody JsonNode rawPayload
    ) {
        CreatePostResult result = postService.createPost(currentUser, idempotencyKey, rawPayload);
        if (result.replayed()) {
            return ResponseEntity.ok()
                    .header(HEADER_IDEMPOTENCY_REPLAYED, "true")
                    .body(result.post());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(result.post());
    }

    @Operation(
            summary = "Chỉnh sửa nội dung bài viết của chính tác giả",
            description = "Chỉ cho phép khi bài viết đang PUBLISHED hoặc PUBLISHED_FLAGGED; cấm sửa khi HELD_FOR_REVIEW, HIDDEN hoặc DELETED_BY_AUTHOR."
    )
    @PatchMapping("/posts/{postId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'POST', 'UPDATE')")
    public ResponseEntity<PostResponse> updatePost(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID postId,
            @Valid @RequestBody UpdatePostRequest request
    ) {
        return ResponseEntity.ok(postService.updatePost(currentUser, postId, request));
    }

    @Operation(
            summary = "Xóa mềm bài viết (Tác giả) hoặc ẩn bài vi phạm nội quy trong nhóm (Chủ nhóm)",
            description = "Tác giả xóa mềm sang DELETED_BY_AUTHOR (cấm xóa khi đang HELD_FOR_REVIEW/HIDDEN); Chủ nhóm có quyền GROUP_POST:DELETE_ANY đặt HIDDEN và nhả moderation_claims."
    )
    @DeleteMapping("/posts/{postId}")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'POST', 'DELETE')")
    public ResponseEntity<Void> deletePost(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID postId
    ) {
        postService.deletePost(currentUser, postId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Thả tim bài viết (idempotent)")
    @PostMapping("/posts/{postId}/like")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'POST', 'UPDATE')")
    public ResponseEntity<PostLikeResponse> likePost(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID postId
    ) {
        return ResponseEntity.ok(postService.likePost(currentUser, postId));
    }

    @Operation(summary = "Bỏ thả tim bài viết (idempotent)")
    @DeleteMapping("/posts/{postId}/like")
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'POST', 'UPDATE')")
    public ResponseEntity<PostLikeResponse> unlikePost(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @PathVariable UUID postId
    ) {
        return ResponseEntity.ok(postService.unlikePost(currentUser, postId));
    }
}
