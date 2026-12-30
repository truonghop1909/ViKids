"use client";

import { ChevronLeft, ChevronRight } from "lucide-react";

export interface PaginationProps {
  page: number;
  totalPages: number;
  totalItems?: number;
  hasNext?: boolean;
  onPageChange: (nextPage: number) => void;
  disabled?: boolean;
  className?: string;
}

/**
 * Điều hướng phân trang khớp chuẩn PageResponse trong docs/04-api-contracts.md (page bắt đầu từ 1).
 */
export function Pagination({
  page,
  totalPages,
  totalItems,
  hasNext,
  onPageChange,
  disabled = false,
  className = "",
}: PaginationProps) {
  const safeTotalPages = Math.max(1, totalPages);
  const canGoPrev = !disabled && page > 1;
  const canGoNext = !disabled && (hasNext ?? page < safeTotalPages);

  if (safeTotalPages <= 1 && !canGoNext) {
    return null;
  }

  return (
    <nav
      aria-label="Điều hướng phân trang"
      className={[
        "flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-line bg-surface px-4 py-3",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      <p className="text-sm text-ink-muted">
        Trang <span className="font-semibold text-ink">{page}</span> /{" "}
        <span className="font-semibold text-ink">{safeTotalPages}</span>
        {typeof totalItems === "number" && (
          <span className="ml-1.5 text-xs sm:text-sm">
            ({totalItems.toLocaleString("vi-VN")} mục)
          </span>
        )}
      </p>

      <div className="flex items-center gap-2">
        <button
          type="button"
          onClick={() => onPageChange(page - 1)}
          disabled={!canGoPrev}
          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
        >
          <ChevronLeft className="h-4 w-4" aria-hidden="true" />
          <span>Trang trước</span>
        </button>
        <button
          type="button"
          onClick={() => onPageChange(page + 1)}
          disabled={!canGoNext}
          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
        >
          <span>Trang sau</span>
          <ChevronRight className="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </nav>
  );
}

