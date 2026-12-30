import type { Role, UserStatus } from "./auth";
import type {
  AuditEntityType,
  EntityType,
  ReviewStatus,
  RiskTier,
  VisibilityStatus,
} from "./content";
import type { GroupStatus } from "./group";

export type ReportEntityType = EntityType;

export type AppealEntityType = "POST" | "COMMENT" | "DIRECT_MESSAGE" | "GROUP";

export type ReportStatus = "OPEN" | "RESOLVED" | "DISMISSED";

export type AppealStatus = "OPEN" | "RESOLVED";

export type AppealOutcome = "UPHELD" | "REJECTED";

export type ModerationAction =
  | "APPROVE"
  | "PUBLISH_FLAGGED"
  | "HIDE"
  | "RESTORE"
  | "SUSPEND_USER"
  | "SUSPEND_GROUP"
  | "RESTORE_GROUP";

export type HumanLabel =
  | "CLEAN"
  | "OFFENSIVE"
  | "HATE_SPEECH"
  | "HARASSMENT"
  | "SPAM"
  | "NSFW_SEXUAL"
  | "VIOLENCE_GORE";

export type EdgeCaseTag =
  | "sarcasm"
  | "slang_teencode"
  | "long_thread_context"
  | "coordinated_harassment"
  | "quote_or_defense"
  | "ocr_meme"
  | "visual_safety_borderline"
  | "false_positive_ai";

export type AiLabel =
  | "CLEAN"
  | "TOXIC"
  | "HARASSMENT"
  | "NSFW"
  | "VIOLENCE"
  | "UNKNOWN";

export type AiSuggestedAction =
  | "ALLOW"
  | "APPROVE"
  | "NEEDS_REVIEW"
  | "FLAG"
  | "HOLD"
  | "HIDE";

export interface CreateReportRequest {
  entityType: ReportEntityType;
  entityId: string;
  reason: string;
}

export interface ReportResponse {
  id: string;
  entityType: ReportEntityType;
  entityId: string;
  reporterId: string;
  reason: string;
  status: ReportStatus;
  createdAt: string;
}

export interface CreateAppealRequest {
  entityType: AppealEntityType;
  entityId: string;
  reason: string;
}

export interface AppealResponse {
  id: string;
  entityType: AppealEntityType;
  entityId: string;
  appellantId: string;
  reason: string;
  status: AppealStatus;
  outcome: AppealOutcome | null;
  resolutionReason: string | null;
  resolvedById: string | null;
  createdAt: string;
  resolvedAt: string | null;
}

export interface ResolveAppealRequest {
  outcome: AppealOutcome;
  resolutionReason: string;
}

export interface ModerationDutyRequest {
  onDuty: boolean;
}

export interface ModerationDutyResponse {
  userId: string;
  onDuty: boolean;
  dutyUpdatedAt: string;
  activeClaimsCount: number;
  maxConcurrentClaims: number;
}

export interface OnDutyModeratorSummary {
  userId: string;
  username: string;
  displayName: string;
  activeClaimsCount: number;
  dutyUpdatedAt: string;
}

export interface ModerationQueueItemResponse {
  entityType: EntityType;
  entityId: string;
  contentRevision: number;
  visibilityStatus: VisibilityStatus | null;
  reviewStatus: ReviewStatus;
  riskTier: RiskTier | null;
  priorityScore: number;
  viewCount: number;
  reportCount: number;
  claimedByReviewerId: string | null;
  leaseUntil: string | null;
  createdAt: string;
}

export interface ModerationQueueStatsResponse {
  queuedCount: number;
  underReviewCount: number;
  appealedCount: number;
  aiErrorRate: number;
  oldestQueuedAt: string | null;
  onDutyModerators: OnDutyModeratorSummary[];
}

export interface ModerationDecisionRequest {
  expectedDecisionVersion?: number;
  expectedContentRevision?: number;
  action: ModerationAction;
  humanLabel?: HumanLabel | null;
  edgeCaseTags?: EdgeCaseTag[];
  reason: string;
}

export interface AuditLogItemResponse {
  id: string;
  actorId: string | null;
  actorUsername?: string | null;
  entityType: AuditEntityType;
  entityId: string;
  action: string;
  beforeVisibility: VisibilityStatus | null;
  afterVisibility: VisibilityStatus | null;
  reason: string;
  details: Record<string, unknown> | null;
  createdAt: string;
}

export interface AdminUserResponse {
  id: string;
  username: string;
  email: string;
  displayName: string;
  avatarUrl: string | null;
  role: Role;
  status: UserStatus;
  onDuty: boolean;
  dutyUpdatedAt: string | null;
  activeClaimsCount: number;
  createdAt: string;
}

export interface CreateInternalUserRequest {
  username: string;
  email: string;
  password: string;
  displayName: string;
  role: Extract<Role, "MODERATOR">;
  reason: string;
}

export interface UpdateUserRoleRequest {
  role: Extract<Role, "USER" | "MODERATOR">;
  reason: string;
}

export interface UpdateUserStatusRequest {
  status: UserStatus;
  reason: string;
}

export interface ForceModeratorDutyRequest {
  onDuty: false;
  reason: string;
}

export interface UpdateGroupStatusRequest {
  status: Extract<GroupStatus, "SUSPENDED" | "ACTIVE">;
  reason: string;
}

export interface RoleSummaryResponse {
  code: Role;
  description: string | null;
  permissionCount: number;
  createdAt: string;
}

export interface RolePermissionResponse {
  roleCode: Role;
  functionCode: string;
  commandCode: string;
}

export interface GrantRolePermissionRequest {
  functionCode: string;
  commandCode: string;
  reason: string;
}

export interface HealthAiStatus {
  status?: string;
  service?: string;
  engine_mode?: string;
  model_version?: string;
  lexicon_version?: string;
  threshold?: number;
}

export interface HealthResponse {
  status: string;
  service: string;
  database: string;
  aiService?: HealthAiStatus;
  timestamp?: string;
}

export interface ModerationPreviewRequest {
  text: string;
  parentText?: string | null;
}

export interface ModerationPreviewResponse {
  schema_version: string;
  request_id: string;
  content_id: string;
  model_version: string;
  threshold: number;
  toxicity_score: number;
  ai_label: AiLabel;
  suggested_action: AiSuggestedAction;
  decision_authority: string;
  signals: string[];
  note: string;
  analyzed_at: string;
}
