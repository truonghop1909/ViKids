import { formatWaitDuration } from "@/lib/api-client";
import { ROLE_LABELS } from "@/lib/presets";
import type { Role } from "@/lib/types/auth";
import type {
  ReviewStatus,
  RiskTier,
  VisibilityStatus,
} from "@/lib/types/content";

const DATE_TIME_FORMATTER = new Intl.DateTimeFormat("vi-VN", {
  day: "2-digit",
  month: "2-digit",
  year: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});

const DATE_FORMATTER = new Intl.DateTimeFormat("vi-VN", {
  day: "2-digit",
  month: "2-digit",
  year: "numeric",
});

const NUMBER_FORMATTER = new Intl.NumberFormat("vi-VN");

export const VISIBILITY_STATUS_LABELS: Record<VisibilityStatus, string> = {
  PENDING_MODERATION: "Đang kiểm duyệt",
  PUBLISHED: "Đã đăng",
  PUBLISHED_FLAGGED: "Đã đăng (Có cảnh báo)",
  HELD_FOR_REVIEW: "Tạm giữ chờ kiểm duyệt",
  HIDDEN: "Đã ẩn do vi phạm",
  DELETED_BY_AUTHOR: "Đã xóa",
};

export const REVIEW_STATUS_LABELS: Record<ReviewStatus, string> = {
  NOT_REQUIRED: "Không cần duyệt",
  QUEUED: "Đang chờ kiểm duyệt",
  UNDER_REVIEW: "Đang được xem xét",
  APPROVED: "Đã chấp thuận",
  REJECTED: "Đã từ chối",
  APPEALED: "Đang kháng nghị",
  RESOLVED: "Đã hoàn tất",
};

export const RISK_TIER_LABELS: Record<RiskTier, string> = {
  LOW: "Thấp",
  REVIEW: "Cần xem xét",
  HIGH: "Cao",
  CRITICAL: "Nghiêm trọng",
  UNKNOWN: "Chưa xác định",
};

function parseIsoDate(iso: string | null | undefined): Date | null {
  if (!iso) {
    return null;
  }
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

export function formatDateTime(iso: string | null | undefined): string {
  const date = parseIsoDate(iso);
  return date ? DATE_TIME_FORMATTER.format(date) : "—";
}

export function formatDate(iso: string | null | undefined): string {
  const date = parseIsoDate(iso);
  return date ? DATE_FORMATTER.format(date) : "—";
}

export function formatRelativeTime(
  iso: string | null | undefined,
  now: Date = new Date()
): string {
  const date = parseIsoDate(iso);
  if (!date) {
    return "—";
  }

  const diffSeconds = Math.floor((now.getTime() - date.getTime()) / 1000);
  if (diffSeconds < 45) {
    return "Vừa xong";
  }
  const diffMinutes = Math.floor(diffSeconds / 60);
  if (diffMinutes < 60) {
    return `${diffMinutes} phút trước`;
  }
  const diffHours = Math.floor(diffMinutes / 60);
  if (diffHours < 24) {
    return `${diffHours} giờ trước`;
  }
  const diffDays = Math.floor(diffHours / 24);
  if (diffDays === 1) {
    return "Hôm qua";
  }
  if (diffDays < 7) {
    return `${diffDays} ngày trước`;
  }
  return DATE_FORMATTER.format(date);
}

export function formatNumber(value: number): string {
  return NUMBER_FORMATTER.format(value);
}

export function formatRetryAfter(seconds: number | null | undefined): string {
  if (!seconds || seconds <= 0) {
    return "một lát";
  }
  return formatWaitDuration(seconds);
}

export function formatVisibilityStatus(status: VisibilityStatus): string {
  return VISIBILITY_STATUS_LABELS[status];
}

export function formatReviewStatus(status: ReviewStatus): string {
  return REVIEW_STATUS_LABELS[status];
}

export function formatRiskTier(tier: RiskTier): string {
  return RISK_TIER_LABELS[tier];
}

export function formatRoleLabel(role: Role): string {
  return ROLE_LABELS[role];
}
