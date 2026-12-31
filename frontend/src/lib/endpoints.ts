import {
  API_V1_BASE,
  apiClient,
  generateUuidV4,
  resolveApiMediaUrl,
} from "@/lib/api-client";
import type {
  AuthResponse,
  ChangePasswordRequest,
  LoginRequest,
  MeResponse,
  MessageResponse,
  PageResponse,
  PresetsResponse,
  RegisterRequest,
  UpdateProfileRequest,
  UserProfileResponse,
  UserSummaryDto,
} from "@/lib/types/auth";
import type {
  CommentLikeResponse,
  CommentResponse,
  CreateCommentRequest,
  CreatePostRequest,
  EntityType,
  MediaUploadResponse,
  MyModerationItemResponse,
  PostLikeResponse,
  PostResponse,
  PostViewResponse,
  RiskTier,
  UpdateCommentRequest,
  UpdatePostRequest,
  VisibilityStatus,
} from "@/lib/types/content";
import type { SseTicketResponse } from "@/lib/types/events";
import type {
  CreateGroupRequest,
  GroupListFilter,
  GroupMemberResponse,
  GroupMemberStatus,
  GroupResponse,
  InviteGroupMembersRequest,
  UpdateGroupRequest,
} from "@/lib/types/group";
import type {
  AppealResponse,
  AppealStatus,
  CreateAppealRequest,
  CreateReportRequest,
  HealthResponse,
  ModerationDecisionRequest,
  ModerationDutyResponse,
  ModerationPreviewRequest,
  ModerationPreviewResponse,
  ModerationQueueItemResponse,
  ModerationQueueStatsResponse,
  ReportResponse,
  ResolveAppealRequest,
} from "@/lib/types/moderation";
import type {
  ConversationMemberResponse,
  ConversationResponse,
  CreateConversationRequest,
  DirectMessageResponse,
  FriendshipItemResponse,
  FriendshipStatus,
  InviteConversationMembersRequest,
  MarkConversationReadResponse,
  SendFriendRequest,
  SendMessageRequest,
  UpdateConversationRequest,
} from "@/lib/types/social";

export interface PaginationParams {
  page?: number;
  size?: number;
}

// =============================================================================
// Health & Dev Preview (docs/04 Mục 2)
// =============================================================================

export const healthApi = {
  getHealth(): Promise<HealthResponse> {
    return apiClient.get<HealthResponse>("/health", { skipAuth: true });
  },
  previewModeration(
    payload: ModerationPreviewRequest
  ): Promise<ModerationPreviewResponse> {
    return apiClient.post<ModerationPreviewResponse>(
      "/moderation/preview",
      payload
    );
  },
};

// =============================================================================
// Auth & Profile (docs/04 Mục 3)
// =============================================================================

export const authApi = {
  register(payload: RegisterRequest): Promise<AuthResponse> {
    return apiClient.post<AuthResponse>("/auth/register", payload, {
      skipAuth: true,
    });
  },
  login(payload: LoginRequest): Promise<AuthResponse> {
    return apiClient.post<AuthResponse>("/auth/login", payload, {
      skipAuth: true,
    });
  },
  logout(tokenOverride?: string | null): Promise<MessageResponse> {
    return apiClient.post<MessageResponse>("/auth/logout", undefined, {
      token: tokenOverride,
    });
  },
  changePassword(payload: ChangePasswordRequest): Promise<MessageResponse> {
    return apiClient.patch<MessageResponse>("/auth/password", payload);
  },
  getMe(tokenOverride?: string | null): Promise<MeResponse> {
    return apiClient.get<MeResponse>("/auth/me", { token: tokenOverride });
  },
};

export const userApi = {
  getPresets(): Promise<PresetsResponse> {
    return apiClient.get<PresetsResponse>("/presets", {
      skipAuth: true,
      cache: "default",
    });
  },
  updateMyProfile(
    payload: UpdateProfileRequest
  ): Promise<UserProfileResponse> {
    return apiClient.patch<UserProfileResponse>("/users/me", payload);
  },
  searchUsers(
    params: PaginationParams & { q?: string }
  ): Promise<PageResponse<UserSummaryDto>> {
    return apiClient.get<PageResponse<UserSummaryDto>>("/users/search", {
      query: { q: params.q, page: params.page ?? 1, size: params.size ?? 20 },
    });
  },
  getPublicProfile(username: string): Promise<UserProfileResponse> {
    return apiClient.get<UserProfileResponse>(
      `/users/${encodeURIComponent(username)}`
    );
  },
  getUserPosts(
    username: string,
    params: PaginationParams = {}
  ): Promise<PageResponse<PostResponse>> {
    return apiClient.get<PageResponse<PostResponse>>(
      `/users/${encodeURIComponent(username)}/posts`,
      {
        query: { page: params.page ?? 1, size: params.size ?? 20 },
      }
    );
  },
};

// =============================================================================
// Feed, Posts, Media & Comments (docs/04 Mục 4)
// =============================================================================

export const feedApi = {
  getFeed(
    params: PaginationParams & { tab?: "all" | "friends"; q?: string } = {}
  ): Promise<PageResponse<PostResponse>> {
    return apiClient.get<PageResponse<PostResponse>>("/feed", {
      query: {
        tab: params.tab ?? "all",
        q: params.q,
        page: params.page ?? 1,
        size: params.size ?? 20,
      },
    });
  },
};

export const postApi = {
  getPostById(postId: string): Promise<PostResponse> {
    return apiClient.get<PostResponse>(`/posts/${encodeURIComponent(postId)}`);
  },
  recordView(postId: string): Promise<PostViewResponse> {
    return apiClient.post<PostViewResponse>(
      `/posts/${encodeURIComponent(postId)}/view`
    );
  },
  createPost(
    payload: CreatePostRequest,
    idempotencyKey?: string
  ): Promise<PostResponse> {
    return apiClient.post<PostResponse>("/posts", payload, {
      idempotencyKey: idempotencyKey?.trim() || generateUuidV4(),
    });
  },
  updatePost(postId: string, payload: UpdatePostRequest): Promise<PostResponse> {
    return apiClient.patch<PostResponse>(
      `/posts/${encodeURIComponent(postId)}`,
      payload
    );
  },
  deletePost(postId: string): Promise<void> {
    return apiClient.delete(`/posts/${encodeURIComponent(postId)}`);
  },
  likePost(postId: string): Promise<PostLikeResponse> {
    return apiClient.post<PostLikeResponse>(
      `/posts/${encodeURIComponent(postId)}/like`
    );
  },
  unlikePost(postId: string): Promise<PostLikeResponse> {
    return apiClient.delete<PostLikeResponse>(
      `/posts/${encodeURIComponent(postId)}/like`
    );
  },
};

export const mediaApi = {
  uploadImage(file: File | Blob, filename?: string): Promise<MediaUploadResponse> {
    const formData = new FormData();
    if (file instanceof File) {
      formData.append("file", file);
    } else {
      formData.append("file", file, filename ?? "upload.jpg");
    }
    return apiClient.upload<MediaUploadResponse>("/media/upload", formData);
  },
  getMediaUrl(mediaIdOrPath: string): string {
    if (mediaIdOrPath.startsWith("/")) {
      return resolveApiMediaUrl(mediaIdOrPath) ?? mediaIdOrPath;
    }
    return `${API_V1_BASE}/media/${encodeURIComponent(mediaIdOrPath)}`;
  },
};

export const commentApi = {
  getPostComments(
    postId: string,
    params: PaginationParams = {}
  ): Promise<PageResponse<CommentResponse>> {
    return apiClient.get<PageResponse<CommentResponse>>(
      `/posts/${encodeURIComponent(postId)}/comments`,
      {
        query: { page: params.page ?? 1, size: params.size ?? 50 },
      }
    );
  },
  createComment(
    postId: string,
    payload: CreateCommentRequest,
    idempotencyKey?: string
  ): Promise<CommentResponse> {
    return apiClient.post<CommentResponse>(
      `/posts/${encodeURIComponent(postId)}/comments`,
      payload,
      { idempotencyKey: idempotencyKey?.trim() || generateUuidV4() }
    );
  },
  updateComment(
    commentId: string,
    payload: UpdateCommentRequest
  ): Promise<CommentResponse> {
    return apiClient.patch<CommentResponse>(
      `/comments/${encodeURIComponent(commentId)}`,
      payload
    );
  },
  deleteComment(commentId: string): Promise<void> {
    return apiClient.delete(`/comments/${encodeURIComponent(commentId)}`);
  },
  likeComment(commentId: string): Promise<CommentLikeResponse> {
    return apiClient.post<CommentLikeResponse>(
      `/comments/${encodeURIComponent(commentId)}/like`
    );
  },
  unlikeComment(commentId: string): Promise<CommentLikeResponse> {
    return apiClient.delete<CommentLikeResponse>(
      `/comments/${encodeURIComponent(commentId)}/like`
    );
  },
};

// =============================================================================
// Friends, Block & Chat 1-1 / GROUP (docs/04 Mục 5.1)
// =============================================================================

export const friendApi = {
  listFriendships(
    params: PaginationParams & { status?: FriendshipStatus } = {}
  ): Promise<PageResponse<FriendshipItemResponse>> {
    return apiClient.get<PageResponse<FriendshipItemResponse>>("/friends", {
      query: {
        status: params.status ?? "ACCEPTED",
        page: params.page ?? 1,
        size: params.size ?? 20,
      },
    });
  },
  sendRequest(payload: SendFriendRequest): Promise<FriendshipItemResponse> {
    return apiClient.post<FriendshipItemResponse>("/friends/requests", payload);
  },
  acceptRequest(targetUserId: string): Promise<FriendshipItemResponse> {
    return apiClient.post<FriendshipItemResponse>(
      `/friends/requests/${encodeURIComponent(targetUserId)}/accept`
    );
  },
  removeFriendshipOrRequest(targetUserId: string): Promise<void> {
    return apiClient.delete(`/friends/${encodeURIComponent(targetUserId)}`);
  },
  blockUser(targetUserId: string): Promise<FriendshipItemResponse> {
    return apiClient.post<FriendshipItemResponse>(
      `/users/${encodeURIComponent(targetUserId)}/block`
    );
  },
  unblockUser(targetUserId: string): Promise<void> {
    return apiClient.delete(`/users/${encodeURIComponent(targetUserId)}/block`);
  },
};

export const chatApi = {
  listConversations(
    params: PaginationParams = {}
  ): Promise<PageResponse<ConversationResponse>> {
    return apiClient.get<PageResponse<ConversationResponse>>("/conversations", {
      query: { page: params.page ?? 1, size: params.size ?? 20 },
    });
  },
  createConversation(
    payload: CreateConversationRequest
  ): Promise<ConversationResponse> {
    return apiClient.post<ConversationResponse>("/conversations", payload);
  },
  listMembers(
    conversationId: string,
    params: PaginationParams & { q?: string } = {}
  ): Promise<PageResponse<ConversationMemberResponse>> {
    return apiClient.get<PageResponse<ConversationMemberResponse>>(
      `/conversations/${encodeURIComponent(conversationId)}/members`,
      {
        query: {
          q: params.q,
          page: params.page ?? 1,
          size: params.size ?? 20,
        },
      }
    );
  },
  updateGroupConversation(
    conversationId: string,
    payload: UpdateConversationRequest
  ): Promise<ConversationResponse> {
    return apiClient.patch<ConversationResponse>(
      `/conversations/${encodeURIComponent(conversationId)}`,
      payload
    );
  },
  inviteGroupMembers(
    conversationId: string,
    payload: InviteConversationMembersRequest
  ): Promise<ConversationResponse> {
    return apiClient.post<ConversationResponse>(
      `/conversations/${encodeURIComponent(conversationId)}/members`,
      payload
    );
  },
  leaveOrRemoveGroupMember(
    conversationId: string,
    userId: string
  ): Promise<void> {
    return apiClient.delete(
      `/conversations/${encodeURIComponent(conversationId)}/members/${encodeURIComponent(userId)}`
    );
  },
  listMessages(
    conversationId: string,
    params: PaginationParams = {}
  ): Promise<PageResponse<DirectMessageResponse>> {
    return apiClient.get<PageResponse<DirectMessageResponse>>(
      `/conversations/${encodeURIComponent(conversationId)}/messages`,
      {
        query: { page: params.page ?? 1, size: params.size ?? 30 },
      }
    );
  },
  sendMessage(
    conversationId: string,
    payload: SendMessageRequest,
    idempotencyKey?: string
  ): Promise<DirectMessageResponse> {
    return apiClient.post<DirectMessageResponse>(
      `/conversations/${encodeURIComponent(conversationId)}/messages`,
      payload,
      { idempotencyKey: idempotencyKey?.trim() || generateUuidV4() }
    );
  },
  markConversationRead(
    conversationId: string
  ): Promise<MarkConversationReadResponse> {
    return apiClient.post<MarkConversationReadResponse>(
      `/conversations/${encodeURIComponent(conversationId)}/read`
    );
  },
};

// =============================================================================
// Community Groups (docs/04 Mục 5.2)
// =============================================================================

export const groupApi = {
  listGroups(
    params: PaginationParams & {
      q?: string;
      filter?: GroupListFilter;
    } = {}
  ): Promise<PageResponse<GroupResponse>> {
    return apiClient.get<PageResponse<GroupResponse>>("/groups", {
      query: {
        q: params.q,
        filter: params.filter ?? "all",
        page: params.page ?? 1,
        size: params.size ?? 20,
      },
    });
  },
  createGroup(payload: CreateGroupRequest): Promise<GroupResponse> {
    return apiClient.post<GroupResponse>("/groups", payload);
  },
  getGroupDetail(groupId: string): Promise<GroupResponse> {
    return apiClient.get<GroupResponse>(
      `/groups/${encodeURIComponent(groupId)}`
    );
  },
  updateGroup(
    groupId: string,
    payload: UpdateGroupRequest
  ): Promise<GroupResponse> {
    return apiClient.patch<GroupResponse>(
      `/groups/${encodeURIComponent(groupId)}`,
      payload
    );
  },
  joinGroup(groupId: string): Promise<GroupResponse> {
    return apiClient.post<GroupResponse>(
      `/groups/${encodeURIComponent(groupId)}/join`
    );
  },
  leaveGroup(groupId: string): Promise<void> {
    return apiClient.delete(`/groups/${encodeURIComponent(groupId)}/leave`);
  },
  listMembers(
    groupId: string,
    params: PaginationParams & {
      status?: GroupMemberStatus;
      q?: string;
    } = {}
  ): Promise<PageResponse<GroupMemberResponse>> {
    return apiClient.get<PageResponse<GroupMemberResponse>>(
      `/groups/${encodeURIComponent(groupId)}/members`,
      {
        query: {
          status: params.status ?? "APPROVED",
          q: params.q,
          page: params.page ?? 1,
          size: params.size ?? 20,
        },
      }
    );
  },
  inviteMembers(
    groupId: string,
    payload: InviteGroupMembersRequest
  ): Promise<GroupResponse> {
    return apiClient.post<GroupResponse>(
      `/groups/${encodeURIComponent(groupId)}/members`,
      payload
    );
  },
  approveMember(groupId: string, userId: string): Promise<GroupMemberResponse> {
    return apiClient.post<GroupMemberResponse>(
      `/groups/${encodeURIComponent(groupId)}/members/${encodeURIComponent(userId)}/approve`
    );
  },
  removeMember(groupId: string, userId: string): Promise<void> {
    return apiClient.delete(
      `/groups/${encodeURIComponent(groupId)}/members/${encodeURIComponent(userId)}`
    );
  },
  listGroupPosts(
    groupId: string,
    params: PaginationParams & { q?: string } = {}
  ): Promise<PageResponse<PostResponse>> {
    return apiClient.get<PageResponse<PostResponse>>(
      `/groups/${encodeURIComponent(groupId)}/posts`,
      {
        query: {
          q: params.q,
          page: params.page ?? 1,
          size: params.size ?? 20,
        },
      }
    );
  },
};

// =============================================================================
// My Moderation, Reports, Appeals & Moderator Queue (docs/04 Mục 4, 6, 7)
// =============================================================================

export const moderationApi = {
  getMyModerationItems(
    params: PaginationParams & {
      visibilityStatus?: VisibilityStatus | string;
    } = {}
  ): Promise<PageResponse<MyModerationItemResponse>> {
    return apiClient.get<PageResponse<MyModerationItemResponse>>(
      "/me/moderation-items",
      {
        query: {
          visibilityStatus: params.visibilityStatus,
          page: params.page ?? 1,
          size: params.size ?? 20,
        },
      }
    );
  },
  createReport(payload: CreateReportRequest): Promise<ReportResponse> {
    return apiClient.post<ReportResponse>("/reports", payload);
  },
  createAppeal(payload: CreateAppealRequest): Promise<AppealResponse> {
    return apiClient.post<AppealResponse>("/appeals", payload);
  },
  setDutyStatus(onDuty: boolean): Promise<ModerationDutyResponse> {
    return apiClient.patch<ModerationDutyResponse>("/moderation/me/duty", {
      onDuty,
    });
  },
  getQueue(
    params: PaginationParams & {
      riskTier?: RiskTier;
      reviewStatus?: string;
      entityType?: EntityType;
      assignedToMe?: boolean;
    } = {}
  ): Promise<PageResponse<ModerationQueueItemResponse>> {
    return apiClient.get<PageResponse<ModerationQueueItemResponse>>(
      "/moderation/queue",
      {
        query: {
          riskTier: params.riskTier,
          reviewStatus: params.reviewStatus,
          entityType: params.entityType,
          assignedToMe: params.assignedToMe,
          page: params.page ?? 1,
          size: params.size ?? 20,
        },
      }
    );
  },
  claimNextQueueItem(): Promise<ModerationQueueItemResponse | undefined> {
    return apiClient.post<ModerationQueueItemResponse | undefined>(
      "/moderation/queue/next"
    );
  },
  getQueueStats(): Promise<ModerationQueueStatsResponse> {
    return apiClient.get<ModerationQueueStatsResponse>(
      "/moderation/queue/stats"
    );
  },
  submitDecision(
    entityType: EntityType,
    entityId: string,
    payload: ModerationDecisionRequest
  ): Promise<void> {
    return apiClient.post(
      `/moderation/${encodeURIComponent(entityType)}/${encodeURIComponent(entityId)}/decision`,
      payload
    );
  },
  getAppeals(
    params: PaginationParams & { status?: AppealStatus } = {}
  ): Promise<PageResponse<AppealResponse>> {
    return apiClient.get<PageResponse<AppealResponse>>("/moderation/appeals", {
      query: {
        status: params.status ?? "OPEN",
        page: params.page ?? 1,
        size: params.size ?? 20,
      },
    });
  },
  resolveAppeal(
    appealId: string,
    payload: ResolveAppealRequest
  ): Promise<AppealResponse> {
    return apiClient.post<AppealResponse>(
      `/moderation/appeals/${encodeURIComponent(appealId)}/resolve`,
      payload
    );
  },
};

// =============================================================================
// Realtime SSE Ticket (docs/04 Mục 8 — dùng one-time ticket, không đặt JWT lên URL)
// =============================================================================

export const eventsApi = {
  issueTicket(options?: {
    signal?: AbortSignal;
    token?: string | null;
  }): Promise<SseTicketResponse> {
    return apiClient.post<SseTicketResponse>("/events/ticket", undefined, {
      signal: options?.signal,
      token: options?.token,
    });
  },
  getStreamUrl(ticket: string): string {
    return `${API_V1_BASE}/events/stream?ticket=${encodeURIComponent(ticket)}`;
  },
  /** Alias tương thích ngược cho tên cũ ở Chặng 2. */
  createSseTicket(): Promise<SseTicketResponse> {
    return apiClient.post<SseTicketResponse>("/events/ticket");
  },
  /** Alias tương thích ngược cho tên cũ ở Chặng 2. */
  buildSseStreamUrl(ticket: string): string {
    return `${API_V1_BASE}/events/stream?ticket=${encodeURIComponent(ticket)}`;
  },
};
