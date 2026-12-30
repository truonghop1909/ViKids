"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import {
  AlertCircle,
  AlertTriangle,
  ArrowLeft,
  Calendar,
  CheckCircle2,
  Clock,
  Crown,
  Flag,
  Globe,
  Loader2,
  Lock,
  LogIn,
  LogOut,
  Newspaper,
  Pencil,
  RefreshCw,
  Scale,
  ShieldAlert,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { Modal } from "@/components/ui/Modal";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { EditGroupModal } from "@/features/groups/EditGroupModal";
import { GroupFeed } from "@/features/groups/GroupFeed";
import { GroupMemberPanel } from "@/features/groups/GroupMemberPanel";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import { groupApi } from "@/lib/endpoints";
import { formatDate, formatNumber } from "@/lib/formatters";
import type { GroupResponse } from "@/lib/types/group";

type DetailTab = "feed" | "members";

function GroupDetailSkeleton() {
  return (
    <div
      role="status"
      aria-label="Đang tải thông tin nhóm cộng đồng"
      className="space-y-5"
    >
      <div className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-start">
          <div className="h-20 w-20 shrink-0 animate-pulse rounded-2xl bg-surface-muted sm:h-24 sm:w-24" />
          <div className="flex-1 space-y-3">
            <div className="h-7 w-64 animate-pulse rounded bg-surface-muted" />
            <div className="flex flex-wrap gap-2">
              <div className="h-6 w-24 animate-pulse rounded-full bg-surface-muted" />
              <div className="h-6 w-32 animate-pulse rounded-full bg-surface-muted" />
            </div>
            <div className="h-4 w-5/6 animate-pulse rounded bg-surface-muted" />
          </div>
        </div>
        <div className="mt-5 flex flex-wrap gap-2 border-t border-line pt-4">
          <div className="h-10 w-36 animate-pulse rounded-xl bg-surface-muted" />
          <div className="h-10 w-32 animate-pulse rounded-xl bg-surface-muted" />
        </div>
      </div>

      <div className="h-48 animate-pulse rounded-2xl border border-line bg-surface" />
    </div>
  );
}

function GroupDetailContent() {
  const params = useParams<{ groupId: string }>();
  const router = useRouter();
  const { user, isAuthenticated, isLoading: authLoading } = useAuth();
  const isUserRole = isAuthenticated && user?.role === "USER";

  const rawParam = Array.isArray(params?.groupId)
    ? params.groupId[0]
    : params?.groupId ?? "";
  let groupId = rawParam;
  try {
    groupId = decodeURIComponent(rawParam);
  } catch {
    groupId = rawParam;
  }

  const [group, setGroup] = useState<GroupResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [notFound, setNotFound] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [activeTab, setActiveTab] = useState<DetailTab>("feed");
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [actionNotice, setActionNotice] = useState<string | null>(null);

  const [editModalOpen, setEditModalOpen] = useState(false);
  const [leaveModalOpen, setLeaveModalOpen] = useState(false);
  const [leaveError, setLeaveError] = useState<string | null>(null);

  // Hook Chặng 5: thay nội dung 2 modal này bằng ReportModal / AppealModal (entityType="GROUP") tại P5-05
  const [reportModalOpen, setReportModalOpen] = useState(false);
  const [appealModalOpen, setAppealModalOpen] = useState(false);

  const requestSeqRef = useRef(0);

  const loadGroupDetail = useCallback(async () => {
    const currentSeq = ++requestSeqRef.current;
    if (!groupId) {
      setNotFound(true);
      setLoading(false);
      return;
    }

    setLoading(true);
    setNotFound(false);
    setLoadError(null);
    try {
      const detail = await groupApi.getGroupDetail(groupId);
      if (currentSeq !== requestSeqRef.current) {
        return;
      }
      setGroup(detail);
    } catch (err) {
      if (currentSeq !== requestSeqRef.current) {
        return;
      }
      if (isApiError(err) && err.status === 404) {
        setNotFound(true);
        setGroup(null);
      } else {
        setLoadError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải thông tin nhóm cộng đồng lúc này. Bạn hãy thử lại nhé."
          )
        );
      }
    } finally {
      if (currentSeq === requestSeqRef.current) {
        setLoading(false);
      }
    }
  }, [groupId]);

  useEffect(() => {
    // Chờ authLoading hoàn tất để đảm bảo gửi kèm Bearer token (nếu đã đăng nhập) cho nhóm PRIVATE/SUSPENDED
    if (authLoading) {
      return;
    }
    setActiveTab("feed");
    setActionError(null);
    setActionNotice(null);
    void loadGroupDetail();
  }, [authLoading, user?.id, loadGroupDetail]);

  useEffect(() => {
    if (!isUserRole && activeTab === "members") {
      setActiveTab("feed");
    }
  }, [isUserRole, activeTab]);

  async function handleJoinGroup() {
    if (!group || !isUserRole || group.status !== "ACTIVE" || actionBusy) {
      return;
    }
    setActionBusy(true);
    setActionError(null);
    setActionNotice(null);
    try {
      const updated = await groupApi.joinGroup(group.id);
      setGroup(updated);
      setActionNotice(
        updated.membershipStatus === "APPROVED"
          ? `Chào mừng bạn đã tham gia nhóm "${updated.name}"!`
          : "Đã gửi yêu cầu tham gia nhóm riêng tư. Vui lòng chờ Chủ nhóm duyệt nhé."
      );
    } catch (err) {
      setActionError(
        getFriendlyErrorMessage(
          err,
          "Không thể tham gia nhóm lúc này. Bạn hãy thử lại nhé."
        )
      );
    } finally {
      setActionBusy(false);
    }
  }

  async function handleCancelPending() {
    if (!group || !isUserRole || actionBusy) {
      return;
    }
    setActionBusy(true);
    setActionError(null);
    setActionNotice(null);
    try {
      await groupApi.leaveGroup(group.id);
      setGroup((prev) =>
        prev
          ? {
              ...prev,
              membershipStatus: "NONE",
              myRole: null,
            }
          : prev
      );
      setActionNotice("Đã hủy yêu cầu tham gia nhóm.");
    } catch (err) {
      setActionError(
        getFriendlyErrorMessage(
          err,
          "Không thể hủy đơn tham gia lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setActionBusy(false);
    }
  }

  async function handleConfirmLeaveGroup() {
    if (!group || !isUserRole || actionBusy) {
      return;
    }
    setActionBusy(true);
    setLeaveError(null);
    setActionNotice(null);
    const wasLastMember = group.memberCount <= 1;
    try {
      await groupApi.leaveGroup(group.id);
      setLeaveModalOpen(false);
      if (wasLastMember) {
        // Thành viên cuối cùng rời đi -> Backend chuyển nhóm sang ARCHIVED (404), quay về danh sách nhóm
        router.push("/groups");
        return;
      }
      setActiveTab("feed");
      setGroup((prev) =>
        prev
          ? {
              ...prev,
              membershipStatus: "NONE",
              myRole: null,
              memberCount: Math.max(0, prev.memberCount - 1),
            }
          : prev
      );
      setActionNotice("Bạn đã rời khỏi nhóm cộng đồng.");
    } catch (err) {
      setLeaveError(
        getFriendlyErrorMessage(
          err,
          "Không thể rời khỏi nhóm lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setActionBusy(false);
    }
  }

  function handleMemberCountChange(delta: number) {
    setGroup((prev) =>
      prev
        ? {
            ...prev,
            memberCount: Math.max(0, prev.memberCount + delta),
          }
        : prev
    );
  }

  if (authLoading || loading) {
    return (
      <main className="mx-auto w-full max-w-5xl px-4 py-6 sm:px-6 sm:py-8">
        <GroupDetailSkeleton />
      </main>
    );
  }

  if (notFound || !group) {
    return (
      <main className="mx-auto flex w-full max-w-lg flex-col items-center px-4 py-14 text-center sm:px-6">
        <div className="w-full rounded-2xl border border-line bg-surface p-6 shadow-card sm:p-8">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl bg-surface-muted text-ink-muted">
            <Users className="h-6 w-6" aria-hidden="true" />
          </div>
          <h1 className="mt-4 text-xl font-bold text-ink">
            Không tìm thấy nhóm cộng đồng
          </h1>
          <p className="mt-2 text-sm text-ink-muted">
            Nhóm cộng đồng này không tồn tại, đã được lưu trữ hoặc hiện không
            còn hiển thị.
          </p>
          <div className="mt-6">
            <Link
              href="/groups"
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
            >
              <ArrowLeft className="h-4 w-4" aria-hidden="true" />
              <span>Quay về danh sách nhóm</span>
            </Link>
          </div>
        </div>
      </main>
    );
  }

  if (loadError) {
    return (
      <main className="mx-auto flex w-full max-w-lg flex-col items-center px-4 py-14 text-center sm:px-6">
        <div
          role="alert"
          className="w-full rounded-2xl border border-rose-200 bg-rose-50/70 p-6 sm:p-8"
        >
          <AlertCircle
            className="mx-auto h-10 w-10 text-rose-700"
            aria-hidden="true"
          />
          <h1 className="mt-3 text-lg font-bold text-rose-950">
            Không thể tải nhóm cộng đồng
          </h1>
          <p className="mt-1.5 text-sm text-rose-900/90">{loadError}</p>
          <div className="mt-5 flex flex-wrap items-center justify-center gap-2.5">
            <button
              type="button"
              onClick={() => void loadGroupDetail()}
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
            <Link
              href="/groups"
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink hover:bg-surface-muted"
            >
              <ArrowLeft className="h-4 w-4" aria-hidden="true" />
              <span>Danh sách nhóm</span>
            </Link>
          </div>
        </div>
      </main>
    );
  }

  const isSuspended = group.status === "SUSPENDED";
  const isActive = group.status === "ACTIVE";
  const isPrivate = group.privacy === "PRIVATE";
  const isApprovedMember = group.membershipStatus === "APPROVED";
  const isOwner = group.myRole === "OWNER";

  // RULE-S02: chặn hoàn toàn gọi listGroupPosts / listMembers khi nhóm SUSPENDED hoặc PRIVATE mà chưa là thành viên APPROVED
  const isPrivateLockedForViewer =
    isActive && isPrivate && !isApprovedMember;
  const canViewGroupContent = isActive && (!isPrivate || isApprovedMember);
  // API GET /api/v1/groups/{id}/members yêu cầu tài khoản USER đăng nhập (không mở cho Guest)
  const canViewMembersTab = canViewGroupContent && isUserRole;

  const loginNextHref = `/login?next=${encodeURIComponent(`/groups/${group.id}`)}`;

  return (
    <main className="mx-auto w-full max-w-5xl px-4 py-6 sm:px-6 sm:py-8">
      {/* Điều hướng quay lại */}
      <div className="mb-4">
        <Link
          href="/groups"
          className="inline-flex items-center gap-1.5 rounded-xl px-2 py-1 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface hover:text-brand"
        >
          <ArrowLeft className="h-4 w-4" aria-hidden="true" />
          <span>Quay lại Nhóm cộng đồng</span>
        </Link>
      </div>

      {/* Header chi tiết nhóm */}
      <section className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-start">
          <PresetAvatar
            presetUrl={group.avatarUrl}
            displayName={group.name}
            size="xl"
            shape="rounded"
            isGroupFallback
          />

          <div className="min-w-0 flex-1">
            <h1 className="text-2xl font-extrabold tracking-tight text-ink sm:text-3xl">
              {group.name}
            </h1>

            <div className="mt-2 flex flex-wrap items-center gap-2">
              <span
                className={[
                  "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold",
                  isPrivate
                    ? "border-indigo-200 bg-indigo-50 text-indigo-900"
                    : "border-sky-200 bg-sky-50 text-sky-900",
                ].join(" ")}
              >
                {isPrivate ? (
                  <Lock className="h-3.5 w-3.5" aria-hidden="true" />
                ) : (
                  <Globe className="h-3.5 w-3.5" aria-hidden="true" />
                )}
                <span>{isPrivate ? "Nhóm riêng tư" : "Nhóm công khai"}</span>
              </span>

              {isSuspended && (
                <span className="inline-flex items-center gap-1 rounded-full border border-rose-300 bg-rose-100 px-2.5 py-0.5 text-xs font-bold text-rose-900">
                  <ShieldAlert className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Đang bị đình chỉ</span>
                </span>
              )}

              {isUserRole && isOwner && (
                <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-xs font-bold text-amber-900">
                  <Crown className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Chủ nhóm</span>
                </span>
              )}

              {isUserRole && !isOwner && isApprovedMember && (
                <span className="inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 text-xs font-semibold text-emerald-900">
                  <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Thành viên</span>
                </span>
              )}

              {isUserRole && group.membershipStatus === "PENDING" && (
                <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-xs font-semibold text-amber-900">
                  <Clock className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Đang chờ duyệt</span>
                </span>
              )}
            </div>

            {group.description?.trim() && (
              <p className="mt-3 whitespace-pre-wrap break-words text-sm leading-relaxed text-ink-muted">
                {group.description}
              </p>
            )}

            <div className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-1.5 text-xs font-semibold text-ink-muted">
              <span className="inline-flex items-center gap-1.5">
                <Users className="h-4 w-4 text-brand" aria-hidden="true" />
                <span className="tabular-nums">
                  {formatNumber(group.memberCount)} thành viên
                </span>
              </span>
              <span className="inline-flex items-center gap-1.5">
                <Calendar className="h-4 w-4 text-ink-muted" aria-hidden="true" />
                <span>Tạo ngày {formatDate(group.createdAt)}</span>
              </span>
            </div>
          </div>
        </div>

        {/* Cụm nút hành động theo vai trò & trạng thái nhóm */}
        <div className="mt-5 flex flex-wrap items-center gap-2.5 border-t border-line pt-4">
          {!isAuthenticated ? (
            <Link
              href={loginNextHref}
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
            >
              <LogIn className="h-4 w-4" aria-hidden="true" />
              <span>Đăng nhập để tham gia nhóm</span>
            </Link>
          ) : isUserRole && isActive ? (
            <>
              {group.membershipStatus === "NONE" && (
                <button
                  type="button"
                  onClick={() => void handleJoinGroup()}
                  disabled={actionBusy}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
                >
                  {actionBusy ? (
                    <Loader2
                      className="h-4 w-4 animate-spin"
                      aria-hidden="true"
                    />
                  ) : (
                    <UserPlus className="h-4 w-4" aria-hidden="true" />
                  )}
                  <span>
                    {actionBusy
                      ? "Đang xử lý..."
                      : isPrivate
                        ? "Gửi đơn tham gia"
                        : "Tham gia nhóm"}
                  </span>
                </button>
              )}

              {group.membershipStatus === "PENDING" && (
                <button
                  type="button"
                  onClick={() => void handleCancelPending()}
                  disabled={actionBusy}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50 px-4 py-2 text-sm font-semibold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-50"
                >
                  {actionBusy ? (
                    <Loader2
                      className="h-4 w-4 animate-spin"
                      aria-hidden="true"
                    />
                  ) : (
                    <X className="h-4 w-4" aria-hidden="true" />
                  )}
                  <span>
                    {actionBusy ? "Đang hủy..." : "Hủy đơn tham gia"}
                  </span>
                </button>
              )}

              {isApprovedMember && isOwner && (
                <button
                  type="button"
                  onClick={() => setEditModalOpen(true)}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  <Pencil className="h-4 w-4 text-brand" aria-hidden="true" />
                  <span>Chỉnh sửa nhóm</span>
                </button>
              )}

              {isApprovedMember && (
                <button
                  type="button"
                  onClick={() => {
                    setLeaveError(null);
                    setLeaveModalOpen(true);
                  }}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50 px-4 py-2 text-sm font-semibold text-rose-800 transition-colors hover:bg-rose-100"
                >
                  <LogOut className="h-4 w-4" aria-hidden="true" />
                  <span>Rời nhóm</span>
                </button>
              )}

              {/* Điểm nối ReportModal(entityType="GROUP") ở Chặng 5 */}
              <button
                type="button"
                onClick={() => setReportModalOpen(true)}
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink-muted transition-colors hover:border-amber-300 hover:bg-amber-50 hover:text-amber-900 sm:ml-auto"
              >
                <Flag className="h-4 w-4" aria-hidden="true" />
                <span>Báo cáo nhóm</span>
              </button>
            </>
          ) : isUserRole && isSuspended && isOwner ? (
            // Điểm nối AppealModal(entityType="GROUP") ở Chặng 5
            <button
              type="button"
              onClick={() => setAppealModalOpen(true)}
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
            >
              <Scale className="h-4 w-4" aria-hidden="true" />
              <span>Gửi kháng nghị nhóm</span>
            </button>
          ) : null}
        </div>

        {/* Thông báo kết quả / lỗi thao tác nhanh */}
        {actionNotice && (
          <div
            role="status"
            aria-live="polite"
            className="mt-4 flex items-center justify-between gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2.5 text-sm font-medium text-emerald-950"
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
            className="mt-4 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-900"
          >
            <AlertCircle
              className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
              aria-hidden="true"
            />
            <span>{actionError}</span>
          </div>
        )}
      </section>

      {/* Phân nhánh nội dung nhóm theo trạng thái SUSPENDED / PRIVATE khóa / hoạt động bình thường */}
      <div className="mt-5">
        {isSuspended ? (
          <section
            role="alert"
            className="rounded-2xl border border-rose-200 bg-rose-50/90 p-6 shadow-card"
          >
            <div className="flex flex-col gap-4 sm:flex-row sm:items-start">
              <span className="flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl bg-rose-100 text-rose-700">
                <ShieldAlert className="h-6 w-6" aria-hidden="true" />
              </span>
              <div className="min-w-0 flex-1 space-y-2">
                <h2 className="text-lg font-bold text-rose-950">
                  Nhóm cộng đồng này đang bị đình chỉ
                </h2>
                <p className="text-sm leading-relaxed text-rose-900/90">
                  Nhóm đã tạm ngừng hoạt động do vi phạm tiêu chuẩn cộng đồng an
                  toàn của ViKids. Toàn bộ bài viết, danh sách thành viên và các
                  thao tác đăng bài, chỉnh sửa hoặc rời nhóm hiện đang bị khóa.
                </p>
                {isOwner && (
                  <p className="text-sm font-medium text-rose-950">
                    Nếu bạn cho rằng quyết định này có nhầm lẫn, bạn có thể gửi
                    kháng nghị để đội ngũ Kiểm duyệt viên 24/7 xem xét khôi phục
                    nhóm.
                  </p>
                )}
              </div>
            </div>
          </section>
        ) : isPrivateLockedForViewer ? (
          <section className="flex flex-col items-center rounded-2xl border border-indigo-200 bg-indigo-50/50 px-6 py-10 text-center shadow-card">
            <span className="flex h-14 w-14 items-center justify-center rounded-2xl bg-indigo-100 text-indigo-800">
              <Lock className="h-7 w-7" aria-hidden="true" />
            </span>
            <h2 className="mt-4 text-lg font-bold text-ink">
              Đây là nhóm cộng đồng riêng tư
            </h2>
            <p className="mt-2 max-w-md text-sm leading-relaxed text-ink-muted">
              {!isAuthenticated
                ? "Chỉ thành viên đã được Chủ nhóm duyệt mới có thể xem bài viết và danh sách thành viên. Hãy đăng nhập tài khoản học sinh để gửi yêu cầu tham gia."
                : group.membershipStatus === "PENDING"
                  ? "Yêu cầu tham gia nhóm của bạn đã được gửi và đang chờ Chủ nhóm phê duyệt. Bạn sẽ xem được bảng tin ngay khi được chấp nhận."
                  : "Hãy gửi đơn xin tham gia và chờ Chủ nhóm duyệt để xem bảng tin, đăng bài và kết nối cùng thành viên trong nhóm."}
            </p>

            <div className="mt-5">
              {!isAuthenticated ? (
                <Link
                  href={loginNextHref}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
                >
                  <LogIn className="h-4 w-4" aria-hidden="true" />
                  <span>Đăng nhập để gửi đơn</span>
                </Link>
              ) : group.membershipStatus === "PENDING" ? (
                <button
                  type="button"
                  onClick={() => void handleCancelPending()}
                  disabled={actionBusy}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-rose-200 bg-white px-4 py-2 text-sm font-semibold text-rose-800 transition-colors hover:bg-rose-50 disabled:opacity-50"
                >
                  {actionBusy ? (
                    <Loader2
                      className="h-4 w-4 animate-spin"
                      aria-hidden="true"
                    />
                  ) : (
                    <X className="h-4 w-4" aria-hidden="true" />
                  )}
                  <span>Hủy đơn đang chờ duyệt</span>
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => void handleJoinGroup()}
                  disabled={actionBusy}
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
                >
                  {actionBusy ? (
                    <Loader2
                      className="h-4 w-4 animate-spin"
                      aria-hidden="true"
                    />
                  ) : (
                    <UserPlus className="h-4 w-4" aria-hidden="true" />
                  )}
                  <span>Gửi đơn tham gia nhóm</span>
                </button>
              )}
            </div>
          </section>
        ) : canViewGroupContent ? (
          <div className="space-y-4">
            {/* Thanh chuyển tab Bảng tin nhóm / Thành viên (ẩn tab Thành viên với Guest) */}
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-line bg-surface p-2 shadow-card">
              <div
                role="tablist"
                aria-label="Khu vực nội dung nhóm"
                className="inline-flex w-full gap-1 sm:w-auto"
              >
                <button
                  type="button"
                  role="tab"
                  aria-selected={activeTab === "feed"}
                  onClick={() => setActiveTab("feed")}
                  className={[
                    "inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-4 py-2 text-sm font-semibold transition-colors sm:flex-none",
                    activeTab === "feed"
                      ? "bg-brand-soft text-blue-900 ring-1 ring-inset ring-blue-200"
                      : "text-ink-muted hover:bg-surface-muted hover:text-ink",
                  ].join(" ")}
                >
                  <Newspaper className="h-4 w-4" aria-hidden="true" />
                  <span>Bảng tin nhóm</span>
                </button>

                {canViewMembersTab && (
                  <button
                    type="button"
                    role="tab"
                    aria-selected={activeTab === "members"}
                    onClick={() => setActiveTab("members")}
                    className={[
                      "inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-4 py-2 text-sm font-semibold transition-colors sm:flex-none",
                      activeTab === "members"
                        ? "bg-brand-soft text-blue-900 ring-1 ring-inset ring-blue-200"
                        : "text-ink-muted hover:bg-surface-muted hover:text-ink",
                    ].join(" ")}
                  >
                    <Users className="h-4 w-4" aria-hidden="true" />
                    <span>Thành viên ({formatNumber(group.memberCount)})</span>
                  </button>
                )}
              </div>

              {!isAuthenticated && (
                <p className="px-2 text-xs text-ink-muted">
                  Đăng nhập tài khoản học sinh để đăng bài và xem danh sách
                  thành viên.
                </p>
              )}
            </div>

            {activeTab === "feed" || !canViewMembersTab ? (
              <GroupFeed group={group} isApprovedMember={isApprovedMember} />
            ) : (
              <GroupMemberPanel
                group={group}
                onMemberCountChange={handleMemberCountChange}
                onGroupUpdated={(updated) => setGroup(updated)}
              />
            )}
          </div>
        ) : null}
      </div>

      {/* Modal chỉnh sửa thông tin nhóm (OWNER & ACTIVE) */}
      {isUserRole && isActive && isOwner && (
        <EditGroupModal
          open={editModalOpen}
          group={group}
          onClose={() => setEditModalOpen(false)}
          onUpdated={(updated) => {
            setGroup(updated);
            setActionNotice("Đã cập nhật thông tin nhóm cộng đồng thành công.");
          }}
        />
      )}

      {/* Modal xác nhận rời nhóm */}
      <Modal
        open={leaveModalOpen}
        onClose={() => {
          if (!actionBusy) setLeaveModalOpen(false);
        }}
        title="Rời khỏi nhóm cộng đồng?"
        description="Xác nhận trước khi rời nhóm để không làm gián đoạn hoạt động cộng đồng."
        maxWidthClassName="max-w-md"
        footer={
          <>
            <button
              type="button"
              onClick={() => setLeaveModalOpen(false)}
              disabled={actionBusy}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Ở lại nhóm
            </button>
            <button
              type="button"
              onClick={() => void handleConfirmLeaveGroup()}
              disabled={actionBusy}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-danger px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-rose-700 disabled:opacity-50"
            >
              {actionBusy ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <LogOut className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{actionBusy ? "Đang rời nhóm..." : "Xác nhận rời nhóm"}</span>
            </button>
          </>
        }
      >
        <div className="space-y-3 text-sm text-ink-muted">
          <p>
            Bạn có chắc chắn muốn rời khỏi nhóm{" "}
            <strong className="font-bold text-ink">{group.name}</strong> không?
          </p>

          {isOwner && (
            <div className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2.5 text-xs leading-relaxed font-medium text-amber-950">
              <AlertTriangle
                className="mt-0.5 h-4 w-4 shrink-0 text-amber-700"
                aria-hidden="true"
              />
              <span>
                {group.memberCount > 1
                  ? "Bạn đang là Chủ nhóm. Khi bạn rời đi, quyền Chủ nhóm sẽ tự động chuyển giao cho thành viên tham gia sớm nhất."
                  : "Bạn là thành viên cuối cùng của nhóm. Khi bạn rời đi, nhóm sẽ chuyển sang trạng thái lưu trữ (ARCHIVED) và đóng lại."}
              </span>
            </div>
          )}

          {leaveError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
            >
              <AlertCircle
                className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
                aria-hidden="true"
              />
              <span>{leaveError}</span>
            </div>
          )}
        </div>
      </Modal>

      {/* Modal placeholder Báo cáo nhóm (hook sẵn sàng cho ReportModal ở Chặng 5 P5-05) */}
      <Modal
        open={reportModalOpen}
        onClose={() => setReportModalOpen(false)}
        title="Báo cáo nhóm cộng đồng"
        description={`Gửi báo cáo an toàn cho nhóm "${group.name}" tới đội ngũ Kiểm duyệt viên 24/7.`}
        maxWidthClassName="max-w-md"
        footer={
          <button
            type="button"
            onClick={() => setReportModalOpen(false)}
            className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
          >
            Đã hiểu
          </button>
        }
      >
        <div className="space-y-2.5 text-sm text-ink-muted">
          <p>
            Tính năng gửi báo cáo nhóm (<code>entityType = GROUP</code>) đang
            được kích hoạt đầy đủ ở <strong>Chặng 5</strong> cùng bàn làm việc
            Kiểm duyệt viên 24/7.
          </p>
          <p className="text-xs text-ink-muted">
            Mọi báo cáo sau khi gửi sẽ chỉ đưa vào hàng chờ ưu tiên để kiểm
            duyệt viên người Việt thẩm định công bằng, không tự động đình chỉ
            nhóm oan.
          </p>
        </div>
      </Modal>

      {/* Modal placeholder Kháng nghị nhóm (hook sẵn sàng cho AppealModal ở Chặng 5 P5-05) */}
      <Modal
        open={appealModalOpen}
        onClose={() => setAppealModalOpen(false)}
        title="Gửi kháng nghị khôi phục nhóm"
        description={`Gửi yêu cầu xem xét lại trạng thái đình chỉ của nhóm "${group.name}".`}
        maxWidthClassName="max-w-md"
        footer={
          <button
            type="button"
            onClick={() => setAppealModalOpen(false)}
            className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
          >
            Đã hiểu
          </button>
        }
      >
        <div className="space-y-2.5 text-sm text-ink-muted">
          <p>
            Biểu mẫu gửi kháng nghị nhóm (<code>entityType = GROUP</code>) sẽ
            được nối trực tiếp với <code>POST /api/v1/appeals</code> ở{" "}
            <strong>Chặng 5</strong> để Kiểm duyệt viên 24/7 ưu tiên xử lý.
          </p>
        </div>
      </Modal>
    </main>
  );
}

export default function GroupDetailPage() {
  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
      <GroupDetailContent />
    </RoleGuard>
  );
}
