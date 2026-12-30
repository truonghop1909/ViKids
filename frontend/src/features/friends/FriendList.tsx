"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  Ban,
  Check,
  Clock,
  Loader2,
  RefreshCw,
  Search,
  Send,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Pagination } from "@/components/ui/Pagination";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { friendApi, userApi } from "@/lib/endpoints";
import { formatRelativeTime } from "@/lib/formatters";
import type { PageResponse, UserSummaryDto } from "@/lib/types/auth";
import type {
  FriendshipItemResponse,
  FriendshipStatus,
} from "@/lib/types/social";
import {
  FriendActionButtons,
  type FriendRelationStatus,
} from "./FriendActionButtons";

interface TabDefinition {
  id: FriendshipStatus;
  label: string;
  emptyTitle: string;
  emptyDescription: string;
}

const FRIEND_TABS: readonly TabDefinition[] = [
  {
    id: "ACCEPTED",
    label: "Bạn bè",
    emptyTitle: "Chưa có bạn bè nào",
    emptyDescription:
      "Hãy tìm kiếm bạn cùng lớp hoặc những người bạn quen ở ô phía trên để gửi lời mời kết bạn nhé.",
  },
  {
    id: "PENDING_INCOMING",
    label: "Lời mời đến",
    emptyTitle: "Chưa có lời mời kết bạn mới",
    emptyDescription:
      "Khi có bạn gửi lời mời kết bạn cho bạn, lời mời sẽ hiển thị ngay tại đây.",
  },
  {
    id: "PENDING_OUTGOING",
    label: "Lời mời đã gửi",
    emptyTitle: "Không có lời mời nào đang chờ",
    emptyDescription:
      "Các lời mời kết bạn bạn đã gửi đi và đang đợi phản hồi sẽ nằm trong mục này.",
  },
  {
    id: "BLOCKED",
    label: "Đã chặn",
    emptyTitle: "Danh sách chặn đang trống",
    emptyDescription:
      "Những tài khoản bạn đã chặn sẽ được quản lý tại đây. Bạn có thể bỏ chặn bất cứ lúc nào.",
  },
];

const FRIEND_PAGE_SIZE = 12;
const SEARCH_PAGE_SIZE = 8;

function FriendRowSkeleton({ count = 4 }: { count?: number }) {
  return (
    <div className="space-y-3" role="status" aria-label="Đang tải danh sách">
      {Array.from({ length: count }).map((_, index) => (
        <div
          key={index}
          className="flex flex-col justify-between gap-3 rounded-2xl border border-line bg-surface p-4 sm:flex-row sm:items-center"
        >
          <div className="flex items-center gap-3">
            <div className="h-12 w-12 shrink-0 animate-pulse rounded-full bg-surface-muted" />
            <div className="space-y-2">
              <div className="h-4 w-36 animate-pulse rounded bg-surface-muted" />
              <div className="h-3 w-24 animate-pulse rounded bg-surface-muted" />
            </div>
          </div>
          <div className="flex gap-2">
            <div className="h-9 w-24 animate-pulse rounded-xl bg-surface-muted" />
            <div className="h-9 w-20 animate-pulse rounded-xl bg-surface-muted" />
          </div>
        </div>
      ))}
    </div>
  );
}

/**
 * Trung tâm quản lý Kết bạn, Tìm kiếm người dùng (Debounce 350ms) và Danh sách chặn (RULE-S07).
 */
export function FriendList() {
  const { user } = useAuth();

  // Khu vực Tìm kiếm người dùng mới
  const [searchInput, setSearchInput] = useState("");
  const trimmedSearch = searchInput.trim();
  const debouncedQuery = useDebounce(trimmedSearch, 350);
  const [searchPage, setSearchPage] = useState(1);
  const [searchResult, setSearchResult] =
    useState<PageResponse<UserSummaryDto> | null>(null);
  const [searchLoading, setSearchLoading] = useState(false);
  const [searchError, setSearchError] = useState<string | null>(null);
  // Theo dõi trạng thái gửi lời mời nhanh trong kết quả tìm kiếm theo userId
  const [quickRequestStatus, setQuickRequestStatus] = useState<
    Record<string, "sending" | "sent">
  >({});
  const [quickRequestError, setQuickRequestError] = useState<
    Record<string, string>
  >({});

  // Khu vực 4 Tab quản lý quan hệ
  const [activeTab, setActiveTab] = useState<FriendshipStatus>("ACCEPTED");
  const [tabPage, setTabPage] = useState(1);
  const [friendsData, setFriendsData] =
    useState<PageResponse<FriendshipItemResponse> | null>(null);
  const [tabLoading, setTabLoading] = useState(true);
  const [tabError, setTabError] = useState<string | null>(null);

  const tabRequestSeqRef = useRef(0);
  const lastSearchedQueryRef = useRef(debouncedQuery);
  const latestTrimmedSearchRef = useRef(trimmedSearch);
  latestTrimmedSearchRef.current = trimmedSearch;

  // Gọi GET /api/v1/users/search?q= khi có từ khóa đã debounce 350ms (gộp reset trang 1 vào đầu effect để tránh bắn request thừa ở page > 1)
  useEffect(() => {
    if (!debouncedQuery) {
      lastSearchedQueryRef.current = "";
      if (searchPage !== 1) {
        setSearchPage(1);
      }
      setSearchResult(null);
      setSearchError(null);
      setSearchLoading(false);
      return;
    }

    if (latestTrimmedSearchRef.current === "") {
      return;
    }

    if (lastSearchedQueryRef.current !== debouncedQuery) {
      if (searchPage !== 1) {
        setSearchPage(1);
        return;
      }
      lastSearchedQueryRef.current = debouncedQuery;
    }

    let cancelled = false;
    setSearchLoading(true);
    setSearchError(null);

    (async () => {
      try {
        const res = await userApi.searchUsers({
          q: debouncedQuery,
          page: searchPage,
          size: SEARCH_PAGE_SIZE,
        });
        if (!cancelled) {
          setSearchResult(res);
        }
      } catch (err) {
        if (!cancelled) {
          setSearchError(
            getFriendlyErrorMessage(
              err,
              "Không thể tìm kiếm người dùng lúc này. Bạn thử lại nhé."
            )
          );
        }
      } finally {
        if (!cancelled) {
          setSearchLoading(false);
        }
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [debouncedQuery, searchPage]);

  const loadTabData = useCallback(
    async (status: FriendshipStatus, page: number) => {
      const currentSeq = ++tabRequestSeqRef.current;
      setTabLoading(true);
      setTabError(null);
      try {
        const res = await friendApi.listFriendships({
          status,
          page,
          size: FRIEND_PAGE_SIZE,
        });
        if (currentSeq !== tabRequestSeqRef.current) {
          return;
        }
        setFriendsData(res);
      } catch (err) {
        if (currentSeq !== tabRequestSeqRef.current) {
          return;
        }
        setTabError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách bạn bè lúc này. Bạn thử lại nhé."
          )
        );
      } finally {
        if (currentSeq === tabRequestSeqRef.current) {
          setTabLoading(false);
        }
      }
    },
    []
  );

  useEffect(() => {
    void loadTabData(activeTab, tabPage);
  }, [activeTab, tabPage, loadTabData]);

  function handleSelectTab(nextTab: FriendshipStatus) {
    if (nextTab === activeTab) return;
    setActiveTab(nextTab);
    setTabPage(1);
  }

  async function handleQuickSendRequest(targetUserId: string) {
    if (quickRequestStatus[targetUserId]) {
      return;
    }
    setQuickRequestStatus((prev) => ({ ...prev, [targetUserId]: "sending" }));
    setQuickRequestError((prev) => {
      const next = { ...prev };
      delete next[targetUserId];
      return next;
    });

    try {
      await friendApi.sendRequest({ targetUserId });
      setQuickRequestStatus((prev) => ({ ...prev, [targetUserId]: "sent" }));
      if (activeTab === "PENDING_OUTGOING") {
        void loadTabData(activeTab, tabPage);
      }
    } catch (err) {
      setQuickRequestStatus((prev) => {
        const next = { ...prev };
        delete next[targetUserId];
        return next;
      });
      setQuickRequestError((prev) => ({
        ...prev,
        [targetUserId]: getFriendlyErrorMessage(
          err,
          "Không thể gửi lời mời kết bạn lúc này."
        ),
      }));
    }
  }

  function handleRelationChanged(
    targetUserId: string,
    nextStatus: FriendRelationStatus
  ) {
    // Nếu trạng thái mới không còn thuộc tab hiện tại thì gỡ khỏi danh sách tức thì và đồng bộ lại số trang
    if (nextStatus !== activeTab) {
      const remainingOnPage = (friendsData?.items ?? []).filter(
        (item) => item.user.id !== targetUserId
      ).length;

      setFriendsData((prev) => {
        if (!prev) return prev;
        const filtered = prev.items.filter(
          (item) => item.user.id !== targetUserId
        );
        return {
          ...prev,
          items: filtered,
          totalItems: Math.max(0, prev.totalItems - 1),
        };
      });

      if (remainingOnPage === 0 && tabPage > 1) {
        setTabPage((prev) => Math.max(1, prev - 1));
        return;
      }
    }
    void loadTabData(activeTab, tabPage);
  }

  const currentTabMeta =
    FRIEND_TABS.find((t) => t.id === activeTab) ?? FRIEND_TABS[0];

  const searchItems = (searchResult?.items ?? []).filter(
    (item) => item.id !== user?.id
  );

  return (
    <div className="space-y-6">
      {/* Khu vực Tìm kiếm người dùng */}
      <section
        aria-labelledby="friends-search-heading"
        className="rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5"
      >
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2
              id="friends-search-heading"
              className="text-base font-bold text-ink sm:text-lg"
            >
              Tìm kiếm bạn bè mới
            </h2>
            <p className="text-xs text-ink-muted sm:text-sm">
              Nhập tên hiển thị hoặc @username của bạn học để xem hồ sơ và kết
              bạn an toàn.
            </p>
          </div>
        </div>

        <div className="relative mt-3.5">
          <Search
            className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchInput}
            onChange={(e) => setSearchInput(e.target.value)}
            placeholder="Tìm theo tên hiển thị hoặc username (ví dụ: Minh An, user2)..."
            aria-label="Tìm kiếm người dùng theo tên hoặc username"
            className="min-h-11 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2.5 pl-10 pr-10 text-sm text-ink placeholder:text-ink-muted/80 focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
          />
          {searchInput.length > 0 && (
            <button
              type="button"
              onClick={() => setSearchInput("")}
              aria-label="Xóa từ khóa tìm kiếm"
              className="absolute right-2.5 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          )}
        </div>

        {debouncedQuery.length > 0 && (
          <div className="mt-4">
            {searchLoading ? (
              <FriendRowSkeleton count={3} />
            ) : searchError ? (
              <div
                role="alert"
                className="flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm font-medium text-rose-800"
              >
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{searchError}</span>
              </div>
            ) : searchItems.length === 0 ? (
              <EmptyState
                title="Không tìm thấy người dùng phù hợp"
                description={`Không có tài khoản học sinh nào khớp với từ khóa "${debouncedQuery}".`}
                icon={<Search className="h-6 w-6" />}
                className="py-7"
              />
            ) : (
              <div className="space-y-3">
                <p className="text-xs font-semibold text-ink-muted">
                  Tìm thấy{" "}
                  <span className="text-ink">
                    {(searchResult?.totalItems ?? searchItems.length).toLocaleString(
                      "vi-VN"
                    )}
                  </span>{" "}
                  kết quả cho &ldquo;{debouncedQuery}&rdquo;
                </p>

                <ul className="grid grid-cols-1 gap-3 md:grid-cols-2">
                  {searchItems.map((person) => {
                    const quickState = quickRequestStatus[person.id];
                    const quickErr = quickRequestError[person.id];
                    return (
                      <li
                        key={person.id}
                        className="flex flex-col justify-between gap-3 rounded-2xl border border-line bg-surface-muted/30 p-3.5 transition-colors hover:border-line-strong"
                      >
                        <div className="flex items-center gap-3 min-w-0">
                          <Link
                            href={`/profile/${encodeURIComponent(person.username)}`}
                            className="shrink-0 rounded-full"
                          >
                            <PresetAvatar
                              presetUrl={person.avatarUrl}
                              displayName={person.displayName}
                              username={person.username}
                              size="md"
                            />
                          </Link>
                          <div className="min-w-0 flex-1">
                            <Link
                              href={`/profile/${encodeURIComponent(person.username)}`}
                              className="block truncate text-sm font-bold text-ink hover:text-brand hover:underline"
                            >
                              {person.displayName}
                            </Link>
                            <p className="truncate text-xs text-ink-muted">
                              @{person.username}
                            </p>
                          </div>
                        </div>

                        <div className="flex flex-wrap items-center justify-end gap-2">
                          <Link
                            href={`/profile/${encodeURIComponent(person.username)}`}
                            className="inline-flex min-h-9 items-center justify-center rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted"
                          >
                            Xem hồ sơ
                          </Link>

                          {quickState === "sent" ? (
                            <span className="inline-flex min-h-9 items-center gap-1 rounded-xl border border-emerald-200 bg-emerald-50 px-3 py-1.5 text-xs font-semibold text-emerald-800">
                              <Check className="h-3.5 w-3.5" aria-hidden="true" />
                              <span>Đã gửi lời mời</span>
                            </span>
                          ) : (
                            <button
                              type="button"
                              onClick={() => handleQuickSendRequest(person.id)}
                              disabled={quickState === "sending"}
                              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-3 py-1.5 text-xs font-semibold text-on-brand transition-colors hover:bg-brand-hover disabled:opacity-60"
                            >
                              {quickState === "sending" ? (
                                <Loader2
                                  className="h-3.5 w-3.5 animate-spin"
                                  aria-hidden="true"
                                />
                              ) : (
                                <UserPlus
                                  className="h-3.5 w-3.5"
                                  aria-hidden="true"
                                />
                              )}
                              <span>Kết bạn</span>
                            </button>
                          )}
                        </div>

                        {quickErr && (
                          <p
                            role="alert"
                            className="flex items-start gap-1.5 text-xs font-medium text-danger"
                          >
                            <AlertCircle
                              className="mt-0.5 h-3.5 w-3.5 shrink-0"
                              aria-hidden="true"
                            />
                            <span>{quickErr}</span>
                          </p>
                        )}
                      </li>
                    );
                  })}
                </ul>

                {searchResult && searchResult.totalPages > 1 && (
                  <Pagination
                    page={searchResult.page}
                    totalPages={searchResult.totalPages}
                    totalItems={searchResult.totalItems}
                    hasNext={searchResult.hasNext}
                    onPageChange={setSearchPage}
                    disabled={searchLoading}
                  />
                )}
              </div>
            )}
          </div>
        )}
      </section>

      {/* Khu vực 4 Tab quản lý quan hệ bạn bè & chặn */}
      <section aria-label="Quản lý danh sách bạn bè và chặn" className="space-y-4">
        <div
          role="tablist"
          aria-label="Phân loại mối quan hệ"
          className="flex flex-wrap items-center gap-2 rounded-2xl border border-line bg-surface p-2 shadow-card"
        >
          {FRIEND_TABS.map((tab) => {
            const active = tab.id === activeTab;
            const TabIcon =
              tab.id === "ACCEPTED"
                ? Users
                : tab.id === "PENDING_INCOMING"
                  ? Clock
                  : tab.id === "PENDING_OUTGOING"
                    ? Send
                    : Ban;

            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => handleSelectTab(tab.id)}
                className={[
                  "inline-flex min-h-10 flex-1 items-center justify-center gap-2 whitespace-nowrap rounded-xl px-3.5 py-2 text-sm font-semibold transition-colors sm:flex-none",
                  active
                    ? "bg-brand text-on-brand shadow-xs"
                    : "text-ink-muted hover:bg-surface-muted hover:text-ink",
                ].join(" ")}
              >
                <TabIcon className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{tab.label}</span>
              </button>
            );
          })}

          <button
            type="button"
            onClick={() => void loadTabData(activeTab, tabPage)}
            disabled={tabLoading}
            aria-label="Làm mới danh sách"
            title="Làm mới danh sách"
            className="ml-auto inline-flex h-10 w-10 items-center justify-center rounded-xl border border-line bg-surface text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink disabled:opacity-50"
          >
            <RefreshCw
              className={`h-4 w-4 ${tabLoading ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
          </button>
        </div>

        {tabLoading ? (
          <FriendRowSkeleton count={4} />
        ) : tabError ? (
          <div
            role="alert"
            className="flex flex-col items-center justify-center gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-6 py-8 text-center"
          >
            <AlertCircle className="h-7 w-7 text-danger" aria-hidden="true" />
            <p className="text-sm font-semibold text-rose-900">{tabError}</p>
            <button
              type="button"
              onClick={() => void loadTabData(activeTab, tabPage)}
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          </div>
        ) : !friendsData || friendsData.items.length === 0 ? (
          <EmptyState
            title={currentTabMeta.emptyTitle}
            description={currentTabMeta.emptyDescription}
            icon={
              activeTab === "BLOCKED" ? (
                <Ban className="h-6 w-6" />
              ) : (
                <Users className="h-6 w-6" />
              )
            }
          />
        ) : (
          <div className="space-y-3">
            <ul className="space-y-3">
              {friendsData.items.map((item) => (
                <li
                  key={item.user.id}
                  className="flex flex-col justify-between gap-3 rounded-2xl border border-line bg-surface p-4 shadow-card transition-shadow hover:shadow-card-hover sm:flex-row sm:items-center"
                >
                  <div className="flex min-w-0 items-center gap-3">
                    {activeTab === "BLOCKED" ? (
                      <PresetAvatar
                        presetUrl={item.user.avatarUrl}
                        displayName={item.user.displayName}
                        username={item.user.username}
                        size="lg"
                      />
                    ) : (
                      <Link
                        href={`/profile/${encodeURIComponent(item.user.username)}`}
                        className="shrink-0 rounded-full"
                      >
                        <PresetAvatar
                          presetUrl={item.user.avatarUrl}
                          displayName={item.user.displayName}
                          username={item.user.username}
                          size="lg"
                        />
                      </Link>
                    )}

                    <div className="min-w-0">
                      {activeTab === "BLOCKED" ? (
                        <p className="truncate text-sm font-bold text-ink sm:text-base">
                          {item.user.displayName}
                        </p>
                      ) : (
                        <Link
                          href={`/profile/${encodeURIComponent(item.user.username)}`}
                          className="block truncate text-sm font-bold text-ink hover:text-brand hover:underline sm:text-base"
                        >
                          {item.user.displayName}
                        </Link>
                      )}
                      <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-xs text-ink-muted">
                        <span className="truncate">@{item.user.username}</span>
                        <span aria-hidden="true">•</span>
                        <span>
                          {activeTab === "ACCEPTED"
                            ? `Kết bạn ${formatRelativeTime(item.createdAt)}`
                            : activeTab === "BLOCKED"
                              ? `Đã chặn ${formatRelativeTime(item.createdAt)}`
                              : `Gửi ${formatRelativeTime(item.createdAt)}`}
                        </span>
                      </div>
                    </div>
                  </div>

                  <FriendActionButtons
                    targetUserId={item.user.id}
                    targetUsername={item.user.username}
                    targetDisplayName={item.user.displayName}
                    friendshipStatus={item.status}
                    compact
                    onStatusChange={(nextStatus) =>
                      handleRelationChanged(item.user.id, nextStatus)
                    }
                  />
                </li>
              ))}
            </ul>

            <Pagination
              page={friendsData.page}
              totalPages={friendsData.totalPages}
              totalItems={friendsData.totalItems}
              hasNext={friendsData.hasNext}
              onPageChange={setTabPage}
              disabled={tabLoading}
            />
          </div>
        )}
      </section>
    </div>
  );
}
