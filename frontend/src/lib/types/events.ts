import type { UserSummaryDto } from "./auth";
import type {
  EntityType,
  ReviewStatus,
  RiskTier,
  VisibilityStatus,
} from "./content";
import type { ChatMediaDto } from "./social";

export type SseEventName =
  | "heartbeat"
  | "moderation.updated"
  | "queue.item_updated"
  | "queue.item_assigned"
  | "dm.message_received";

export interface SseTicketResponse {
  ticket: string;
  expiresInSeconds: number;
}

export interface ModerationUpdatedEvent {
  entityType: "POST" | "COMMENT" | "DIRECT_MESSAGE";
  entityId: string;
  conversationId: string | null;
  contentRevision: number;
  visibilityStatus: VisibilityStatus;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier;
  updatedAt: string;
}

export interface QueueItemUpdatedEvent {
  entityType: EntityType;
  entityId: string;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier | null;
  priorityScore: number;
  claimedByReviewerId: string | null;
  updatedAt: string;
}

export interface QueueItemAssignedEvent {
  entityType: EntityType;
  entityId: string;
  contentRevision: number;
  riskTier: RiskTier | null;
  priorityScore: number;
  reviewStatus: ReviewStatus;
  leaseUntil: string;
  assignedAt: string;
}

export interface DmMessageReceivedEvent {
  id: string;
  conversationId: string;
  sender: UserSummaryDto;
  body: string | null;
  media: ChatMediaDto | null;
  visibilityStatus: VisibilityStatus;
  createdAt: string;
}
