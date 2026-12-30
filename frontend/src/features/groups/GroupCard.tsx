"use client";

import { useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  ArrowRight,
  CheckCircle2,
  Clock,
  Crown,
  Globe,
  Loader2,
  Lock,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { groupApi } from "@/lib/endpoints";
import { formatNumber } from "@/lib/formatters";
import type { GroupResponse } from "@/lib/types/group";

export interface GroupCardProps {
  group: GroupResponse;
  onUpdated?: (updated: GroupResponse) => void;
  className?: string;
}

/**
 * Thẻ hiển thị một Nhóm cộng đồng trên trang khám phá (/groups).
 * Hỗ trợ thao tác nhanh (Tham gia / Gửi đơn / Hủy đơn / Vào nhóm) cho vai trò USER;
 * Guest chỉ xem metadata công khai và mở trang chi tiết nhóm (RULE-S01, RULE-S02).
 */
export function GroupCard({
  group,
  onUpdated,
  className = "",
}: GroupCardProps) {
  const { user, isAuthenticated } = useAuth();
  const isUserRole = isAuthenticated && user?.role === "USER";

  const [busy, setBusy] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const inFlightRef = useRef(false);

  const detailHref = `/groups/${encodeURIComponent(group.id)}`;
  const isPrivate = group.privacy === "PRIVATE";
  const isActive = group.status === "ACTIVE";
  const isOwner = group.myRole === "OWNER";

  async function handleJoin() {
    if (!isUserRole || !isActive || inFlightRef.current) {
      return;
    }
    inFlightRef.current = true;
    setBusy(true);
    setErrorMessage(null);
    try {
      const updated = await groupApi.joinGroup(group.id);
      onUpdated?.(updated);
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể tham gia nhóm lúc này. Bạn hãy thử lại nhé."
        )
      );
    } finally {
      inFlightRef.current = false;
      setBusy(false);
    }
  }

  async function handleCancelRequest() {
    if (!isUserRole || inFlightRef.current) {
      return;
    }
    inFlightRef.current = true;
    setBusy(true);
    setErrorMessage(null);
    try {
      // DELETE /api/v1/groups/{groupId}/leave hỗ trợ tự hủy đơn PENDING của chính người dùng
      await groupApi.leaveGroup(group.id);
      onUpdated?.({
        ...group,
        membershipStatus: "NONE",
        myRole: null,
      });
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể hủy đơn tham gia lúc này. Bạn hãy thử lại nhé."
        )
      );
    } finally {
      inFlightRef.current = false;
      setBusy(false);
    }
  }

  return (
    <article
      className={[
        "flex h-full flex-col justify-between rounded-2xl border border-line bg-surface p-4 shadow-card transition-shadow duration-200 hover:shadow-card-hover sm:p-5",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      <div>
        {/* Đầu thẻ: avatar preset, tên nhóm & nhãn chế độ riêng tư */}
        <div className="flex items-start gap-3.5">
          <Link href={detailHref} className="shrink-0 rounded-2xl">
            <PresetAvatar
              presetUrl={group.avatarUrl}
              displayName={group.name}
              size="lg"
              shape="rounded"
              isGroupFallback
            />
          </Link>

          <div className="min-w-0 flex-1">
            <Link
              href={detailHref}
              className="line-clamp-2 text-base font-bold leading-snug text-ink transition-colors hover:text-brand hover:underline"
            >
              {group.name}
            </Link>

            <div className="mt-1.5 flex flex-wrap items-center gap-1.5">
              <span
                className={[
                  "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold",
                  isPrivate
                    ? "border-indigo-200 bg-indigo-50 text-indigo-900"
                    : "border-sky-200 bg-sky-50 text-sky-900",
                ].join(" ")}
              >
                {isPrivate ? (
                  <Lock className="h-3 w-3 shrink-0" aria-hidden="true" />
                ) : (
                  <Globe className="h-3 w-3 shrink-0" aria-hidden="true" />
                )}
                <span>{isPrivate ? "Riêng tư" : "Công khai"}</span>
              </span>

              {isUserRole && isOwner && (
                <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-xs font-semibold text-amber-900">
                  <Crown className="h-3 w-3 shrink-0" aria-hidden="true" />
                  <span>Chủ nhóm</span>
                </span>
              )}

              {isUserRole &&
                !isOwner &&
                group.membershipStatus === "APPROVED" && (
                  <span className="inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 text-xs font-semibold text-emerald-900">
                    <CheckCircle2
                      className="h-3 w-3 shrink-0"
                      aria-hidden="true"
                    />
                    <span>Đã tham gia</span>
                  </span>
                )}

              {isUserRole && group.membershipStatus === "PENDING" && (
                <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-xs font-semibold text-amber-900">
                  <Clock className="h-3 w-3 shrink-0" aria-hidden="true" />
                  <span>Đang chờ duyệt</span>
                </span>
              )}
            </div>
          </div>
        </div>

        {/* Mô tả rút gọn & số lượng thành viên */}
        <p className="mt-3 line-clamp-2 text-sm leading-relaxed text-ink-muted">
          {group.description?.trim()
            ? group.description
            : "Không gian sinh hoạt chung an toàn và thân thiện dành cho học sinh ViKids."}
        </p>

        <div className="mt-3 flex items-center gap-1.5 text-xs font-semibold text-ink-muted">
          <Users className="h-4 w-4 shrink-0 text-brand" aria-hidden="true" />
          <span className="tabular-nums">
            {formatNumber(group.memberCount)} thành viên
          </span>
        </div>

        {errorMessage && (
          <div
            role="alert"
            className="mt-3 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
          >
            <AlertCircle
              className="mt-0.5 h-3.5 w-3.5 shrink-0 text-rose-700"
              aria-hidden="true"
            />
            <span>{errorMessage}</span>
          </div>
        )}
      </div>

      {/* Thanh hành động nhanh dưới thẻ */}
      <div className="mt-4 flex flex-wrap items-center gap-2 border-t border-line pt-3.5">
        {!isUserRole ? (
          <Link
            href={detailHref}
            className="inline-flex min-h-10 w-full items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
          >
            <span>Xem nhóm</span>
            <ArrowRight className="h-4 w-4" aria-hidden="true" />
          </Link>
        ) : group.membershipStatus === "APPROVED" ? (
          <Link
            href={detailHref}
            className="inline-flex min-h-10 w-full items-center justify-center gap-1.5 rounded-xl bg-brand-soft px-3.5 py-2 text-sm font-semibold text-blue-900 ring-1 ring-inset ring-blue-200 transition-colors hover:bg-blue-200/70"
          >
            <span>Vào nhóm</span>
            <ArrowRight className="h-4 w-4" aria-hidden="true" />
          </Link>
        ) : group.membershipStatus === "PENDING" ? (
          <>
            <button
              type="button"
              onClick={() => void handleCancelRequest()}
              disabled={busy}
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-sm font-semibold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-50"
            >
              {busy ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <X className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{busy ? "Đang hủy..." : "Hủy đơn"}</span>
            </button>
            <Link
              href={detailHref}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
            >
              Chi tiết
            </Link>
          </>
        ) : (
          <>
            <button
              type="button"
              onClick={() => void handleJoin()}
              disabled={busy || !isActive}
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-1.5 rounded-xl bg-brand px-3.5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
            >
              {busy ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <UserPlus className="h-4 w-4" aria-hidden="true" />
              )}
              <span>
                {busy
                  ? "Đang xử lý..."
                  : isPrivate
                    ? "Gửi đơn tham gia"
                    : "Tham gia"}
              </span>
            </button>
            <Link
              href={detailHref}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
            >
              Xem
            </Link>
          </>
        )}
      </div>
    </article>
  );
}
