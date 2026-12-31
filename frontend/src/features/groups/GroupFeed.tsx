"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import {
  AlertCircle,
  MessageSquarePlus,
  RefreshCw,
  Search,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Pagination } from "@/components/ui/Pagination";
import { PostCard, type PostUpdateArg } from "@/features/feed/PostCard";
import { PostComposer } from "@/features/feed/PostComposer";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { groupApi } from "@/lib/endpoints";
import { formatNumber } from "@/lib/formatters";
import {
  applyModerationEventToPost,
  isVisibilityRestrictedForOthers,
  redactSharedPostOnModerationEvent,
} from "@/lib/moderation-realtime";
import type { PageResponse } from "@/lib/types/auth";
import type { PostResponse } from "@/lib/types/content";
import type { GroupResponse } from "@/lib/types/group";

const GROUP_POSTS_PAGE_SIZE = 20;

export interface GroupFeedProps {
  group: GroupResponse;
  isApprovedMember: boolean;
  className?: string;
}

function GroupPostSkeleton() {
  return (
    <div
      aria-hidden="true"
      className="rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5"
    >
      <div className="flex items-center gap-3">
        <div className="h-10 w-10 shrink-0 animate-pulse rounded-full bg-surface-muted" />
        <div className="flex-1 space-y-2">
          <div className="h-4 w-40 animate-pulse rounded bg-surface-muted" />
          <div className="h-3 w-24 animate-pulse rounded bg-surface-muted" />
        </div>
      </div>

      <div className="mt-4 space-y-2">
        <div className="h-3.5 w-full animate-pulse rounded bg-surface-muted" />
        <div className="h-3.5 w-5/6 animate-pulse rounded bg-surface-muted" />
        <div className="h-3.5 w-2/3 animate-pulse rounded bg-surface-muted" />
      </div>

      <div className="mt-4 grid grid-cols-3 gap-2 border-t border-line pt-3">
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
      </div>
    </div>
  );
}

/**
 * Bảng tin bài viết trong Nhóm cộng đồng (GET /api/v1/groups/{groupId}/posts?q=):
 * - Chỉ hiển thị PostComposer khi nhóm ACTIVE và người xem là thành viên APPROVED.
 * - Hỗ trợ tìm kiếm bài viết ?q= (Debounce 350ms), Skeleton Loader, Pagination và quyền Chủ nhóm xóa bài (GROUP_POST:DELETE_ANY).
 */
export function GroupFeed({
  group,
  isApprovedMember,
  className = "",
}: GroupFeedProps) {
  const { user } = useAuth();
  const [searchInput, setSearchInput] = useState("");
  const trimmedSearch = searchInput.trim();
  const debouncedQuery = useDebounce(trimmedSearch, 350);

  const [page, setPage] = useState(1);
  const [pageData, setPageData] = useState<PageResponse<PostResponse> | null>(
    null
  );
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const requestSeqRef = useRef(0);
  const lastFetchedGroupIdRef = useRef(group.id);
  const lastFetchedQueryRef = useRef(debouncedQuery);
  const latestTrimmedSearchRef = useRef(trimmedSearch);
  latestTrimmedSearchRef.current = trimmedSearch;

  const canCompose = group.status === "ACTIVE" && isApprovedMember;
  const isGroupOwner =
    group.status === "ACTIVE" &&
    isApprovedMember &&
    group.myRole === "OWNER";

  const fetchPosts = useCallback(
    async (groupId: string, targetQuery: string, targetPage: number) => {
      const currentSeq = ++requestSeqRef.current;
      setLoading(true);
      setError(null);
      try {
        const res = await groupApi.listGroupPosts(groupId, {
          q: targetQuery || undefined,
          page: targetPage,
          size: GROUP_POSTS_PAGE_SIZE,
        });
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setPageData(res);
      } catch (err) {
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải bài viết của nhóm lúc này. Bạn hãy thử lại nhé."
          )
        );
      } finally {
        if (currentSeq === requestSeqRef.current) {
          setLoading(false);
        }
      }
    },
    []
  );

  useEffect(() => {
    // Chờ debouncedQuery hạ về "" khi vừa xóa trắng ô tìm kiếm để tránh gọi thừa request cũ
    if (latestTrimmedSearchRef.current === "" && debouncedQuery !== "") {
      return;
    }

    if (lastFetchedGroupIdRef.current !== group.id) {
      lastFetchedGroupIdRef.current = group.id;
      lastFetchedQueryRef.current = debouncedQuery;
      if (page !== 1) {
        setPage(1);
        return;
      }
    } else if (lastFetchedQueryRef.current !== debouncedQuery) {
      if (page !== 1) {
        setPage(1);
        return;
      }
      lastFetchedQueryRef.current = debouncedQuery;
    }

    void fetchPosts(group.id, debouncedQuery, page);
  }, [group.id, debouncedQuery, page, reloadNonce, fetchPosts]);

  // Cập nhật realtime trạng thái kiểm duyệt bài viết trong Nhóm cộng đồng không cần F5 (P3-07)
  useSseEvents({
    onModerationUpdated: (event) => {
      if (event.entityType !== "POST") return;
      const currentUserId = user?.id;
      const restrictedForOthers = isVisibilityRestrictedForOthers(
        event.visibilityStatus
      );

      setPageData((prev) => {
        if (!prev) return prev;
        let removedCount = 0;
        let changed = false;
        const nextItems: PostResponse[] = [];

        for (const item of prev.items) {
          if (item.id === event.entityId) {
            const isAuthor = Boolean(
              currentUserId && item.author.id === currentUserId
            );
            if (!isAuthor && restrictedForOthers) {
              removedCount += 1;
              changed = true;
              continue;
            }
            const updated = applyModerationEventToPost(
              item,
              event,
              currentUserId
            );
            if (updated !== item) {
              changed = true;
            }
            nextItems.push(updated);
            continue;
          }

          const redacted = redactSharedPostOnModerationEvent(item, event);
          if (redacted !== item) {
            changed = true;
            nextItems.push(redacted);
            continue;
          }

          nextItems.push(item);
        }

        if (!changed) return prev;
        return {
          ...prev,
          items: nextItems,
          totalItems: Math.max(0, prev.totalItems - removedCount),
        };
      });
    },
  });

  function handlePostCreated(newPost: PostResponse) {
    // 100% Publish-First: chèn ngay bài viết mới lên đầu bảng tin nhóm khi ở trang 1 không lọc ?q=
    if (page === 1 && !debouncedQuery) {
      if (searchInput !== "") {
        setSearchInput("");
      }
      setPageData((prev) => {
        if (!prev) {
          return {
            items: [newPost],
            page: 1,
            size: GROUP_POSTS_PAGE_SIZE,
            totalItems: 1,
            totalPages: 1,
            hasNext: false,
          };
        }
        const exists = prev.items.some((item) => item.id === newPost.id);
        const deduped = prev.items.filter((item) => item.id !== newPost.id);
        return {
          ...prev,
          items: [newPost, ...deduped],
          totalItems: exists ? prev.totalItems : prev.totalItems + 1,
        };
      });
      return;
    }

    setSearchInput("");
    setPage(1);
  }

  function handlePostUpdated(postId: string, update: PostUpdateArg) {
    setPageData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.map((item) => {
          if (item.id !== postId) return item;
          return typeof update === "function" ? update(item) : update;
        }),
      };
    });
  }

  function handlePostDeleted(postId: string) {
    setPageData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.filter((item) => item.id !== postId),
        totalItems: Math.max(0, prev.totalItems - 1),
      };
    });
  }

  function handlePageChange(nextPage: number) {
    setPage(nextPage);
    if (typeof window !== "undefined") {
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
  }

  const posts = pageData?.items ?? [];

  return (
    <div className={["space-y-4", className].filter(Boolean).join(" ")}>
      {/* Bộ soạn bài viết trong nhóm (chỉ hiển thị cho thành viên APPROVED của nhóm ACTIVE) */}
      {canCompose && (
        <PostComposer
          groupId={group.id}
          groupName={group.name}
          onPostCreated={handlePostCreated}
        />
      )}

      {/* Thanh tìm kiếm bài viết trong nhóm (?q= Debounce 350ms) */}
      <div className="flex flex-col gap-2.5 rounded-2xl border border-line bg-surface p-3.5 shadow-card sm:flex-row sm:items-center sm:justify-between sm:px-4">
        <div className="relative w-full sm:max-w-md">
          <Search
            className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchInput}
            onChange={(e) => setSearchInput(e.target.value)}
            placeholder="Tìm kiếm bài viết trong nhóm..."
            aria-label="Tìm kiếm bài viết trong nhóm"
            className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-10 pr-9 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
          />
          {searchInput.length > 0 && (
            <button
              type="button"
              onClick={() => setSearchInput("")}
              aria-label="Xóa từ khóa tìm kiếm bài viết"
              className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          )}
        </div>

        {!loading && !error && pageData && (
          <p className="shrink-0 text-xs font-medium text-ink-muted sm:text-sm">
            {debouncedQuery ? (
              <>
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                kết quả cho &ldquo;
                <span className="font-semibold text-ink">{debouncedQuery}</span>
                &rdquo;
              </>
            ) : (
              <>
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                bài viết
              </>
            )}
          </p>
        )}
      </div>

      {/* Trạng thái danh sách bài viết */}
      {loading ? (
        <div
          role="status"
          aria-label="Đang tải bài viết trong nhóm"
          className="space-y-4"
        >
          <GroupPostSkeleton />
          <GroupPostSkeleton />
          <GroupPostSkeleton />
        </div>
      ) : error ? (
        <div
          role="alert"
          className="flex flex-col items-center justify-center rounded-2xl border border-rose-200 bg-rose-50/70 px-6 py-10 text-center"
        >
          <span className="flex h-12 w-12 items-center justify-center rounded-2xl bg-rose-100 text-rose-700">
            <AlertCircle className="h-6 w-6" aria-hidden="true" />
          </span>
          <h3 className="mt-3 text-base font-bold text-rose-950">
            Không thể tải bài viết của nhóm
          </h3>
          <p className="mt-1 max-w-md text-sm text-rose-900/90">{error}</p>
          <button
            type="button"
            onClick={() => setReloadNonce((n) => n + 1)}
            className="mt-4 inline-flex min-h-10 items-center gap-2 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
          >
            <RefreshCw className="h-4 w-4" aria-hidden="true" />
            <span>Thử lại</span>
          </button>
        </div>
      ) : posts.length === 0 ? (
        debouncedQuery ? (
          <EmptyState
            icon={<Search className="h-6 w-6" />}
            title="Không tìm thấy bài viết nào phù hợp"
            description={`Không có bài viết nào trong nhóm chứa từ khóa "${debouncedQuery}".`}
            action={
              <button
                type="button"
                onClick={() => setSearchInput("")}
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <X className="h-4 w-4" aria-hidden="true" />
                <span>Xóa từ khóa</span>
              </button>
            }
          />
        ) : (
          <EmptyState
            icon={<MessageSquarePlus className="h-6 w-6" />}
            title="Nhóm chưa có bài viết nào"
            description={
              canCompose
                ? "Hãy là người đầu tiên chia sẻ bài viết hoặc hình ảnh thú vị vào nhóm nhé!"
                : "Hãy tham gia nhóm để bắt đầu đăng bài và trò chuyện cùng các thành viên khác."
            }
          />
        )
      ) : (
        <>
          <div className="space-y-4">
            {posts.map((post) => (
              <PostCard
                key={post.id}
                post={post}
                canDeleteAsGroupOwner={isGroupOwner}
                onUpdated={handlePostUpdated}
                onDeleted={handlePostDeleted}
              />
            ))}
          </div>

          {pageData && (
            <Pagination
              page={pageData.page}
              totalPages={pageData.totalPages}
              totalItems={pageData.totalItems}
              hasNext={pageData.hasNext}
              onPageChange={handlePageChange}
              disabled={loading}
            />
          )}
        </>
      )}
    </div>
  );
}
