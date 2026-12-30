import type { UserSummaryDto } from "./auth";
import type { MediaType, RiskTier, VisibilityStatus } from "./content";

export type FriendshipStatus =
  | "ACCEPTED"
  | "PENDING_INCOMING"
  | "PENDING_OUTGOING"
  | "BLOCKED";

export interface SendFriendRequest {
  targetUserId: string;
}

export interface FriendshipItemResponse {
  user: UserSummaryDto;
  status: FriendshipStatus;
  createdAt: string;
}

export type ConversationType = "DIRECT" | "GROUP";

export type ConversationRole = "OWNER" | "MEMBER";

export interface ChatMediaDto {
  id: string;
  mediaType: MediaType;
  mimeType: string;
  url: string;
}

export interface LastMessagePreviewDto {
  id: string;
  senderId: string;
  sender: UserSummaryDto | null;
  body: string | null;
  hasMedia: boolean;
  visibilityStatus: VisibilityStatus;
  createdAt: string;
}

export interface ConversationResponse {
  id: string;
  type: ConversationType;
  name: string | null;
  avatarUrl: string | null;
  myRole: ConversationRole;
  memberCount: number;
  previewParticipants: UserSummaryDto[];
  unreadCount: number;
  lastMessagePreview: LastMessagePreviewDto | null;
  lastMessageAt: string | null;
  createdAt: string;
}

export interface ConversationMemberResponse {
  user: UserSummaryDto;
  role: ConversationRole;
  joinedAt: string;
}

export interface DirectMessageResponse {
  id: string;
  conversationId: string;
  senderId: string;
  sender: UserSummaryDto | null;
  body: string | null;
  media: ChatMediaDto | null;
  visibilityStatus: VisibilityStatus;
  riskTier: RiskTier | null;
  canAppeal: boolean;
  createdAt: string;
}

export interface CreateConversationRequest {
  type: ConversationType;
  participantId?: string;
  name?: string;
  avatarUrl?: string | null;
  participantIds?: string[];
}

export interface UpdateConversationRequest {
  name?: string;
  avatarUrl?: string | null;
}

export interface InviteConversationMembersRequest {
  participantIds: string[];
}

export interface SendMessageRequest {
  body?: string | null;
  mediaId?: string | null;
}

export interface MarkConversationReadResponse {
  conversationId: string;
  lastReadAt: string;
}
