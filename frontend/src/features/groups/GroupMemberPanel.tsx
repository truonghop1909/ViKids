"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  Check,
  CheckCircle2,
  Clock,
  Crown,
  Loader2,
  RefreshCw,
  Search,
  UserMinus,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { friendApi, groupApi } from "@/lib/endpoints";
import { formatDateTime, formatNumber, formatRelativeTime } from "@/lib/formatters";
import type { PageResponse } from "@/lib/types/auth";
import type {
  GroupMemberResponse,
  GroupMemberStatus,
  GroupResponse,
} from "@/lib/types/group";
import type { FriendshipItemResponse } from "@/lib/types/social";

const MEMBERS_PAGE_SIZE = 20;
const MAX_INVITE_PER_REQUEST = 50;

export interface GroupMemberPanelProps {
  group: GroupResponse;
  onMemberCountChange?: (delta: number) => void;
  onGroupUpdated?: (updated: GroupResponse) => void;
  className?: string;
}

function MemberListSkeleton({ count = 5 }: { count?: number }) {
  return (
    <div
      role="status"
      aria-label="Đang tải danh sách thành viên"
      className="space-y-2.5"
    >
      {Array.from({ length: count }).map((_, idx) => (
        <div
          key={idx}
          aria-hidden="true"
          className="flex items-center justify-between gap-3 rounded-xl border border-line bg-surface p-3.5"
        >
          <div className="flex items-center gap-3">
            <div className="h-10 w-10 animate-pulse rounded-full bg-surface-muted" />
            <div className="space-y-2">
              <div className="h-4 w-36 animate-pulse rounded bg-surface-muted" />
              <div className="h-3 w-24 animate-pulse rounded bg-surface-muted" />
            </div>
          </div>
          <div className="h-9 w-24 animate-pulse rounded-xl bg-surface-muted" />
        </div>
      ))}
    </div>
  );
}

/**
 * Bảng danh sách & quản trị thành viên Nhóm cộng đồng (GET /api/v1/groups/{groupId}/members?status=&q=):
 * - Phân trang + tìm kiếm thành viên (?q= Debounce 350ms).
 * - Chủ nhóm (OWNER) có thêm tab Đơn chờ duyệt (PENDING), duyệt/từ chối, gỡ thành viên và mời tối đa 50 bạn bè ACCEPTED/lượt.
 */
export function GroupMemberPanel({
  group,
  onMemberCountChange,
  onGroupUpdated,
  className = "",
}: GroupMemberPanelProps) {
  const { user } = useAuth();
  const isOwner = group.status === "ACTIVE" && group.myRole === "OWNER";

  const [activeStatus, setActiveStatus] =
    useState<GroupMemberStatus>("APPROVED");
  const [searchInput, setSearchInput] = useState("");
  const trimmedSearch = searchInput.trim();
  const debouncedQuery = useDebounce(trimmedSearch, 350);

  const [page, setPage] = useState(1);
  const [pageData, setPageData] =
    useState<PageResponse<GroupMemberResponse> | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const [actionBusyUserId, setActionBusyUserId] = useState<string | null>(null);
  const [actionNotice, setActionNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  // Modal xác nhận gỡ thành viên APPROVED (OWNER)
  const [memberToRemove, setMemberToRemove] =
    useState<GroupMemberResponse | null>(null);
  const [removingMember, setRemovingMember] = useState(false);
  const [removeModalError, setRemoveModalError] = useState<string | null>(null);

  // Modal mời bạn bè ACCEPTED (OWNER — tối đa 50 người/lượt)
  const [inviteModalOpen, setInviteModalOpen] = useState(false);
  const [friends, setFriends] = useState<FriendshipItemResponse[]>([]);
  const [friendsPage, setFriendsPage] = useState(1);
  const [friendsHasNext, setFriendsHasNext] = useState(false);
  const [friendsLoading, setFriendsLoading] = useState(false);
  const [friendsError, setFriendsError] = useState<string | null>(null);
  const [friendFilter, setFriendFilter] = useState("");
  const [selectedInviteIds, setSelectedInviteIds] = useState<string[]>([]);
  const [inviting, setInviting] = useState(false);
  const [inviteError, setInviteError] = useState<string | null>(null);
  const [knownApprovedIds, setKnownApprovedIds] = useState<Set<string>>(
    () => new Set()
  );

  const requestSeqRef = useRef(0);
  const lastFetchedGroupIdRef = useRef(group.id);
  const lastFetchedQueryRef = useRef(debouncedQuery);
  const latestTrimmedSearchRef = useRef(trimmedSearch);
  latestTrimmedSearchRef.current = trimmedSearch;

  useEffect(() => {
    if (!isOwner && activeStatus === "PENDING") {
      setActiveStatus("APPROVED");
      setPage(1);
    }
  }, [isOwner, activeStatus]);

  const fetchMembers = useCallback(
    async (
      groupId: string,
      status: GroupMemberStatus,
      query: string,
      targetPage: number
    ) => {
      const currentSeq = ++requestSeqRef.current;
      setLoading(true);
      setError(null);
      try {
        const res = await groupApi.listMembers(groupId, {
          status,
          q: query || undefined,
          page: targetPage,
          size: MEMBERS_PAGE_SIZE,
        });
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setPageData(res);
        if (status === "APPROVED") {
          setKnownApprovedIds((prev) => {
            const next = new Set(prev);
            for (const item of res.items) {
              next.add(item.user.id);
            }
            return next;
          });
        }
      } catch (err) {
        if (currentSeq !== requestSeqRef.current) {
          return;
        }
        setError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách thành viên lúc này. Bạn hãy thử lại nhé."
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
    if (latestTrimmedSearchRef.current === "" && debouncedQuery !== "") {
      return;
    }

    if (lastFetchedGroupIdRef.current !== group.id) {
      lastFetchedGroupIdRef.current = group.id;
      lastFetchedQueryRef.current = debouncedQuery;
      setKnownApprovedIds(new Set());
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

    const effectiveStatus: GroupMemberStatus = isOwner
      ? activeStatus
      : "APPROVED";
    void fetchMembers(group.id, effectiveStatus, debouncedQuery, page);
  }, [
    group.id,
    isOwner,
    activeStatus,
    debouncedQuery,
    page,
    reloadNonce,
    fetchMembers,
  ]);

  function handleStatusTabChange(nextStatus: GroupMemberStatus) {
    if (nextStatus === activeStatus) return;
    setActiveStatus(nextStatus);
    setPage(1);
    setActionNotice(null);
    setActionError(null);
  }

  async function handleApprovePending(member: GroupMemberResponse) {
    if (!isOwner || actionBusyUserId) return;
    setActionBusyUserId(member.user.id);
    setActionError(null);
    setActionNotice(null);
    try {
      await groupApi.approveMember(group.id, member.user.id);
      setPageData((prev) => {
        if (!prev) return prev;
        return {
          ...prev,
          items: prev.items.filter((m) => m.user.id !== member.user.id),
          totalItems: Math.max(0, prev.totalItems - 1),
        };
      });
      setKnownApprovedIds((prev) => {
        const next = new Set(prev);
        next.add(member.user.id);
        return next;
      });
      onMemberCountChange?.(1);
      setActionNotice(
        `Đã duyệt ${member.user.displayName} trở thành thành viên nhóm.`
      );
    } catch (err) {
      setActionError(
        getFriendlyErrorMessage(
          err,
          "Không thể duyệt đơn tham gia lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setActionBusyUserId(null);
    }
  }

  async function handleRejectPending(member: GroupMemberResponse) {
    if (!isOwner || actionBusyUserId) return;
    setActionBusyUserId(member.user.id);
    setActionError(null);
    setActionNotice(null);
    try {
      await groupApi.removeMember(group.id, member.user.id);
      setPageData((prev) => {
        if (!prev) return prev;
        return {
          ...prev,
          items: prev.items.filter((m) => m.user.id !== member.user.id),
          totalItems: Math.max(0, prev.totalItems - 1),
        };
      });
      setActionNotice(
        `Đã từ chối yêu cầu tham gia của ${member.user.displayName}.`
      );
    } catch (err) {
      setActionError(
        getFriendlyErrorMessage(
          err,
          "Không thể từ chối yêu cầu lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setActionBusyUserId(null);
    }
  }

  async function handleConfirmRemoveApproved() {
    if (!isOwner || !memberToRemove || removingMember) return;
    setRemovingMember(true);
    setRemoveModalError(null);
    setActionNotice(null);
    try {
      await groupApi.removeMember(group.id, memberToRemove.user.id);
      const removedName = memberToRemove.user.displayName;
      const removedId = memberToRemove.user.id;

      setPageData((prev) => {
        if (!prev) return prev;
        return {
          ...prev,
          items: prev.items.filter((m) => m.user.id !== removedId),
          totalItems: Math.max(0, prev.totalItems - 1),
        };
      });
      setKnownApprovedIds((prev) => {
        const next = new Set(prev);
        next.delete(removedId);
        return next;
      });
      onMemberCountChange?.(-1);
      setMemberToRemove(null);
      setActionNotice(`Đã gỡ ${removedName} khỏi nhóm cộng đồng.`);
    } catch (err) {
      setRemoveModalError(
        getFriendlyErrorMessage(
          err,
          "Không thể gỡ thành viên lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setRemovingMember(false);
    }
  }

  const loadFriendsForInvite = useCallback(
    async (pageNum: number, append: boolean) => {
      setFriendsLoading(true);
      setFriendsError(null);
      try {
        const res = await friendApi.listFriendships({
          status: "ACCEPTED",
          page: pageNum,
          size: 50,
        });
        setFriends((prev) => {
          if (!append) return res.items;
          const seen = new Set(prev.map((item) => item.user.id));
          const merged = [...prev];
          for (const item of res.items) {
            if (!seen.has(item.user.id)) {
              merged.push(item);
            }
          }
          return merged;
        });
        setFriendsPage(res.page);
        setFriendsHasNext(res.hasNext);
      } catch (err) {
        setFriendsError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách bạn bè lúc này."
          )
        );
      } finally {
        setFriendsLoading(false);
      }
    },
    []
  );

  function handleOpenInviteModal() {
    setSelectedInviteIds([]);
    setFriendFilter("");
    setInviteError(null);
    setInviteModalOpen(true);
    void loadFriendsForInvite(1, false);
  }

  const filteredFriends = useMemo(() => {
    const keyword = friendFilter.trim().toLowerCase();
    if (!keyword) return friends;
    return friends.filter(
      (item) =>
        item.user.displayName.toLowerCase().includes(keyword) ||
        item.user.username.toLowerCase().includes(keyword)
    );
  }, [friends, friendFilter]);

  function toggleInviteFriend(friendId: string) {
    setInviteError(null);
    setSelectedInviteIds((prev) => {
      if (prev.includes(friendId)) {
        return prev.filter((id) => id !== friendId);
      }
      if (prev.length >= MAX_INVITE_PER_REQUEST) {
        return prev;
      }
      return [...prev, friendId];
    });
  }

  async function handleSubmitInvite() {
    if (!isOwner || inviting || selectedInviteIds.length === 0) return;
    if (selectedInviteIds.length > MAX_INVITE_PER_REQUEST) {
      setInviteError(
        `Mỗi lượt chỉ được mời tối đa ${MAX_INVITE_PER_REQUEST} bạn bè vào nhóm.`
      );
      return;
    }

    setInviting(true);
    setInviteError(null);
    setActionNotice(null);
    try {
      const updatedGroup = await groupApi.inviteMembers(group.id, {
        userIds: selectedInviteIds,
      });
      const delta = updatedGroup.memberCount - group.memberCount;
      if (onGroupUpdated) {
        onGroupUpdated(updatedGroup);
      } else if (delta !== 0) {
        onMemberCountChange?.(delta);
      }
      setKnownApprovedIds((prev) => {
        const next = new Set(prev);
        for (const id of selectedInviteIds) {
          next.add(id);
        }
        return next;
      });
      setInviteModalOpen(false);
      setSelectedInviteIds([]);
      setReloadNonce((n) => n + 1);
      setActionNotice(
        delta > 0
          ? `Đã mời và thêm ${formatNumber(delta)} bạn bè vào nhóm thành công.`
          : "Đã xử lý lời mời bạn bè (các bạn được chọn đều đã ở trong nhóm)."
      );
    } catch (err) {
      // Hiển thị thông báo tiếng Việt thân thiện gồm cả lỗi 429 + Retry-After từ api-client
      setInviteError(
        getFriendlyErrorMessage(
          err,
          "Không thể mời bạn bè lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setInviting(false);
    }
  }

  const members = pageData?.items ?? [];

  return (
    <section
      aria-label="Thành viên nhóm cộng đồng"
      className={[
        "space-y-4 rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      {/* Thanh điều khiển: tab Thành viên / Đơn chờ duyệt + nút Mời bạn bè (OWNER) */}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div
          role="tablist"
          aria-label="Lọc trạng thái thành viên nhóm"
          className="inline-flex w-full rounded-xl border border-line bg-surface-muted/70 p-1 sm:w-auto"
        >
          <button
            type="button"
            role="tab"
            aria-selected={activeStatus === "APPROVED"}
            onClick={() => handleStatusTabChange("APPROVED")}
            className={[
              "inline-flex min-h-9 flex-1 items-center justify-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors sm:flex-none",
              activeStatus === "APPROVED"
                ? "bg-surface text-brand shadow-xs"
                : "text-ink-muted hover:text-ink",
            ].join(" ")}
          >
            <Users className="h-4 w-4" aria-hidden="true" />
            <span>Thành viên</span>
          </button>

          {isOwner && (
            <button
              type="button"
              role="tab"
              aria-selected={activeStatus === "PENDING"}
              onClick={() => handleStatusTabChange("PENDING")}
              className={[
                "inline-flex min-h-9 flex-1 items-center justify-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-semibold transition-colors sm:flex-none",
                activeStatus === "PENDING"
                  ? "bg-surface text-brand shadow-xs"
                  : "text-ink-muted hover:text-ink",
              ].join(" ")}
            >
              <Clock className="h-4 w-4" aria-hidden="true" />
              <span>Đơn chờ duyệt</span>
            </button>
          )}
        </div>

        {isOwner && (
          <button
            type="button"
            onClick={handleOpenInviteModal}
            className="inline-flex min-h-10 shrink-0 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
          >
            <UserPlus className="h-4 w-4" aria-hidden="true" />
            <span>Mời bạn bè</span>
          </button>
        )}
      </div>

      {/* Thanh tìm kiếm thành viên (?q= Debounce 350ms) */}
      <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
        <div className="relative w-full sm:max-w-sm">
          <Search
            className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchInput}
            onChange={(e) => setSearchInput(e.target.value)}
            placeholder={
              activeStatus === "PENDING"
                ? "Tìm người đang chờ duyệt theo tên hoặc @username..."
                : "Tìm thành viên theo tên hoặc @username..."
            }
            aria-label="Tìm kiếm thành viên nhóm"
            className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-10 pr-9 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
          />
          {searchInput.length > 0 && (
            <button
              type="button"
              onClick={() => setSearchInput("")}
              aria-label="Xóa từ khóa tìm thành viên"
              className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          )}
        </div>

        {!loading && !error && pageData && (
          <p className="text-xs font-medium text-ink-muted sm:text-sm">
            {activeStatus === "PENDING" ? (
              <>
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                đơn đang chờ duyệt
              </>
            ) : (
              <>
                <strong className="font-bold text-ink">
                  {formatNumber(pageData.totalItems)}
                </strong>{" "}
                thành viên
                {debouncedQuery ? ` khớp "${debouncedQuery}"` : ""}
              </>
            )}
          </p>
        )}
      </div>

      {/* Phản hồi thao tác quản trị */}
      {actionNotice && (
        <div
          role="status"
          aria-live="polite"
          className="flex items-center justify-between gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2.5 text-sm font-medium text-emerald-950"
        >
          <span className="flex items-center gap-2">
            <CheckCircle2
              className="h-4 w-4 shrink-0 text-emerald-700"
              aria-hidden="true"
            />
            <span>{actionNotice}</span>
          </span>
          <button
            type="button"
            onClick={() => setActionNotice(null)}
            aria-label="Đóng thông báo"
            className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-emerald-800 hover:bg-emerald-100"
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      )}

      {actionError && (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-900"
        >
          <AlertCircle
            className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
            aria-hidden="true"
          />
          <span>{actionError}</span>
        </div>
      )}

      {/* Danh sách thành viên */}
      {loading ? (
        <MemberListSkeleton count={5} />
      ) : error ? (
        <div
          role="alert"
          className="flex flex-col items-center justify-center rounded-xl border border-rose-200 bg-rose-50/70 px-6 py-8 text-center"
        >
          <AlertCircle className="h-7 w-7 text-rose-700" aria-hidden="true" />
          <p className="mt-2 text-sm font-semibold text-rose-950">{error}</p>
          <button
            type="button"
            onClick={() => setReloadNonce((n) => n + 1)}
            className="mt-3 inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            <RefreshCw className="h-4 w-4" aria-hidden="true" />
            <span>Thử lại</span>
          </button>
        </div>
      ) : members.length === 0 ? (
        debouncedQuery ? (
          <EmptyState
            icon={<Search className="h-6 w-6" />}
            title="Không tìm thấy thành viên phù hợp"
            description={`Không có tài khoản nào khớp với "${debouncedQuery}".`}
            action={
              <button
                type="button"
                onClick={() => setSearchInput("")}
                className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-1.5 text-sm font-semibold text-ink hover:bg-surface-muted"
              >
                <X className="h-4 w-4" aria-hidden="true" />
                <span>Xóa từ khóa</span>
              </button>
            }
          />
        ) : activeStatus === "PENDING" ? (
          <EmptyState
            icon={<Clock className="h-6 w-6" />}
            title="Không có đơn xin tham gia nào đang chờ"
            description="Khi có bạn mới xin tham gia nhóm riêng tư, yêu cầu sẽ xuất hiện tại đây để Chủ nhóm phê duyệt."
          />
        ) : (
          <EmptyState
            icon={<Users className="h-6 w-6" />}
            title="Chưa có thành viên nào"
            description="Hãy mời bạn bè cùng tham gia để nhóm thêm sôi nổi nhé."
          />
        )
      ) : (
        <>
          <ul className="divide-y divide-line overflow-hidden rounded-xl border border-line">
            {members.map((member) => {
              const isSelf = user?.id === member.user.id;
              const isMemberOwner = member.role === "OWNER";
              const rowBusy = actionBusyUserId === member.user.id;
              const profileHref = `/profile/${encodeURIComponent(member.user.username)}`;

              return (
                <li
                  key={member.user.id}
                  className="flex flex-col gap-3 bg-surface p-3.5 transition-colors hover:bg-surface-muted/30 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="flex min-w-0 items-center gap-3">
                    <Link href={profileHref} className="shrink-0 rounded-full">
                      <PresetAvatar
                        presetUrl={member.user.avatarUrl}
                        displayName={member.user.displayName}
                        username={member.user.username}
                        size="md"
                      />
                    </Link>

                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <Link
                          href={profileHref}
                          className="truncate text-sm font-bold text-ink hover:text-brand hover:underline"
                        >
                          {member.user.displayName}
                        </Link>
                        {isSelf && (
                          <span className="rounded-full bg-surface-muted px-2 py-0.5 text-[11px] font-semibold text-ink-muted">
                            Bạn
                          </span>
                        )}
                        {activeStatus === "APPROVED" && isMemberOwner && (
                          <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2 py-0.5 text-[11px] font-bold text-amber-900">
                            <Crown className="h-3 w-3" aria-hidden="true" />
                            <span>Chủ nhóm</span>
                          </span>
                        )}
                      </div>
                      <div className="mt-0.5 flex flex-wrap items-center gap-x-2 text-xs text-ink-muted">
                        <Link
                          href={profileHref}
                          className="truncate hover:text-ink"
                        >
                          @{member.user.username}
                        </Link>
                        <span aria-hidden="true">•</span>
                        <time
                          dateTime={member.joinedAt}
                          title={formatDateTime(member.joinedAt)}
                        >
                          {activeStatus === "PENDING"
                            ? `Gửi đơn ${formatRelativeTime(member.joinedAt)}`
                            : `Tham gia ${formatRelativeTime(member.joinedAt)}`}
                        </time>
                      </div>
                    </div>
                  </div>

                  {/* Hành động quản trị của Chủ nhóm */}
                  {isOwner && activeStatus === "PENDING" && (
                    <div className="flex shrink-0 items-center gap-2">
                      <button
                        type="button"
                        onClick={() => void handleApprovePending(member)}
                        disabled={actionBusyUserId !== null}
                        className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-emerald-600 px-3.5 py-1.5 text-xs font-bold text-white transition-colors hover:bg-emerald-700 disabled:opacity-50"
                      >
                        {rowBusy ? (
                          <Loader2
                            className="h-3.5 w-3.5 animate-spin"
                            aria-hidden="true"
                          />
                        ) : (
                          <Check className="h-3.5 w-3.5" aria-hidden="true" />
                        )}
                        <span>Duyệt</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => void handleRejectPending(member)}
                        disabled={actionBusyUserId !== null}
                        className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-1.5 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-50"
                      >
                        <X className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>Từ chối</span>
                      </button>
                    </div>
                  )}

                  {isOwner &&
                    activeStatus === "APPROVED" &&
                    !isSelf &&
                    !isMemberOwner && (
                      <button
                        type="button"
                        onClick={() => {
                          setRemoveModalError(null);
                          setMemberToRemove(member);
                        }}
                        className="inline-flex min-h-9 shrink-0 items-center justify-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50 px-3 py-1.5 text-xs font-semibold text-rose-800 transition-colors hover:bg-rose-100"
                      >
                        <UserMinus className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>Gỡ khỏi nhóm</span>
                      </button>
                    )}
                </li>
              );
            })}
          </ul>

          {pageData && (
            <Pagination
              page={pageData.page}
              totalPages={pageData.totalPages}
              totalItems={pageData.totalItems}
              hasNext={pageData.hasNext}
              onPageChange={setPage}
              disabled={loading}
            />
          )}
        </>
      )}

      {/* Modal xác nhận gỡ thành viên */}
      <Modal
        open={Boolean(memberToRemove)}
        onClose={() => {
          if (!removingMember) setMemberToRemove(null);
        }}
        title="Gỡ thành viên khỏi nhóm?"
        description="Thành viên này sẽ không còn quyền đăng bài hoặc xem nội dung riêng tư trong nhóm."
        maxWidthClassName="max-w-md"
        footer={
          <>
            <button
              type="button"
              onClick={() => setMemberToRemove(null)}
              disabled={removingMember}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Hủy
            </button>
            <button
              type="button"
              onClick={() => void handleConfirmRemoveApproved()}
              disabled={removingMember}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-danger px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-rose-700 disabled:opacity-50"
            >
              {removingMember ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <UserMinus className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{removingMember ? "Đang gỡ..." : "Gỡ thành viên"}</span>
            </button>
          </>
        }
      >
        {memberToRemove && (
          <div className="space-y-3">
            <p className="text-sm text-ink-muted">
              Bạn có chắc chắn muốn gỡ{" "}
              <strong className="font-bold text-ink">
                {memberToRemove.user.displayName}
              </strong>{" "}
              (@{memberToRemove.user.username}) khỏi nhóm{" "}
              <strong className="font-bold text-ink">{group.name}</strong>{" "}
              không?
            </p>
            {removeModalError && (
              <div
                role="alert"
                className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
              >
                <AlertCircle
                  className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
                  aria-hidden="true"
                />
                <span>{removeModalError}</span>
              </div>
            )}
          </div>
        )}
      </Modal>

      {/* Modal mời bạn bè ACCEPTED vào nhóm (OWNER — tối đa 50 bạn/lượt, RULE-S06) */}
      <Modal
        open={inviteModalOpen}
        onClose={() => {
          if (!inviting) setInviteModalOpen(false);
        }}
        title="Mời bạn bè vào nhóm"
        description={`Chọn tối đa ${MAX_INVITE_PER_REQUEST} bạn bè đã kết bạn trên ViKids để thêm trực tiếp vào nhóm.`}
        maxWidthClassName="max-w-lg"
        footer={
          <>
            <button
              type="button"
              onClick={() => setInviteModalOpen(false)}
              disabled={inviting}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Hủy
            </button>
            <button
              type="button"
              onClick={() => void handleSubmitInvite()}
              disabled={inviting || selectedInviteIds.length === 0}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
            >
              {inviting ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <UserPlus className="h-4 w-4" aria-hidden="true" />
              )}
              <span>
                {inviting
                  ? "Đang gửi lời mời..."
                  : `Mời (${selectedInviteIds.length})`}
              </span>
            </button>
          </>
        }
      >
        <div className="space-y-3.5">
          {inviteError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-900 sm:text-sm"
            >
              <AlertCircle
                className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
                aria-hidden="true"
              />
              <span>{inviteError}</span>
            </div>
          )}

          <div className="flex items-center justify-between gap-2">
            <span className="text-xs font-semibold text-ink-muted">
              Chỉ bạn bè đã kết bạn và không bị chặn mới có thể được mời.
            </span>
            <span className="shrink-0 rounded-full bg-brand-soft px-2.5 py-0.5 text-xs font-bold text-blue-900">
              {selectedInviteIds.length}/{MAX_INVITE_PER_REQUEST}
            </span>
          </div>

          <div className="relative">
            <Search
              className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <input
              type="search"
              value={friendFilter}
              onChange={(e) => setFriendFilter(e.target.value)}
              disabled={inviting}
              placeholder="Lọc nhanh theo tên bạn bè..."
              aria-label="Lọc bạn bè để mời vào nhóm"
              className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-9 pr-9 text-sm text-ink focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
            {friendFilter.length > 0 && (
              <button
                type="button"
                onClick={() => setFriendFilter("")}
                aria-label="Xóa từ khóa lọc bạn bè"
                className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </div>

          {friendsLoading && friends.length === 0 ? (
            <div
              role="status"
              aria-label="Đang tải danh sách bạn bè"
              className="space-y-2"
            >
              {[0, 1, 2].map((i) => (
                <div
                  key={i}
                  className="h-12 animate-pulse rounded-xl bg-surface-muted/80"
                />
              ))}
            </div>
          ) : friendsError ? (
            <p role="alert" className="text-xs font-medium text-danger">
              {friendsError}
            </p>
          ) : friends.length === 0 ? (
            <EmptyState
              title="Bạn chưa có bạn bè nào để mời"
              description="Hãy kết bạn thêm tại mục Bạn bè rồi quay lại mời họ vào nhóm nhé."
              className="py-6"
            />
          ) : filteredFriends.length === 0 ? (
            <p className="py-6 text-center text-xs text-ink-muted">
              Không có bạn bè nào khớp với &ldquo;{friendFilter}&rdquo;.
            </p>
          ) : (
            <div className="max-h-64 space-y-1.5 overflow-y-auto rounded-xl border border-line bg-surface-muted/25 p-2">
              {filteredFriends.map((item) => {
                const alreadyInGroup = knownApprovedIds.has(item.user.id);
                const isSelected = selectedInviteIds.includes(item.user.id);
                const disabledByCap =
                  !isSelected &&
                  selectedInviteIds.length >= MAX_INVITE_PER_REQUEST;
                const isDisabled = inviting || alreadyInGroup || disabledByCap;

                return (
                  <label
                    key={item.user.id}
                    className={[
                      "flex items-center justify-between gap-3 rounded-xl border px-3 py-2 transition-colors",
                      alreadyInGroup
                        ? "cursor-default border-transparent bg-surface-muted/50 opacity-75"
                        : isSelected
                          ? "cursor-pointer border-brand bg-brand-soft/60"
                          : "cursor-pointer border-transparent bg-surface hover:border-line",
                      disabledByCap ? "cursor-not-allowed opacity-50" : "",
                    ].join(" ")}
                  >
                    <div className="flex min-w-0 items-center gap-2.5">
                      <input
                        type="checkbox"
                        checked={alreadyInGroup || isSelected}
                        disabled={isDisabled}
                        onChange={() => toggleInviteFriend(item.user.id)}
                        className="h-4 w-4 rounded border-line-strong text-brand focus:ring-brand"
                      />
                      <PresetAvatar
                        presetUrl={item.user.avatarUrl}
                        displayName={item.user.displayName}
                        username={item.user.username}
                        size="sm"
                      />
                      <div className="min-w-0">
                        <p className="truncate text-sm font-bold text-ink">
                          {item.user.displayName}
                        </p>
                        <p className="truncate text-xs text-ink-muted">
                          @{item.user.username}
                        </p>
                      </div>
                    </div>

                    {alreadyInGroup && (
                      <span className="shrink-0 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] font-semibold text-emerald-800">
                        Đã trong nhóm
                      </span>
                    )}
                  </label>
                );
              })}

              {friendsHasNext && (
                <div className="pt-1 text-center">
                  <button
                    type="button"
                    onClick={() =>
                      void loadFriendsForInvite(friendsPage + 1, true)
                    }
                    disabled={friendsLoading}
                    className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-line-strong bg-surface px-3 py-1 text-xs font-semibold text-ink hover:bg-surface-muted disabled:opacity-50"
                  >
                    {friendsLoading && (
                      <Loader2
                        className="h-3.5 w-3.5 animate-spin"
                        aria-hidden="true"
                      />
                    )}
                    <span>Tải thêm bạn bè</span>
                  </button>
                </div>
              )}
            </div>
          )}
        </div>
      </Modal>
    </section>
  );
}
