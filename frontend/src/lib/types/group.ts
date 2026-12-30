import type { UserSummaryDto } from "./auth";

export type GroupPrivacy = "PUBLIC" | "PRIVATE";

export type GroupStatus = "ACTIVE" | "ARCHIVED" | "SUSPENDED";

export type GroupRole = "OWNER" | "MEMBER";

export type GroupMemberStatus = "PENDING" | "APPROVED";

export type GroupMembershipStatus = "NONE" | "PENDING" | "APPROVED";

export type GroupListFilter = "all" | "joined";

export interface GroupResponse {
  id: string;
  name: string;
  description: string | null;
  avatarUrl: string | null;
  privacy: GroupPrivacy;
  status: GroupStatus;
  memberCount: number;
  membershipStatus: GroupMembershipStatus;
  myRole: GroupRole | null;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface GroupMemberResponse {
  user: UserSummaryDto;
  role: GroupRole;
  status: GroupMemberStatus;
  joinedAt: string;
}

export interface CreateGroupRequest {
  name: string;
  description?: string | null;
  avatarUrl?: string | null;
  privacy?: GroupPrivacy;
}

export interface UpdateGroupRequest {
  name?: string;
  description?: string | null;
  avatarUrl?: string | null;
  privacy?: GroupPrivacy;
}

export interface InviteGroupMembersRequest {
  userIds: string[];
}
