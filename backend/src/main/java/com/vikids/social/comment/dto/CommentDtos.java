package com.vikids.social.comment.dto;

import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class CommentDtos {

    private CommentDtos() {}

    public record CreateCommentRequest(
            @NotBlank(message = "Nội dung bình luận không được để trống")
            @Size(max = 2000, message = "Nội dung bình luận không được vượt quá 2000 ký tự")
            String body,
            UUID parentId
    ) {}

    public record UpdateCommentRequest(
            @NotBlank(message = "Nội dung bình luận không được để trống")
            @Size(max = 2000, message = "Nội dung bình luận không được vượt quá 2000 ký tự")
            String body
    ) {}

    public record CommentResponse(
            UUID id,
            UUID postId,
            UUID parentId,
            UserSummaryDto author,
            String body,
            String rawBody,
            int depth,
            int contentRevision,
            int decisionVersion,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            long likeCount,
            boolean likedByMe,
            boolean canEdit,
            boolean canAppeal,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    public record CommentLikeResponse(
            UUID commentId,
            long likeCount,
            boolean likedByMe
    ) {}
}
