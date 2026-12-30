package com.vikids.social.post;

import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.post.PostDtos.PostMediaDto;
import com.vikids.social.post.PostRepository.PostSummaryProjection;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

// Tách bean riêng cho @Cacheable/@CacheEvict đi qua Spring AOP proxy (tránh self-invocation - RULE-P01).
// Tuyệt đối KHÔNG cache bài viết thuộc nhóm PRIVATE, nhóm không ACTIVE hoặc bài chưa công khai (RULE-S02).
@Service
public class PostCacheService {

    public record PublicPostSnapshot(
            UUID id,
            UUID authorId,
            String authorUsername,
            String authorDisplayName,
            String authorAvatarUrl,
            String authorStatus,
            UUID sharedPostId,
            UUID groupId,
            String groupName,
            String groupPrivacy,
            String groupStatus,
            String rawBody,
            int contentRevision,
            int decisionVersion,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            long viewCount,
            long likeCount,
            long commentCount,
            long shareCount,
            List<PostMediaDto> media,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        // Chỉ cho phép lưu vào cache postDetails khi là bài công khai ngoài nhóm hoặc nhóm PUBLIC đang ACTIVE
        public boolean cacheablePublic() {
            boolean publicVisibility = VisibilityStatus.PUBLISHED.name().equals(visibilityStatus)
                    || VisibilityStatus.PUBLISHED_FLAGGED.name().equals(visibilityStatus);
            boolean activeAuthor = UserStatus.ACTIVE.name().equals(authorStatus);
            boolean publicScope = groupId == null
                    || (GroupStatus.ACTIVE.name().equals(groupStatus)
                            && GroupPrivacy.PUBLIC.name().equals(groupPrivacy));
            return publicVisibility && activeAuthor && publicScope;
        }
    }

    private final PostRepository postRepository;
    private final PostLikeRepository postLikeRepository;
    private final MediaFileRepository mediaFileRepository;

    public PostCacheService(
            PostRepository postRepository,
            PostLikeRepository postLikeRepository,
            MediaFileRepository mediaFileRepository
    ) {
        this.postRepository = postRepository;
        this.postLikeRepository = postLikeRepository;
        this.mediaFileRepository = mediaFileRepository;
    }

    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = CacheConfig.CACHE_POST_DETAILS,
            key = "#postId",
            unless = "#result == null || !#result.cacheablePublic()"
    )
    public PublicPostSnapshot getPostSnapshot(UUID postId) {
        PostSummaryProjection row = postRepository.findProjectionById(postId).orElse(null);
        if (row == null) {
            return null;
        }

        List<PostMediaDto> media = mediaFileRepository.findByPostIdOrderByCreatedAtAsc(postId).stream()
                .map(PostCacheService::toMediaDto)
                .toList();
        long likeCount = postLikeRepository.countByIdPostId(postId);
        long commentCount = postRepository.countVisibleCommentsByPostId(postId);
        long shareCount = postRepository.countVisibleSharesByPostId(postId);

        return new PublicPostSnapshot(
                row.getId(),
                row.getAuthorId(),
                row.getAuthorUsername(),
                row.getAuthorDisplayName(),
                row.getAuthorAvatarUrl(),
                row.getAuthorStatus(),
                row.getSharedPostId(),
                row.getGroupId(),
                row.getGroupName(),
                row.getGroupPrivacy(),
                row.getGroupStatus(),
                row.getBody(),
                row.getContentRevision(),
                row.getDecisionVersion(),
                row.getVisibilityStatus(),
                row.getReviewStatus(),
                row.getRiskTier(),
                row.getViewCount(),
                likeCount,
                commentCount,
                shareCount,
                media,
                toUtcOffsetDateTime(row.getCreatedAt()),
                toUtcOffsetDateTime(row.getUpdatedAt())
        );
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_POST_DETAILS, key = "#postId")
    public void evictPostDetails(UUID postId) {
        // Evict ngay khi sửa/xóa/ẩn/like/tăng view (RULE-P01)
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_POST_DETAILS, allEntries = true)
    public void evictAllPostDetails() {
        // Dùng khi nhóm đổi privacy PUBLIC -> PRIVATE hoặc bị SUSPENDED (P2-14 / Chặng 5)
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_FRIEND_IDS, key = "#userId")
    public Set<UUID> getFriendIds(UUID userId) {
        if (userId == null) {
            return Set.of();
        }
        return Set.copyOf(postRepository.findRelatedUserIdsByFriendshipStatus(userId, "ACCEPTED"));
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_FRIEND_IDS, key = "#userId")
    public void evictFriendIds(UUID userId) {
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_BLOCKED_USER_IDS, key = "#userId")
    public Set<UUID> getBlockedUserIds(UUID userId) {
        if (userId == null) {
            return Set.of();
        }
        return Set.copyOf(postRepository.findRelatedUserIdsByFriendshipStatus(userId, "BLOCKED"));
    }

    @CacheEvict(cacheNames = CacheConfig.CACHE_BLOCKED_USER_IDS, key = "#userId")
    public void evictBlockedUserIds(UUID userId) {
    }

    private static PostMediaDto toMediaDto(MediaFileEntity file) {
        return new PostMediaDto(
                file.getId(),
                file.getMediaType(),
                file.getMimeType(),
                "/api/v1/media/" + file.getId()
        );
    }
}
