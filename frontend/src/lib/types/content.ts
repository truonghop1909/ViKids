import type { UserSummaryDto } from "./auth";
import type { GroupPrivacy } from "./group";

export type VisibilityStatus =
  | "PENDING_MODERATION"
  | "PUBLISHED"
  | "PUBLISHED_FLAGGED"
  | "HELD_FOR_REVIEW"
  | "HIDDEN"
  | "DELETED_BY_AUTHOR";

export type ReviewStatus =
  | "NOT_REQUIRED"
  | "QUEUED"
  | "UNDER_REVIEW"
  | "APPROVED"
  | "REJECTED"
  | "APPEALED"
  | "RESOLVED";

export type RiskTier = "LOW" | "REVIEW" | "HIGH" | "CRITICAL" | "UNKNOWN";

export type EntityType =
  | "POST"
  | "COMMENT"
  | "DIRECT_MESSAGE"
  | "USER"
  | "GROUP";

export type AuditEntityType = EntityType | "POLICY" | "SYSTEM";

export type MediaType = "IMAGE";

export interface PostMediaDto {
  id: string;
  mediaType: MediaType;
  mimeType: string;
  url: string;
}

export interface PostGroupSummaryDto {
  id: string;
  name: string;
  privacy: GroupPrivacy;
}

export interface SharedPostDto {
  id: string;
  available: boolean;
  author: UserSummaryDto | null;
  body: string | null;
  group: PostGroupSummaryDto | null;
  media: PostMediaDto[];
  visibilityStatus: VisibilityStatus | null;
  createdAt: string | null;
}

export interface PostResponse {
  id: string;
  author: UserSummaryDto;
  body: string | null;
  rawBody: string | null;
  group: PostGroupSummaryDto | null;
  sharedPost: SharedPostDto | null;
  media: PostMediaDto[];
  contentRevision: number;
  decisionVersion: number;
  visibilityStatus: VisibilityStatus;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier;
  viewCount: number;
  likeCount: number;
  commentCount: number;
  shareCount: number;
  likedByMe: boolean;
  canEdit: boolean;
  canAppeal: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface CreatePostRequest {
  body?: string | null;
  mediaIds?: string[];
  sharedPostId?: string | null;
  groupId?: string | null;
}

export interface UpdatePostRequest {
  body: string;
}

export interface PostViewResponse {
  postId: string;
  viewCount: number;
}

export interface PostLikeResponse {
  postId: string;
  likeCount: number;
  likedByMe: boolean;
}

export interface CommentResponse {
  id: string;
  postId: string;
  parentId: string | null;
  author: UserSummaryDto;
  body: string;
  rawBody: string | null;
  depth: number;
  contentRevision: number;
  decisionVersion: number;
  visibilityStatus: VisibilityStatus;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier;
  likeCount: number;
  likedByMe: boolean;
  canEdit: boolean;
  canAppeal: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface CreateCommentRequest {
  body: string;
  parentId?: string | null;
}

export interface UpdateCommentRequest {
  body: string;
}

export interface CommentLikeResponse {
  commentId: string;
  likeCount: number;
  likedByMe: boolean;
}

export interface MyModerationItemResponse {
  entityType: "POST" | "COMMENT" | "DIRECT_MESSAGE";
  entityId: string;
  postId: string | null;
  groupId: string | null;
  conversationId: string | null;
  contentPreview: string | null;
  visibilityStatus: VisibilityStatus;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier;
  canAppeal: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface MediaUploadResponse {
  id: string;
  mediaType: MediaType;
  mimeType: string;
  fileSizeBytes: number;
  url: string;
  createdAt: string;
}
