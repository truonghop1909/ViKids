import type {
  CommentResponse,
  MyModerationItemResponse,
  PostResponse,
  VisibilityStatus,
} from "@/lib/types/content";
import type { ModerationUpdatedEvent } from "@/lib/types/events";
import type { DirectMessageResponse } from "@/lib/types/social";

export function isVisibilityRestrictedForOthers(
  status: VisibilityStatus
): boolean {
  return (
    status === "HELD_FOR_REVIEW" ||
    status === "HIDDEN" ||
    status === "DELETED_BY_AUTHOR" ||
    status === "PENDING_MODERATION"
  );
}

export function isVisibilityEditable(status: VisibilityStatus): boolean {
  return status === "PUBLISHED" || status === "PUBLISHED_FLAGGED";
}

export function canOwnerAppealAfterEvent(
  event: ModerationUpdatedEvent
): boolean {
  return (
    (event.visibilityStatus === "HIDDEN" ||
      event.visibilityStatus === "HELD_FOR_REVIEW") &&
    event.reviewStatus !== "APPEALED"
  );
}

/**
 * Áp dụng sự kiện SSE moderation.updated cho một bài viết PostResponse.
 * Bỏ qua sự kiện thuộc revision cũ (Stale Revision Guard phía client).
 */
export function applyModerationEventToPost(
  post: PostResponse,
  event: ModerationUpdatedEvent,
  currentUserId: string | null | undefined
): PostResponse {
  if (event.entityType !== "POST" || post.id !== event.entityId) {
    return post;
  }
  if (event.contentRevision < post.contentRevision) {
    return post;
  }

  const isAuthor = Boolean(currentUserId && post.author.id === currentUserId);
  const editable = isVisibilityEditable(event.visibilityStatus);

  return {
    ...post,
    contentRevision: Math.max(post.contentRevision, event.contentRevision),
    visibilityStatus: event.visibilityStatus,
    reviewStatus: event.reviewStatus,
    riskTier: event.riskTier,
    updatedAt: event.updatedAt,
    canEdit: editable && isAuthor,
    canAppeal: isAuthor ? canOwnerAppealAfterEvent(event) : false,
  };
}

/**
 * Ẩn khung nhúng bài gốc (sharedPost) trên bài chia sẻ khi bài gốc vừa chuyển
 * sang trạng thái hạn chế hiển thị qua SSE (RULE-S02).
 * Trả về nguyên tham chiếu post nếu không có thay đổi để tránh re-render thừa.
 */
export function redactSharedPostOnModerationEvent(
  post: PostResponse,
  event: ModerationUpdatedEvent
): PostResponse {
  if (
    event.entityType !== "POST" ||
    !post.sharedPost ||
    post.sharedPost.id !== event.entityId ||
    !isVisibilityRestrictedForOthers(event.visibilityStatus) ||
    !post.sharedPost.available
  ) {
    return post;
  }

  return {
    ...post,
    sharedPost: {
      ...post.sharedPost,
      available: false,
      author: null,
      body: null,
      group: null,
      media: [],
      visibilityStatus: event.visibilityStatus,
      createdAt: null,
    },
  };
}

/**
 * Áp dụng sự kiện SSE moderation.updated cho một bình luận CommentResponse.
 */
export function applyModerationEventToComment(
  comment: CommentResponse,
  event: ModerationUpdatedEvent,
  currentUserId: string | null | undefined
): CommentResponse {
  if (event.entityType !== "COMMENT" || comment.id !== event.entityId) {
    return comment;
  }
  if (event.contentRevision < comment.contentRevision) {
    return comment;
  }

  const isAuthor = Boolean(currentUserId && comment.author.id === currentUserId);
  const editable = isVisibilityEditable(event.visibilityStatus);

  return {
    ...comment,
    contentRevision: Math.max(comment.contentRevision, event.contentRevision),
    visibilityStatus: event.visibilityStatus,
    reviewStatus: event.reviewStatus,
    riskTier: event.riskTier,
    updatedAt: event.updatedAt,
    canEdit: editable && isAuthor,
    canAppeal: isAuthor ? canOwnerAppealAfterEvent(event) : false,
  };
}

/**
 * Áp dụng sự kiện SSE moderation.updated cho một tin nhắn DirectMessageResponse.
 */
export function applyModerationEventToDirectMessage(
  message: DirectMessageResponse,
  event: ModerationUpdatedEvent,
  currentUserId: string | null | undefined
): DirectMessageResponse {
  if (event.entityType !== "DIRECT_MESSAGE" || message.id !== event.entityId) {
    return message;
  }

  const isSender = Boolean(currentUserId && message.senderId === currentUserId);

  return {
    ...message,
    visibilityStatus: event.visibilityStatus,
    riskTier: event.riskTier,
    canAppeal: isSender ? canOwnerAppealAfterEvent(event) : false,
  };
}

/**
 * Áp dụng sự kiện SSE moderation.updated cho một dòng trong trang /me/moderation.
 */
export function applyModerationEventToMyItem(
  item: MyModerationItemResponse,
  event: ModerationUpdatedEvent
): MyModerationItemResponse {
  if (item.entityType !== event.entityType || item.entityId !== event.entityId) {
    return item;
  }

  return {
    ...item,
    visibilityStatus: event.visibilityStatus,
    reviewStatus: event.reviewStatus,
    riskTier: event.riskTier,
    updatedAt: event.updatedAt,
    canAppeal: canOwnerAppealAfterEvent(event),
  };
}
