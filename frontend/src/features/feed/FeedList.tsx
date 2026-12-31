"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  Compass,
  LogIn,
  RefreshCw,
  Search,
  Sparkles,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Pagination } from "@/components/ui/Pagination";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { feedApi } from "@/lib/endpoints";
import {
  applyModerationEventToPost,
  isVisibilityRestrictedForOthers,
  redactSharedPostOnModerationEvent,
} from "@/lib/moderation-realtime";
import type { PageResponse } from "@/lib/types/auth";
import type { PostResponse } from "@/lib/types/content";
import { PostCard, type PostUpdateArg } from "./PostCard";
import { PostComposer } from "./PostComposer";

type FeedTab = "all" | "friends";

const FEED_PAGE_SIZE = 20;

function PostCardSkeleton() {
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

      <div className="mt-4 aspect-[16/9] w-full animate-pulse rounded-xl bg-surface-muted/80" />

      <div className="mt-4 grid grid-cols-3 gap-2 border-t border-line pt-3">
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
        <div className="h-9 animate-pulse rounded-xl bg-surface-muted" />
      </div>
    </div>
  );
}

/**
 * Bảng tin Social Feed của ViKids: hỗ trợ tab Tất cả / Bạn bè, tìm kiếm từ khóa ?q= (Debounce 350ms),
 * Skeleton Loader, phân trang và đồng bộ lạc quan khi tạo/sửa/xóa/chia sẻ bài viết.
 */
export function FeedList() {
  const { user, isAuthenticated, isLoading: authLoading } = useAuth();
  const isUserRole = isAuthenticated && user?.role === "USER";

  const [tab, setTab] = useState<FeedTab>("all");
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

  // Chống race condition khi người dùng đổi tab / gõ tìm kiếm liên tục
  const requestSeqRef = useRef(0);
  const lastFetchedQueryRef = useRef(debouncedQuery);
  const latestTrimmedSearchRef = useRef(trimmedSearch);
  latestTrimmedSearchRef.current = trimmedSearch;

  // Quay về tab "all" nếu phiên USER đăng xuất
  useEffect(() => {
    if (!isUserRole && tab === "friends") {
      setTab("all");
      setPage(1);
    }
  }, [isUserRole, tab]);

  // Cập nhật realtime trạng thái kiểm duyệt bài viết trên Social Feed không cần F5 (P3-07)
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

          // Nếu bài chia sẻ trên Feed đang nhúng bài gốc vừa bị tạm giữ/ẩn/xóa -> ẩn khung nhúng ngay (RULE-S02)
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

  const fetchFeed = useCallback(
    async (targetTab: FeedTab, targetQuery: string, targetPage: number) => {
      const currentSeq = ++requestSeqRef.current;
      setLoading(true);
      setError(null);

      try {
        const result = await feedApi.getFeed({
          tab: targetTab,
          q: targetQuery || undefined,
          page: targetPage,
          size: FEED_PAGE_SIZE,
        });
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setPageData(result);
      } catch (err) {
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải bảng tin lúc này. Bạn hãy thử lại nhé."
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
    if (authLoading) {
      return;
    }

    // Nếu người dùng vừa xóa trắng bộ lọc tìm kiếm (hoặc vừa đăng bài mới khi đang lọc ?q=),
    // chờ debouncedQuery hạ về "" thay vì gọi thừa 1 lần API với từ khóa cũ.
    if (latestTrimmedSearchRef.current === "" && debouncedQuery !== "") {
      return;
    }

    // Gộp reset trang 1 trực tiếp vào effect fetch: khi debouncedQuery đổi ở page > 1,
    // chỉ gọi setPage(1) và return sớm để tránh gọi API thừa cho trang cũ.
    if (lastFetchedQueryRef.current !== debouncedQuery) {
      if (page !== 1) {
        setPage(1);
        return;
      }
      lastFetchedQueryRef.current = debouncedQuery;
    }

    const effectiveTab: FeedTab = isUserRole ? tab : "all";
    void fetchFeed(effectiveTab, debouncedQuery, page);
  }, [
    authLoading,
    isUserRole,
    user?.id,
    tab,
    debouncedQuery,
    page,
    reloadNonce,
    fetchFeed,
  ]);

  function handleTabChange(nextTab: FeedTab) {
    if (nextTab === tab) {
      return;
    }
    setTab(nextTab);
    setPage(1);
  }

  function handlePageChange(nextPage: number) {
    setPage(nextPage);
    if (typeof window !== "undefined") {
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
  }

  function handlePostCreated(newPost: PostResponse) {
    // 100% Publish-First: nếu đang ở bảng tin "Tất cả" trang 1 và không lọc theo query đã debounce,
    // hủy bộ lọc đang gõ dở (nếu có) và chèn ngay bài mới lên đầu danh sách.
    if (tab === "all" && page === 1 && !debouncedQuery) {
      if (searchInput !== "") {
        setSearchInput("");
      }
      setPageData((prev) => {
        if (!prev) {
          return {
            items: [newPost],
            page: 1,
            size: FEED_PAGE_SIZE,
            totalItems: 1,
            totalPages: 1,
            hasNext: false,
          };
        }
        const alreadyExists = prev.items.some((item) => item.id === newPost.id);
        const deduped = prev.items.filter((item) => item.id !== newPost.id);
        return {
          ...prev,
          items: [newPost, ...deduped],
          totalItems: alreadyExists ? prev.totalItems : prev.totalItems + 1,
        };
      });
      return;
    }

    // Chuyển về bảng tin "Tất cả" trang 1 không lọc; không tăng reloadNonce thừa khi đang chờ xóa ?q=.
    setTab("all");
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
      const nextItems = prev.items.filter((item) => item.id !== postId);
      return {
        ...prev,
        items: nextItems,
        totalItems: Math.max(0, prev.totalItems - 1),
      };
    });
  }

  function handlePostShared(newPost: PostResponse) {
    // shareCount của bài gốc đã được PostCard cập nhật đúng +1 qua onUpdated;
    // ở đây chỉ chèn bài chia sẻ mới lên đầu Feed khi đang ở tab "Tất cả" trang 1 không lọc.
    if (tab !== "all" || page !== 1 || debouncedQuery) {
      return;
    }

    setPageData((prev) => {
      if (!prev) return prev;
      const alreadyExists = prev.items.some((item) => item.id === newPost.id);
      const deduped = prev.items.filter((item) => item.id !== newPost.id);
      return {
        ...prev,
        items: [newPost, ...deduped],
        totalItems: alreadyExists ? prev.totalItems : prev.totalItems + 1,
      };
    });
  }

  const items = pageData?.items ?? [];
  const isSearchPending = trimmedSearch !== debouncedQuery;

  return (
    <div className="space-y-5">
      {/* Khung soạn bài cho USER hoặc banner mời tham gia cho Guest */}
      {!authLoading && isUserRole && (
        <PostComposer onPostCreated={handlePostCreated} />
      )}

      {!authLoading && !isAuthenticated && (
        <section className="rounded-2xl border border-blue-200 bg-gradient-to-r from-surface via-surface to-brand-soft/60 p-4 shadow-card sm:p-5">
          <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
            <div className="space-y-1">
              <span className="inline-flex items-center gap-1.5 rounded-full bg-sunny-soft px-2.5 py-0.5 text-xs font-bold text-amber-900">
                <Sparkles className="h-3.5 w-3.5 text-amber-600" aria-hidden="true" />
                <span>Không gian an toàn cho học sinh Việt Nam</span>
              </span>
              <h2 className="text-base font-bold text-ink sm:text-lg">
                Đăng nhập để chia sẻ bài viết, thả tim và kết nối bạn bè!
              </h2>
              <p className="text-sm text-ink-muted">
                Bạn vẫn có thể xem các bài viết công khai trên bảng tin ViKids ngay
                bây giờ.
              </p>
            </div>

            <div className="flex shrink-0 flex-wrap items-center gap-2">
              <Link
                href="/login"
                className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <LogIn className="h-4 w-4 text-brand" aria-hidden="true" />
                <span>Đăng nhập</span>
              </Link>
              <Link
                href="/register"
                className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
              >
                <UserPlus className="h-4 w-4" aria-hidden="true" />
                <span>Đăng ký</span>
              </Link>
            </div>
          </div>
        </section>
      )}

      {/* Thanh điều khiển: Tab Tất cả / Bạn bè + Ô tìm kiếm Debounce 350ms */}
      <section
        aria-label="Bộ lọc và tìm kiếm bảng tin"
        className="flex flex-col gap-3 rounded-2xl border border-line bg-surface p-3.5 shadow-card sm:flex-row sm:items-center sm:justify-between"
      >
        <div
          role="tablist"
          aria-label="Chọn nguồn bài viết"
          className="inline-flex rounded-xl bg-surface-muted p-1"
        >
          <button
            type="button"
            role="tab"
            aria-selected={tab === "all"}
            onClick={() => handleTabChange("all")}
            className={[
              "inline-flex min-h-9 items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors",
              tab === "all"
                ? "bg-surface text-brand shadow-xs"
                : "text-ink-muted hover:text-ink",
            ].join(" ")}
          >
            <Compass className="h-4 w-4" aria-hidden="true" />
            <span>Tất cả</span>
          </button>

          {isUserRole && (
            <button
              type="button"
              role="tab"
              aria-selected={tab === "friends"}
              onClick={() => handleTabChange("friends")}
              className={[
                "inline-flex min-h-9 items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors",
                tab === "friends"
                  ? "bg-surface text-brand shadow-xs"
                  : "text-ink-muted hover:text-ink",
              ].join(" ")}
            >
              <Users className="h-4 w-4" aria-hidden="true" />
              <span>Bạn bè</span>
            </button>
          )}
        </div>

        <div className="relative flex-1 sm:max-w-xs">
          <Search
            className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchInput}
            onChange={(e) => setSearchInput(e.target.value)}
            placeholder="Tìm bài viết theo từ khóa..."
            aria-label="Tìm kiếm bài viết theo từ khóa"
            className="h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 pl-9 pr-9 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
          />
          {searchInput.length > 0 && (
            <button
              type="button"
              onClick={() => setSearchInput("")}
              aria-label="Xóa từ khóa tìm kiếm"
              className="absolute right-1.5 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          )}
        </div>
      </section>

      {/* Thông tin kết quả tìm kiếm */}
      {debouncedQuery && !loading && !error && (
        <div className="flex flex-wrap items-center justify-between gap-2 px-1 text-xs font-medium text-ink-muted">
          <p>
            Kết quả cho từ khóa{" "}
            <strong className="font-bold text-ink">“{debouncedQuery}”</strong>
            {pageData && (
              <> ({pageData.totalItems.toLocaleString("vi-VN")} bài viết)</>
            )}
          </p>
          <button
            type="button"
            onClick={() => setSearchInput("")}
            className="font-semibold text-brand hover:underline"
          >
            Xóa bộ lọc
          </button>
        </div>
      )}

      {/* Trạng thái Loading (Skeleton Loader) */}
      {(authLoading || loading) && (
        <div
          role="status"
          aria-live="polite"
          aria-label="Đang tải danh sách bài viết"
          className="space-y-4"
        >
          <PostCardSkeleton />
          <PostCardSkeleton />
          <PostCardSkeleton />
          <span className="sr-only">
            {isSearchPending
              ? "Đang tìm kiếm bài viết..."
              : "Đang tải bảng tin ViKids..."}
          </span>
        </div>
      )}

      {/* Trạng thái Lỗi */}
      {!authLoading && !loading && error && (
        <div
          role="alert"
          className="rounded-2xl border border-rose-200 bg-surface p-6 text-center shadow-card"
        >
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl bg-rose-50 text-danger">
            <AlertCircle className="h-6 w-6" aria-hidden="true" />
          </div>
          <h3 className="mt-3 text-base font-bold text-ink">
            Chưa tải được bảng tin
          </h3>
          <p className="mt-1 text-sm text-ink-muted">{error}</p>
          <div className="mt-4">
            <button
              type="button"
              onClick={() => setReloadNonce((prev) => prev + 1)}
              className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
              <span>Thử tải lại</span>
            </button>
          </div>
        </div>
      )}

      {/* Trạng thái Rỗng */}
      {!authLoading && !loading && !error && items.length === 0 && (
        <EmptyState
          title={
            debouncedQuery
              ? "Không tìm thấy bài viết phù hợp"
              : tab === "friends"
                ? "Chưa có bài viết nào từ bạn bè"
                : "Bảng tin hiện chưa có bài viết nào"
          }
          description={
            debouncedQuery
              ? `Thử nhập từ khóa khác ngắn gọn hơn thay vì “${debouncedQuery}” nhé.`
              : tab === "friends"
                ? "Kết bạn thêm với các bạn cùng trường hoặc chuyển sang tab Tất cả để khám phá bài viết mới nhé."
                : isUserRole
                  ? "Hãy là người đầu tiên chia sẻ câu chuyện tích cực trên ViKids hôm nay!"
                  : "Hãy quay lại sau hoặc đăng nhập để chia sẻ bài viết đầu tiên nhé."
          }
          action={
            debouncedQuery ? (
              <button
                type="button"
                onClick={() => setSearchInput("")}
                className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                Xóa từ khóa tìm kiếm
              </button>
            ) : tab === "friends" ? (
              <div className="flex flex-wrap items-center justify-center gap-2">
                <Link
                  href="/friends"
                  className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                >
                  <Users className="h-4 w-4" aria-hidden="true" />
                  <span>Tìm thêm bạn bè</span>
                </Link>
                <button
                  type="button"
                  onClick={() => handleTabChange("all")}
                  className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  Xem bảng tin Tất cả
                </button>
              </div>
            ) : undefined
          }
        />
      )}

      {/* Danh sách bài viết & Phân trang */}
      {!authLoading && !loading && !error && items.length > 0 && (
        <>
          <div className="space-y-4">
            {items.map((item) => (
              <PostCard
                key={item.id}
                post={item}
                onUpdated={handlePostUpdated}
                onDeleted={handlePostDeleted}
                onShared={handlePostShared}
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
            />
          )}
        </>
      )}
    </div>
  );
}
