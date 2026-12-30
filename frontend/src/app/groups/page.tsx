"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  CheckCircle2,
  Compass,
  LogIn,
  Plus,
  RefreshCw,
  Search,
  UserPlus,
  UsersRound,
  X,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { EmptyState } from "@/components/ui/EmptyState";
import { Pagination } from "@/components/ui/Pagination";
import { CreateGroupModal } from "@/features/groups/CreateGroupModal";
import { GroupCard } from "@/features/groups/GroupCard";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { groupApi } from "@/lib/endpoints";
import { formatNumber } from "@/lib/formatters";
import type { PageResponse } from "@/lib/types/auth";
import type { GroupListFilter, GroupResponse } from "@/lib/types/group";

const GROUPS_PAGE_SIZE = 18;

function GroupGridSkeleton({ count = 6 }: { count?: number }) {
  return (
    <div
      role="status"
      aria-label="Đang tải danh sách nhóm cộng đồng"
      className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3"
    >
      {Array.from({ length: count }).map((_, idx) => (
        <div
          key={idx}
          aria-hidden="true"
          className="flex flex-col justify-between rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5"
        >
          <div>
            <div className="flex items-start gap-3.5">
              <div className="h-12 w-12 shrink-0 animate-pulse rounded-2xl bg-surface-muted" />
              <div className="flex-1 space-y-2">
                <div className="h-4 w-3/4 animate-pulse rounded bg-surface-muted" />
                <div className="flex gap-2">
                  <div className="h-5 w-20 animate-pulse rounded-full bg-surface-muted" />
                  <div className="h-5 w-24 animate-pulse rounded-full bg-surface-muted" />
                </div>
              </div>
            </div>
            <div className="mt-3.5 space-y-2">
              <div className="h-3.5 w-full animate-pulse rounded bg-surface-muted" />
              <div className="h-3.5 w-4/5 animate-pulse rounded bg-surface-muted" />
            </div>
            <div className="mt-3 h-3.5 w-28 animate-pulse rounded bg-surface-muted" />
          </div>
          <div className="mt-4 border-t border-line pt-3.5">
            <div className="h-10 w-full animate-pulse rounded-xl bg-surface-muted" />
          </div>
        </div>
      ))}
    </div>
  );
}

function GroupsDiscoveryContent() {
  const { user, isAuthenticated, isLoading: authLoading } = useAuth();
  const isUserRole = isAuthenticated && user?.role === "USER";

  const [filter, setFilter] = useState<GroupListFilter>("all");
  const [searchInput, setSearchInput] = useState("");
  const trimmedSearch = searchInput.trim();
  const debouncedQuery = useDebounce(trimmedSearch, 350);

  const [page, setPage] = useState(1);
  const [pageData, setPageData] = useState<PageResponse<GroupResponse> | null>(
    null
  );
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const [createModalOpen, setCreateModalOpen] = useState(false);
  const [createdBannerGroup, setCreatedBannerGroup] =
    useState<GroupResponse | null>(null);

  // Chống race condition khi đổi bộ lọc / gõ tìm kiếm liên tục
  const requestSeqRef = useRef(0);
  const lastFetchedQueryRef = useRef(debouncedQuery);
  const latestTrimmedSearchRef = useRef(trimmedSearch);
  latestTrimmedSearchRef.current = trimmedSearch;

  useEffect(() => {
    if (!isUserRole && filter === "joined") {
      setFilter("all");
      setPage(1);
    }
  }, [isUserRole, filter]);

  const fetchGroups = useCallback(
    async (
      targetFilter: GroupListFilter,
      targetQuery: string,
      targetPage: number
    ) => {
      const currentSeq = ++requestSeqRef.current;
      setLoading(true);
      setError(null);
      try {
        const res = await groupApi.listGroups({
          filter: targetFilter,
          q: targetQuery || undefined,
          page: targetPage,
          size: GROUPS_PAGE_SIZE,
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
            "Không thể tải danh sách nhóm cộng đồng lúc này. Bạn hãy thử lại nhé."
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

    // Chờ debouncedQuery hạ về "" sau khi người dùng xóa trắng bộ lọc tìm kiếm để không gọi thừa request cũ
    if (latestTrimmedSearchRef.current === "" && debouncedQuery !== "") {
      return;
    }

    if (lastFetchedQueryRef.current !== debouncedQuery) {
      if (page !== 1) {
        setPage(1);
        return;
      }
      lastFetchedQueryRef.current = debouncedQuery;
    }

    const effectiveFilter: GroupListFilter = isUserRole ? filter : "all";
    void fetchGroups(effectiveFilter, debouncedQuery, page);
  }, [
    authLoading,
    isUserRole,
    user?.id,
    filter,
    debouncedQuery,
    page,
    reloadNonce,
    fetchGroups,
  ]);

  function handleFilterChange(nextFilter: GroupListFilter) {
    if (nextFilter === filter) return;
    setFilter(nextFilter);
    setPage(1);
  }

  function handlePageChange(nextPage: number) {
    setPage(nextPage);
    if (typeof window !== "undefined") {
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
  }

  function handleGroupUpdated(updated: GroupResponse) {
    setPageData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.map((item) =>
          item.id === updated.id ? updated : item
        ),
      };
    });
  }

  function handleGroupCreated(created: GroupResponse) {
    setCreatedBannerGroup(created);

    // Chèn ngay nhóm mới vào đầu danh sách nếu đang ở trang 1 không lọc ?q=
    if (page === 1 && !debouncedQuery) {
      if (searchInput !== "") {
        setSearchInput("");
      }
      setPageData((prev) => {
        if (!prev) {
          return {
            items: [created],
            page: 1,
            size: GROUPS_PAGE_SIZE,
            totalItems: 1,
            totalPages: 1,
            hasNext: false,
          };
        }
        const exists = prev.items.some((item) => item.id === created.id);
        const deduped = prev.items.filter((item) => item.id !== created.id);
        return {
          ...prev,
          items: [created, ...deduped],
          totalItems: exists ? prev.totalItems : prev.totalItems + 1,
        };
      });
      return;
    }

    setSearchInput("");
    setPage(1);
  }

  const items = pageData?.items ?? [];

  return (
    <main className="mx-auto w-full max-w-6xl px-4 py-6 sm:px-6 sm:py-8">
      {/* Đầu trang khám phá nhóm */}
      <section className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
          <div className="min-w-0">
            <div className="inline-flex items-center gap-1.5 rounded-full bg-brand-soft px-3 py-1 text-xs font-bold text-blue-900">
              <UsersRound className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Cộng đồng học sinh an toàn</span>
            </div>
            <h1 className="mt-2.5 text-2xl font-extrabold tracking-tight text-ink sm:text-3xl">
              Nhóm cộng đồng ViKids
            </h1>
            <p className="mt-1.5 max-w-2xl text-sm text-ink-muted">
              Khám phá câu lạc bộ học tập, vẽ tranh, đọc sách và chia sẻ sở
              thích lành mạnh cùng bạn bè trong môi trường được bảo vệ 24/7.
            </p>
          </div>

          {isUserRole ? (
            <button
              type="button"
              onClick={() => setCreateModalOpen(true)}
              className="inline-flex min-h-11 shrink-0 items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              <span>Tạo nhóm mới</span>
            </button>
          ) : !authLoading && !isAuthenticated ? (
            <div className="flex shrink-0 flex-wrap items-center gap-2">
              <Link
                href="/login?next=%2Fgroups"
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
              >
                <LogIn className="h-4 w-4" aria-hidden="true" />
                <span>Đăng nhập để tham gia</span>
              </Link>
              <Link
                href="/register"
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <UserPlus className="h-4 w-4 text-brand" aria-hidden="true" />
                <span>Đăng ký</span>
              </Link>
            </div>
          ) : null}
        </div>

        {/* Thanh bộ lọc tab & ô tìm kiếm ?q= (Debounce 350ms) */}
        <div className="mt-5 flex flex-col gap-3 border-t border-line pt-4 sm:flex-row sm:items-center sm:justify-between">
          <div
            role="tablist"
            aria-label="Lọc danh sách nhóm cộng đồng"
            className="inline-flex w-full rounded-xl border border-line bg-surface-muted/70 p-1 sm:w-auto"
          >
            <button
              type="button"
              role="tab"
              aria-selected={filter === "all"}
              onClick={() => handleFilterChange("all")}
              className={[
                "inline-flex min-h-9 flex-1 items-center justify-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors sm:flex-none",
                filter === "all"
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
                aria-selected={filter === "joined"}
                onClick={() => handleFilterChange("joined")}
                className={[
                  "inline-flex min-h-9 flex-1 items-center justify-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors sm:flex-none",
                  filter === "joined"
                    ? "bg-surface text-brand shadow-xs"
                    : "text-ink-muted hover:text-ink",
                ].join(" ")}
              >
                <UsersRound className="h-4 w-4" aria-hidden="true" />
                <span>Đã tham gia</span>
              </button>
            )}
          </div>

          <div className="relative w-full sm:max-w-sm">
            <Search
              className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <input
              type="search"
              value={searchInput}
              onChange={(e) => setSearchInput(e.target.value)}
              placeholder="Tìm nhóm theo tên (vd: Khoa học, Đọc sách)..."
              aria-label="Tìm kiếm nhóm cộng đồng"
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-10 pr-10 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
            {searchInput.length > 0 && (
              <button
                type="button"
                onClick={() => setSearchInput("")}
                aria-label="Xóa từ khóa tìm kiếm"
                className="absolute right-2 top-1/2 inline-flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </div>
        </div>
      </section>

      {/* Thông báo vừa tạo nhóm thành công */}
      {createdBannerGroup && (
        <div
          role="status"
          aria-live="polite"
          className="mt-4 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-emerald-200 bg-emerald-50 px-4 py-3 text-sm text-emerald-950"
        >
          <div className="flex items-center gap-2.5">
            <CheckCircle2
              className="h-5 w-5 shrink-0 text-emerald-700"
              aria-hidden="true"
            />
            <span>
              Đã tạo nhóm{" "}
              <strong className="font-bold">{createdBannerGroup.name}</strong>{" "}
              thành công! Bạn là Chủ nhóm của cộng đồng này.
            </span>
          </div>
          <div className="flex items-center gap-2">
            <Link
              href={`/groups/${encodeURIComponent(createdBannerGroup.id)}`}
              className="inline-flex min-h-9 items-center rounded-xl bg-emerald-700 px-3.5 py-1.5 text-xs font-bold text-white transition-colors hover:bg-emerald-800"
            >
              Mở nhóm ngay
            </Link>
            <button
              type="button"
              onClick={() => setCreatedBannerGroup(null)}
              aria-label="Đóng thông báo"
              className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-emerald-800 transition-colors hover:bg-emerald-100"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          </div>
        </div>
      )}

      {/* Tóm tắt kết quả tìm kiếm */}
      {!loading && !error && pageData && (
        <div className="mt-5 flex flex-wrap items-center justify-between gap-2 text-xs font-medium text-ink-muted sm:text-sm">
          <p>
            {debouncedQuery ? (
              <>
                Tìm thấy{" "}
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                nhóm khớp với &ldquo;
                <span className="font-semibold text-ink">{debouncedQuery}</span>
                &rdquo;
              </>
            ) : filter === "joined" ? (
              <>
                Bạn đang tham gia{" "}
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                nhóm cộng đồng
              </>
            ) : (
              <>
                Có{" "}
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                nhóm cộng đồng đang hoạt động
              </>
            )}
          </p>
        </div>
      )}

      {/* Nội dung chính: Loading / Error / Empty / Grid + Pagination */}
      <section className="mt-4" aria-label="Danh sách nhóm cộng đồng">
        {loading ? (
          <GroupGridSkeleton count={6} />
        ) : error ? (
          <div
            role="alert"
            className="flex flex-col items-center justify-center rounded-2xl border border-rose-200 bg-rose-50/70 px-6 py-10 text-center"
          >
            <span className="flex h-12 w-12 items-center justify-center rounded-2xl bg-rose-100 text-rose-700">
              <AlertCircle className="h-6 w-6" aria-hidden="true" />
            </span>
            <h2 className="mt-3 text-base font-bold text-rose-950">
              Không thể tải danh sách nhóm
            </h2>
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
        ) : items.length === 0 ? (
          debouncedQuery ? (
            <EmptyState
              icon={<Search className="h-6 w-6" />}
              title="Không tìm thấy nhóm cộng đồng phù hợp"
              description={`Không có nhóm nào khớp với từ khóa "${debouncedQuery}". Bạn thử tìm bằng từ ngắn gọn hơn nhé.`}
              action={
                <button
                  type="button"
                  onClick={() => setSearchInput("")}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  <X className="h-4 w-4" aria-hidden="true" />
                  <span>Xóa từ khóa tìm kiếm</span>
                </button>
              }
            />
          ) : filter === "joined" ? (
            <EmptyState
              icon={<UsersRound className="h-6 w-6" />}
              title="Bạn chưa tham gia nhóm cộng đồng nào"
              description="Hãy khám phá các câu lạc bộ công khai hoặc tạo nhóm cộng đồng mới để kết nối với bạn bè cùng sở thích."
              action={
                <div className="flex flex-wrap items-center justify-center gap-2.5">
                  <button
                    type="button"
                    onClick={() => handleFilterChange("all")}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                  >
                    <Compass className="h-4 w-4 text-brand" aria-hidden="true" />
                    <span>Khám phá tất cả nhóm</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setCreateModalOpen(true)}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                  >
                    <Plus className="h-4 w-4" aria-hidden="true" />
                    <span>Tạo nhóm mới</span>
                  </button>
                </div>
              }
            />
          ) : (
            <EmptyState
              icon={<UsersRound className="h-6 w-6" />}
              title="Chưa có nhóm cộng đồng nào"
              description="Hãy là người đầu tiên lập câu lạc bộ học tập hoặc sở thích an toàn trên ViKids nhé!"
              action={
                isUserRole ? (
                  <button
                    type="button"
                    onClick={() => setCreateModalOpen(true)}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                  >
                    <Plus className="h-4 w-4" aria-hidden="true" />
                    <span>Tạo nhóm đầu tiên</span>
                  </button>
                ) : (
                  <Link
                    href="/login?next=%2Fgroups"
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                  >
                    <LogIn className="h-4 w-4" aria-hidden="true" />
                    <span>Đăng nhập để tạo nhóm</span>
                  </Link>
                )
              }
            />
          )
        ) : (
          <>
            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
              {items.map((group) => (
                <GroupCard
                  key={group.id}
                  group={group}
                  onUpdated={handleGroupUpdated}
                />
              ))}
            </div>

            {pageData && (
              <Pagination
                className="mt-6"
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
      </section>

      {/* Modal tạo nhóm cộng đồng mới (chỉ cho USER) */}
      {isUserRole && (
        <CreateGroupModal
          open={createModalOpen}
          onClose={() => setCreateModalOpen(false)}
          onCreated={handleGroupCreated}
        />
      )}
    </main>
  );
}

export default function GroupsPage() {
  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
      <GroupsDiscoveryContent />
    </RoleGuard>
  );
}
