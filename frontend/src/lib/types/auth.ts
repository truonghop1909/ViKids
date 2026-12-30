export type Role = "USER" | "MODERATOR" | "ADMIN";

export type UserStatus = "ACTIVE" | "SUSPENDED";

export type GradeLevel = "PRIMARY" | "SECONDARY" | "HIGH_SCHOOL" | "UNIVERSITY";

export type Gender = "UNSPECIFIED" | "MALE" | "FEMALE";

export type ProfileFriendshipStatus =
  | "SELF"
  | "NONE"
  | "ACCEPTED"
  | "PENDING_INCOMING"
  | "PENDING_OUTGOING";

export interface AuthUserSummary {
  id: string;
  username: string;
  email: string;
  displayName: string;
  avatarUrl: string | null;
  role: Role;
  status: UserStatus;
}

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
  user: AuthUserSummary;
}

export interface MeResponse {
  id: string;
  username: string;
  email: string;
  displayName: string;
  bio: string | null;
  avatarUrl: string | null;
  coverUrl: string | null;
  gradeLevel: GradeLevel | null;
  gender: Gender | null;
  interests: string[];
  role: Role;
  status: UserStatus;
}

export interface UserSummaryDto {
  id: string;
  username: string;
  displayName: string;
  avatarUrl: string | null;
}

export interface UserProfileResponse {
  id: string;
  username: string;
  displayName: string;
  bio: string | null;
  avatarUrl: string | null;
  coverUrl: string | null;
  gradeLevel: GradeLevel | null;
  gender: Gender | null;
  interests: string[];
  role: Role;
  status: UserStatus;
  friendshipStatus: ProfileFriendshipStatus | null;
}

export interface PresetsResponse {
  avatars: string[];
  covers: string[];
  groupAvatars: string[];
  interests: string[];
}

export interface RegisterRequest {
  username: string;
  email: string;
  password: string;
  displayName: string;
}

export interface LoginRequest {
  usernameOrEmail: string;
  password: string;
}

export interface ChangePasswordRequest {
  currentPassword: string;
  newPassword: string;
}

/**
 * Partial update theo docs/04 Mục 3: trường không gửi sẽ giữ nguyên, gửi null để xóa giá trị cột nullable.
 */
export interface UpdateProfileRequest {
  displayName?: string;
  bio?: string | null;
  avatarUrl?: string | null;
  coverUrl?: string | null;
  gradeLevel?: GradeLevel | null;
  gender?: Gender | null;
  interests?: string[] | null;
}

export interface MessageResponse {
  message: string;
}

export interface ApiErrorBody {
  error: string;
  message: string;
  timestamp: string;
}

export interface PageResponse<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
  hasNext: boolean;
}
