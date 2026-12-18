import type { ReactNode } from "react";

export type VisibilityStatus =
  | "PENDING_MODERATION"
  | "PUBLISHED"
  | "PUBLISHED_FLAGGED"
  | "HELD_FOR_REVIEW"
  | "HIDDEN"
  | "DELETED_BY_AUTHOR";

export interface VisibilityStatusMeta {
  label: string;
  description: string;
  badgeClassName: string;
  dotClassName: string;
}

/**
 * Bảng ánh xạ 6 màu trạng thái kiểm duyệt chuẩn theo docs/04-api-contracts.md (Mục 10).
 * Giữ đồng bộ 100% giữa Web Frontend (Tailwind CSS) và Android Mobile (NativeWind).
 */
export const VISIBILITY_STATUS_CONFIG: Record<VisibilityStatus, VisibilityStatusMeta> = {
  PENDING_MODERATION: {
    label: "Đang kiểm duyệt",
    description: "Tương thích ngược enum trạng thái đang chờ kiểm tra.",
    badgeClassName: "bg-slate-100 text-slate-700 border-slate-200",
    dotClassName: "bg-slate-500",
  },
  PUBLISHED: {
    label: "Đã đăng",
    description: "Nội dung hiển thị công khai bình thường.",
    badgeClassName: "bg-emerald-100 text-emerald-800 border-emerald-200",
    dotClassName: "bg-emerald-500",
  },
  PUBLISHED_FLAGGED: {
    label: "Đã đăng (Có cảnh báo)",
    description: "Nội dung văn bản đang hiển thị kèm cảnh báo và chờ kiểm duyệt viên xem xét.",
    badgeClassName: "bg-amber-100 text-amber-800 border-amber-200",
    dotClassName: "bg-amber-500",
  },
  HELD_FOR_REVIEW: {
    label: "Tạm giữ chờ kiểm duyệt",
    description: "Nội dung được tạm giữ để kiểm duyệt viên ưu tiên kiểm tra.",
    badgeClassName: "bg-orange-100 text-orange-800 border-orange-200",
    dotClassName: "bg-orange-500",
  },
  HIDDEN: {
    label: "Đã ẩn do vi phạm",
    description: "Nội dung đã bị ẩn khỏi cộng đồng do vi phạm tiêu chuẩn an toàn.",
    badgeClassName: "bg-rose-100 text-rose-800 border-rose-200",
    dotClassName: "bg-rose-500",
  },
  DELETED_BY_AUTHOR: {
    label: "Đã xóa",
    description: "Nội dung đã được tác giả tự xóa.",
    badgeClassName: "bg-zinc-100 text-zinc-500 border-zinc-200",
    dotClassName: "bg-zinc-400",
  },
};

export const VISIBILITY_STATUS_LIST: readonly VisibilityStatus[] = [
  "PENDING_MODERATION",
  "PUBLISHED",
  "PUBLISHED_FLAGGED",
  "HELD_FOR_REVIEW",
  "HIDDEN",
  "DELETED_BY_AUTHOR",
] as const;

export interface StatusBadgeProps {
  status: VisibilityStatus;
  size?: "sm" | "md";
  showDot?: boolean;
  labelOverride?: ReactNode;
  className?: string;
}

const SIZE_CLASSES: Record<NonNullable<StatusBadgeProps["size"]>, string> = {
  sm: "px-2.5 py-0.5 text-xs gap-1.5",
  md: "px-3 py-1 text-xs sm:text-sm gap-2",
};

export function StatusBadge({
  status,
  size = "sm",
  showDot = true,
  labelOverride,
  className = "",
}: StatusBadgeProps) {
  const meta = VISIBILITY_STATUS_CONFIG[status];

  return (
    <span
      className={[
        "inline-flex items-center whitespace-nowrap rounded-full border font-semibold leading-5 tracking-tight",
        SIZE_CLASSES[size],
        meta.badgeClassName,
        className,
      ]
        .filter(Boolean)
        .join(" ")}
      title={meta.description}
    >
      {showDot && (
        <span
          aria-hidden="true"
          className={`h-1.5 w-1.5 shrink-0 rounded-full ${meta.dotClassName}`}
        />
      )}
      <span>{labelOverride ?? meta.label}</span>
    </span>
  );
}

