"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  Check,
  ExternalLink,
  FileText,
  MessageCircle,
  MessageSquare,
  RefreshCw,
  Scale,
  ShieldAlert,
  ShieldCheck,
  UsersRound,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { StatusBadge } from "@/components/ui/StatusBadge";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { moderationApi } from "@/lib/endpoints";
import {
  formatDateTime,
  formatRelativeTime,
  formatReviewStatus,
  formatRiskTier,
} from "@/lib/formatters";
import { applyModerationEventToMyItem } from "@/lib/moderation-realtime";
import type { PageResponse } from "@/lib/types/auth";
import type {
  MyModerationItemResponse,
  RiskTier,
  VisibilityStatus,
} from "@/lib/types/content";

type FilterKey =
  | "DEFAULT_ATTENTION"
  | "PUBLISHED_FLAGGED"
  | "HELD_FOR_REVIEW"
  | "HIDDEN"
  | "PUBLISHED"
  | "ALL";

interface FilterTab {
  key: FilterKey;
  label: string;
  queryValue: string | undefined;
}

const MODERATION_FILTERS: readonly FilterTab[] = [
  {
    key: "DEFAULT_ATTENTION",
    label: "Cần chú ý (Mặc định)",
    queryValue: undefined,
  },
  {
    key: "PUBLISHED_FLAGGED",
    label: "Đã đăng (Có cảnh báo)",
    queryValue: "PUBLISHED_FLAGGED",
  },
  {
    key: "HELD_FOR_REVIEW",
    label: "Tạm giữ chờ duyệt",
    queryValue: "HELD_FOR_REVIEW",
  },
  {
    key: "HIDDEN",
    label: "Đã ẩn do vi phạm",
    queryValue: "HIDDEN",
  },
  {
    key: "PUBLISHED",
    label: "Đã đăng",
    queryValue: "PUBLISHED",
  },
  {
    key: "ALL",
    label: "Tất cả trạng thái",
    queryValue: "PUBLISHED,PUBLISHED_FLAGGED,HELD_FOR_REVIEW,HIDDEN",
  },
];

const PAGE_SIZE = 20;

const RISK_TIER_BADGE_CLASSES: Record<RiskTier, string> = {
  LOW: "border-emerald-200 bg-emerald-50 text-emerald-800",
  REVIEW: "border-sky-200 bg-sky-50 text-sky-900",
  HIGH: "border-amber-200 bg-amber-50 text-amber-900",
  CRITICAL: "border-rose-200 bg-rose-50 text-rose-900",
  UNKNOWN: "border-slate-200 bg-slate-100 text-slate-700",
};

function getEntityDisplayMeta(entityType: MyModerationItemResponse["entityType"]) {
  switch (entityType) {
    case "POST":
      return {
        label: "Bài viết",
        icon: FileText,
        badgeClass: "border-blue-200 bg-brand-soft text-blue-900",
      };
    case "COMMENT":
      return {
        label: "Bình luận",
        icon: MessageSquare,
        badgeClass: "border-indigo-200 bg-indigo-50 text-indigo-900",
      };
    case "DIRECT_MESSAGE":
      return {
        label: "Tin nhắn",
        icon: MessageCircle,
        badgeClass: "border-violet-200 bg-violet-50 text-violet-900",
      };
  }
}

function getSourceLink(
  item: MyModerationItemResponse
): { href: string; label: string } | null {
  if (item.entityType === "POST") {
    if (
      item.visibilityStatus === "PUBLISHED" ||
      item.visibilityStatus === "PUBLISHED_FLAGGED"
    ) {
      return {
        href: `/posts/${encodeURIComponent(item.entityId)}`,
        label: "Xem bài viết",
      };
    }
    return null;
  }

  if (item.entityType === "COMMENT" && item.postId) {
    return {
      href: `/posts/${encodeURIComponent(item.postId)}`,
      label: "Mở bài viết chứa bình luận",
    };
  }

  if (item.entityType === "DIRECT_MESSAGE" && item.conversationId) {
    return {
      href: `/messages?conversationId=${encodeURIComponent(item.conversationId)}`,
      label: "Mở cuộc trò chuyện",
    };
  }

  return null;
}

function ModerationListSkeleton({ count = 4 }: { count?: number }) {
  return (
    <div
      role="status"
      aria-label="Đang tải danh sách kiểm duyệt cá nhân"
      className="space-y-3"
    >
      {Array.from({ length: count }).map((_, idx) => (
        <div
          key={idx}
          className="space-y-3 rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5"
        >
          <div className="flex flex-wrap items-center gap-2">
            <div className="h-6 w-20 animate-pulse rounded-full bg-surface-muted" />
            <div className="h-6 w-36 animate-pulse rounded-full bg-surface-muted" />
            <div className="h-6 w-28 animate-pulse rounded-full bg-surface-muted" />
          </div>
          <div className="h-12 w-full animate-pulse rounded-xl bg-surface-muted/70" />
          <div className="flex items-center justify-between">
            <div className="h-3.5 w-40 animate-pulse rounded bg-surface-muted" />
            <div className="h-9 w-28 animate-pulse rounded-xl bg-surface-muted" />
          </div>
        </div>
      ))}
    </div>
  );
}

function matchesModerationFilter(
  filterKey: FilterKey,
  status: VisibilityStatus
): boolean {
  switch (filterKey) {
    case "DEFAULT_ATTENTION":
      return (
        status === "PUBLISHED_FLAGGED" ||
        status === "HELD_FOR_REVIEW" ||
        status === "HIDDEN"
      );
    case "PUBLISHED_FLAGGED":
    case "HELD_FOR_REVIEW":
    case "HIDDEN":
    case "PUBLISHED":
      return status === filterKey;
    case "ALL":
      return status !== "DELETED_BY_AUTHOR";
  }
}

function MyModerationContent() {
  const [activeFilter, setActiveFilter] =
    useState<FilterKey>("DEFAULT_ATTENTION");
  const [page, setPage] = useState(1);
  const [data, setData] =
    useState<PageResponse<MyModerationItemResponse> | null>(null);
  const [loading, setLoading] = useState(true);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // Hook Chặng 5: thay Modal này bằng AppealModal(entityType, entityId) tại P5-05
  const [appealTarget, setAppealTarget] =
    useState<MyModerationItemResponse | null>(null);

  const requestSeqRef = useRef(0);
  const dataRef = useRef<PageResponse<MyModerationItemResponse> | null>(null);
  dataRef.current = data;

  const selectedFilterMeta =
    MODERATION_FILTERS.find((f) => f.key === activeFilter) ??
    MODERATION_FILTERS[0];

  const loadItems = useCallback(
    async (
      queryValue: string | undefined,
      pageNum: number,
      options: { silent?: boolean } = {}
    ) => {
      const currentSeq = ++requestSeqRef.current;
      if (!options.silent) {
        setLoading(true);
        setErrorMessage(null);
      }
      try {
        const res = await moderationApi.getMyModerationItems({
          visibilityStatus: queryValue,
          page: pageNum,
          size: PAGE_SIZE,
        });
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setData(res);
      } catch (err) {
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        if (!options.silent) {
          setErrorMessage(
            getFriendlyErrorMessage(
              err,
              "Không thể tải danh sách kiểm duyệt của bạn lúc này. Bạn thử lại nhé."
            )
          );
        }
      } finally {
        if (currentSeq === requestSeqRef.current && !options.silent) {
          setLoading(false);
        }
      }
    },
    []
  );

  useEffect(() => {
    void loadItems(selectedFilterMeta.queryValue, page);
  }, [selectedFilterMeta.queryValue, page, loadItems]);

  // Đồng bộ realtime danh sách kiểm duyệt cá nhân khi nhận SSE moderation.updated (P3-07)
  useSseEvents({
    onModerationUpdated: (event) => {
      const matchesCurrentTab = matchesModerationFilter(
        activeFilter,
        event.visibilityStatus
      );
      const foundInCurrentPage = Boolean(
        dataRef.current?.items.some(
          (item) =>
            item.entityType === event.entityType &&
            item.entityId === event.entityId
        )
      );

      setData((prev) => {
        if (!prev) return prev;
        let changed = false;
        const nextItems: MyModerationItemResponse[] = [];

        for (const item of prev.items) {
          if (
            item.entityType === event.entityType &&
            item.entityId === event.entityId
          ) {
            changed = true;
            if (matchesCurrentTab) {
              nextItems.push(applyModerationEventToMyItem(item, event));
            }
            continue;
          }
          nextItems.push(item);
        }

        if (!changed) return prev;
        return {
          ...prev,
          items: nextItems,
          totalItems: matchesCurrentTab
            ? prev.totalItems
            : Math.max(0, prev.totalItems - 1),
        };
      });

      // Nếu mục mới vừa rơi vào bộ lọc hiện tại (chưa có trên trang) hoặc cần đồng bộ lại phân trang -> tải nền không nhấp nháy
      if (
        (!foundInCurrentPage && matchesCurrentTab) ||
        (foundInCurrentPage && !matchesCurrentTab)
      ) {
        void loadItems(selectedFilterMeta.queryValue, page, { silent: true });
      }
    },
  });

  function handleSelectFilter(nextKey: FilterKey) {
    if (nextKey === activeFilter) return;
    setActiveFilter(nextKey);
    setPage(1);
  }

  return (
    <div className="space-y-6">
      {/* Tiêu đề trang & giải thích thân thiện */}
      <header className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-start gap-3">
            <span className="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-emerald-100 text-emerald-700">
              <ShieldCheck className="h-6 w-6" aria-hidden="true" />
            </span>
            <div>
              <h1 className="text-2xl font-extrabold text-ink">
                Nội dung &amp; Kiểm duyệt của tôi
              </h1>
              <p className="mt-1 text-sm text-ink-muted">
                Theo dõi trạng thái an toàn của bài viết, bình luận và tin nhắn
                của bạn, đồng thời gửi kháng nghị nếu có nhầm lẫn để Kiểm duyệt
                viên người Việt 24/7 xem xét lại.
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={() => void loadItems(selectedFilterMeta.queryValue, page)}
            disabled={loading}
            className="inline-flex min-h-10 shrink-0 items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
          >
            <RefreshCw
              className={`h-4 w-4 ${loading ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
            <span>Làm mới</span>
          </button>
        </div>

        {/* Bộ lọc trạng thái trực quan */}
        <div
          role="tablist"
          aria-label="Lọc theo trạng thái hiển thị"
          className="mt-4 flex flex-wrap gap-2 border-t border-line pt-4"
        >
          {MODERATION_FILTERS.map((filter) => {
            const active = filter.key === activeFilter;
            return (
              <button
                key={filter.key}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => handleSelectFilter(filter.key)}
                className={[
                  "inline-flex min-h-9 items-center rounded-full border px-3.5 py-1.5 text-xs font-bold transition-colors sm:text-sm",
                  active
                    ? "border-brand bg-brand text-on-brand shadow-xs"
                    : "border-line-strong bg-surface text-ink-muted hover:bg-surface-muted hover:text-ink",
                ].join(" ")}
              >
                {filter.label}
              </button>
            );
          })}
        </div>
      </header>

      {/* Danh sách mục kiểm duyệt cá nhân */}
      {loading ? (
        <ModerationListSkeleton count={4} />
      ) : errorMessage ? (
        <div
          role="alert"
          className="flex flex-col items-center gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-6 py-10 text-center"
        >
          <AlertCircle className="h-8 w-8 text-danger" aria-hidden="true" />
          <p className="text-sm font-semibold text-rose-900">{errorMessage}</p>
          <button
            type="button"
            onClick={() => void loadItems(selectedFilterMeta.queryValue, page)}
            className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            <RefreshCw className="h-4 w-4" aria-hidden="true" />
            <span>Thử lại</span>
          </button>
        </div>
      ) : !data || data.items.length === 0 ? (
        <EmptyState
          title={
            activeFilter === "DEFAULT_ATTENTION"
              ? "Tất cả nội dung của bạn đều đang an toàn!"
              : "Không có nội dung nào ở trạng thái này"
          }
          description={
            activeFilter === "DEFAULT_ATTENTION"
              ? "Hiện không có bài viết, bình luận hay tin nhắn nào của bạn đang bị cảnh báo, tạm giữ hoặc ẩn."
              : "Bạn có thể chuyển sang bộ lọc khác để xem lịch sử các nội dung đã đăng của mình."
          }
          icon={<ShieldCheck className="h-6 w-6 text-emerald-600" />}
          action={
            activeFilter === "DEFAULT_ATTENTION" ? (
              <button
                type="button"
                onClick={() => handleSelectFilter("ALL")}
                className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink hover:bg-surface-muted"
              >
                Xem tất cả trạng thái
              </button>
            ) : undefined
          }
        />
      ) : (
        <div className="space-y-4">
          <p className="text-xs font-semibold text-ink-muted">
            Đang hiển thị{" "}
            <span className="text-ink">
              {data.totalItems.toLocaleString("vi-VN")}
            </span>{" "}
            mục thuộc bộ lọc &ldquo;{selectedFilterMeta.label}&rdquo;
          </p>

          <ul className="space-y-3.5">
            {data.items.map((item) => {
              const entityMeta = getEntityDisplayMeta(item.entityType);
              const EntityIcon = entityMeta.icon;
              const sourceLink = getSourceLink(item);
              const previewText =
                item.contentPreview && item.contentPreview.trim().length > 0
                  ? item.contentPreview.trim()
                  : "[Hình ảnh]";

              return (
                <li
                  key={`${item.entityType}-${item.entityId}`}
                  className="rounded-2xl border border-line bg-surface p-4 shadow-card transition-shadow hover:shadow-card-hover sm:p-5"
                >
                  {/* Hàng nhãn nhận diện: Loại nội dung, Trong nhóm, StatusBadge, ReviewStatus, RiskTier */}
                  <div className="flex flex-wrap items-center gap-2">
                    <span
                      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-bold ${entityMeta.badgeClass}`}
                    >
                      <EntityIcon className="h-3.5 w-3.5" aria-hidden="true" />
                      <span>{entityMeta.label}</span>
                    </span>

                    {item.entityType === "POST" && item.groupId && (
                      <Link
                        href={`/groups/${encodeURIComponent(item.groupId)}`}
                        className="inline-flex items-center gap-1 rounded-full border border-teal-200 bg-teal-50 px-2.5 py-0.5 text-xs font-semibold text-teal-900 hover:bg-teal-100"
                      >
                        <UsersRound className="h-3 w-3" aria-hidden="true" />
                        <span>Trong nhóm</span>
                      </Link>
                    )}

                    <StatusBadge status={item.visibilityStatus} size="sm" />

                    <span className="inline-flex items-center rounded-full border border-line bg-surface-muted px-2.5 py-0.5 text-xs font-semibold text-ink-muted">
                      Xử lý: {formatReviewStatus(item.reviewStatus)}
                    </span>

                    <span
                      className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold ${RISK_TIER_BADGE_CLASSES[item.riskTier]}`}
                    >
                      <ShieldAlert className="h-3 w-3" aria-hidden="true" />
                      <span>Mức rủi ro: {formatRiskTier(item.riskTier)}</span>
                    </span>
                  </div>

                  {/* Nội dung tóm tắt */}
                  <div className="mt-3 rounded-xl border border-line/80 bg-surface-muted/40 px-3.5 py-3">
                    <p className="whitespace-pre-wrap break-words text-sm leading-relaxed text-ink">
                      {previewText}
                    </p>
                  </div>

                  {/* Chân thẻ: Thời gian, liên kết nguồn & nút Gửi kháng nghị */}
                  <div className="mt-3.5 flex flex-col justify-between gap-3 sm:flex-row sm:items-center">
                    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-ink-muted">
                      <span>
                        Đăng lúc:{" "}
                        <time
                          dateTime={item.createdAt}
                          title={formatDateTime(item.createdAt)}
                          className="font-semibold text-ink"
                        >
                          {formatDateTime(item.createdAt)}
                        </time>
                      </span>
                      <span aria-hidden="true">•</span>
                      <span>
                        Cập nhật:{" "}
                        <time
                          dateTime={item.updatedAt}
                          title={formatDateTime(item.updatedAt)}
                        >
                          {formatRelativeTime(item.updatedAt)}
                        </time>
                      </span>
                    </div>

                    <div className="flex flex-wrap items-center gap-2">
                      {sourceLink && (
                        <Link
                          href={sourceLink.href}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted"
                        >
                          <ExternalLink
                            className="h-3.5 w-3.5 text-brand"
                            aria-hidden="true"
                          />
                          <span>{sourceLink.label}</span>
                        </Link>
                      )}

                      {item.canAppeal && (
                        <button
                          type="button"
                          onClick={() => setAppealTarget(item)}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-3.5 py-1.5 text-xs font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
                        >
                          <Scale className="h-3.5 w-3.5" aria-hidden="true" />
                          <span>Gửi kháng nghị</span>
                        </button>
                      )}
                    </div>
                  </div>
                </li>
              );
            })}
          </ul>

          <Pagination
            page={data.page}
            totalPages={data.totalPages}
            totalItems={data.totalItems}
            hasNext={data.hasNext}
            onPageChange={setPage}
            disabled={loading}
          />
        </div>
      )}

      {/* Điểm nối sạch cho AppealModal ở Chặng 5 (P5-05) */}
      <Modal
        open={appealTarget !== null}
        onClose={() => setAppealTarget(null)}
        title="Gửi kháng nghị kiểm duyệt"
        description="Yêu cầu đội ngũ Kiểm duyệt viên người Việt 24/7 xem xét lại quyết định kiểm duyệt."
        footer={
          <button
            type="button"
            onClick={() => setAppealTarget(null)}
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            <Check className="h-4 w-4" aria-hidden="true" />
            <span>Đã hiểu</span>
          </button>
        }
      >
        {appealTarget && (
          <div className="space-y-3 text-sm text-ink-muted">
            <p>
              Tính năng gửi đơn kháng nghị cho{" "}
              <strong className="font-semibold text-ink">
                {getEntityDisplayMeta(appealTarget.entityType).label}
              </strong>{" "}
              (
              <code className="rounded bg-surface-muted px-1.5 py-0.5 text-xs">
                {appealTarget.entityType}
              </code>
              ) lên hàng chờ ưu tiên của Kiểm duyệt viên 24/7 sẽ được kết nối
              hoàn chỉnh vào{" "}
              <strong className="font-semibold text-ink">AppealModal</strong> ở
              Chặng 5.
            </p>
            <p>
              Khi được kích hoạt, bạn sẽ có thể nhập lý do giải trình (tối đa
              1.000 ký tự) để kiểm duyệt viên thẩm định lại ngữ cảnh gốc và khôi
              phục nội dung nếu hệ thống nhận diện nhầm.
            </p>
          </div>
        )}
      </Modal>
    </div>
  );
}

export default function MyModerationPage() {
  return (
    <RoleGuard allowedRoles={["USER"]}>
      <main className="mx-auto w-full max-w-4xl px-4 py-6 sm:px-6 sm:py-8">
        <MyModerationContent />
      </main>
    </RoleGuard>
  );
}
