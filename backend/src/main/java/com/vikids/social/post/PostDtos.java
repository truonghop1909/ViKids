package com.vikids.social.post;

import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class PostDtos {

    private PostDtos() {}

    public record CreatePostRequest(
            @Size(max = 5000, message = "Nội dung bài viết không được vượt quá 5000 ký tự")
            String body,
            @Size(max = 4, message = "Mỗi bài viết chỉ được đính kèm tối đa 4 ảnh")
            List<UUID> mediaIds,
            UUID sharedPostId,
            UUID groupId
    ) {}

    public record UpdatePostRequest(
            @Size(max = 5000, message = "Nội dung bài viết không được vượt quá 5000 ký tự")
            String body
    ) {}

    public record PostGroupSummaryDto(
            UUID id,
            String name,
            String privacy
    ) {}

    public record PostMediaDto(
            UUID id,
            String mediaType,
            String mimeType,
            String url
    ) {}

    public record SharedPostDto(
            UUID id,
            boolean available,
            UserSummaryDto author,
            String body,
            PostGroupSummaryDto group,
            List<PostMediaDto> media,
            String visibilityStatus,
            OffsetDateTime createdAt
    ) {
        public static SharedPostDto unavailable(UUID id) {
            return new SharedPostDto(id, false, null, null, null, List.of(), null, null);
        }
    }

    public record PostResponse(
            UUID id,
            UserSummaryDto author,
            String body,
            String rawBody,
            PostGroupSummaryDto group,
            SharedPostDto sharedPost,
            List<PostMediaDto> media,
            int contentRevision,
            int decisionVersion,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            long viewCount,
            long likeCount,
            long commentCount,
            long shareCount,
            boolean likedByMe,
            boolean canEdit,
            boolean canAppeal,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    public record PostViewResponse(
            UUID postId,
            long viewCount
    ) {}

    public record PostLikeResponse(
            UUID postId,
            long likeCount,
            boolean likedByMe
    ) {}
}
