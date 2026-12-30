"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import {
  AlertCircle,
  Ban,
  Check,
  Loader2,
  MessageCircle,
  UserCheck,
  UserMinus,
  UserPlus,
  UserX,
  X,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi, friendApi } from "@/lib/endpoints";
import type { ProfileFriendshipStatus } from "@/lib/types/auth";

export type FriendRelationStatus = ProfileFriendshipStatus | "BLOCKED" | null;

export interface FriendActionButtonsProps {
  targetUserId: string;
  targetUsername: string;
  targetDisplayName?: string;
  friendshipStatus: FriendRelationStatus;
  onStatusChange?: (nextStatus: FriendRelationStatus) => void;
  /** Callback bổ sung khi vừa chặn thành công (ví dụ rời trang hồ sơ hoặc làm mới danh sách). */
  onBlocked?: () => void;
  compact?: boolean;
  className?: string;
}

type PendingAction =
  | "send"
  | "accept"
  | "reject"
  | "cancel"
  | "unfriend"
  | "block"
  | "unblock"
  | "message"
  | null;

type ConfirmDialogMode = "unfriend" | "block" | null;

/**
 * Cụm nút tương tác quan hệ bạn bè & chặn theo đúng trạng thái từ Backend (RULE-S01, RULE-S07).
 * Chỉ mở chat 1-1 khi 2 người đã là bạn bè ACCEPTED (Stranger DM Protection).
 */
export function FriendActionButtons({
  targetUserId,
  targetUsername,
  targetDisplayName,
  friendshipStatus,
  onStatusChange,
  onBlocked,
  compact = false,
  className = "",
}: FriendActionButtonsProps) {
  const router = useRouter();
  const [pendingAction, setPendingAction] = useState<PendingAction>(null);
  const [confirmMode, setConfirmMode] = useState<ConfirmDialogMode>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  if (!friendshipStatus || friendshipStatus === "SELF") {
    return null;
  }

  const isBusy = pendingAction !== null;
  const labelName = targetDisplayName?.trim() || `@${targetUsername}`;
  const buttonHeightClass = compact ? "min-h-9 px-3 py-1.5 text-xs" : "min-h-10 px-3.5 py-2 text-sm";

  async function runAction(
    action: Exclude<PendingAction, null>,
    task: () => Promise<void>
  ) {
    if (isBusy) return;
    setPendingAction(action);
    setErrorMessage(null);
    try {
      await task();
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể cập nhật trạng thái kết bạn lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setPendingAction(null);
    }
  }

  async function handleSendRequest() {
    await runAction("send", async () => {
      await friendApi.sendRequest({ targetUserId });
      onStatusChange?.("PENDING_OUTGOING");
    });
  }

  async function handleAcceptRequest() {
    await runAction("accept", async () => {
      await friendApi.acceptRequest(targetUserId);
      onStatusChange?.("ACCEPTED");
    });
  }

  async function handleRemoveOrReject(action: "reject" | "cancel" | "unfriend") {
    await runAction(action, async () => {
      await friendApi.removeFriendshipOrRequest(targetUserId);
      setConfirmMode(null);
      onStatusChange?.("NONE");
    });
  }

  async function handleConfirmBlock() {
    await runAction("block", async () => {
      await friendApi.blockUser(targetUserId);
      setConfirmMode(null);
      onStatusChange?.("BLOCKED");
      onBlocked?.();
    });
  }

  async function handleUnblock() {
    await runAction("unblock", async () => {
      await friendApi.unblockUser(targetUserId);
      onStatusChange?.("NONE");
    });
  }

  async function handleStartDirectMessage() {
    await runAction("message", async () => {
      const conversation = await chatApi.createConversation({
        type: "DIRECT",
        participantId: targetUserId,
      });
      router.push(
        `/messages?conversationId=${encodeURIComponent(conversation.id)}`
      );
    });
  }

  return (
    <div className={className}>
      <div className="flex flex-wrap items-center gap-2">
        {friendshipStatus === "NONE" && (
          <button
            type="button"
            onClick={handleSendRequest}
            disabled={isBusy}
            className={`inline-flex items-center justify-center gap-1.5 rounded-xl bg-brand font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60 ${buttonHeightClass}`}
          >
            {pendingAction === "send" ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <UserPlus className="h-4 w-4" aria-hidden="true" />
            )}
            <span>Kết bạn</span>
          </button>
        )}

        {friendshipStatus === "PENDING_OUTGOING" && (
          <button
            type="button"
            onClick={() => handleRemoveOrReject("cancel")}
            disabled={isBusy}
            className={`inline-flex items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-60 ${buttonHeightClass}`}
          >
            {pendingAction === "cancel" ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <UserX className="h-4 w-4 text-ink-muted" aria-hidden="true" />
            )}
            <span>Hủy lời mời</span>
          </button>
        )}

        {friendshipStatus === "PENDING_INCOMING" && (
          <>
            <button
              type="button"
              onClick={handleAcceptRequest}
              disabled={isBusy}
              className={`inline-flex items-center justify-center gap-1.5 rounded-xl bg-emerald-600 font-semibold text-white shadow-xs transition-colors hover:bg-emerald-700 disabled:opacity-60 ${buttonHeightClass}`}
            >
              {pendingAction === "accept" ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <Check className="h-4 w-4" aria-hidden="true" />
              )}
              <span>Chấp nhận</span>
            </button>
            <button
              type="button"
              onClick={() => handleRemoveOrReject("reject")}
              disabled={isBusy}
              className={`inline-flex items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-60 ${buttonHeightClass}`}
            >
              {pendingAction === "reject" ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <X className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              )}
              <span>Từ chối</span>
            </button>
          </>
        )}

        {friendshipStatus === "ACCEPTED" && (
          <>
            <button
              type="button"
              onClick={handleStartDirectMessage}
              disabled={isBusy}
              className={`inline-flex items-center justify-center gap-1.5 rounded-xl bg-brand font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60 ${buttonHeightClass}`}
            >
              {pendingAction === "message" ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <MessageCircle className="h-4 w-4" aria-hidden="true" />
              )}
              <span>Nhắn tin</span>
            </button>
            <button
              type="button"
              onClick={() => {
                setErrorMessage(null);
                setConfirmMode("unfriend");
              }}
              disabled={isBusy}
              className={`inline-flex items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-60 ${buttonHeightClass}`}
            >
              <UserMinus className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              <span>Hủy kết bạn</span>
            </button>
          </>
        )}

        {friendshipStatus === "BLOCKED" ? (
          <button
            type="button"
            onClick={handleUnblock}
            disabled={isBusy}
            className={`inline-flex items-center justify-center gap-1.5 rounded-xl border border-emerald-200 bg-emerald-50 font-semibold text-emerald-900 transition-colors hover:bg-emerald-100 disabled:opacity-60 ${buttonHeightClass}`}
          >
            {pendingAction === "unblock" ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <UserCheck className="h-4 w-4" aria-hidden="true" />
            )}
            <span>Bỏ chặn</span>
          </button>
        ) : (
          <button
            type="button"
            onClick={() => {
              setErrorMessage(null);
              setConfirmMode("block");
            }}
            disabled={isBusy}
            className={`inline-flex items-center justify-center gap-1.5 rounded-xl border border-rose-200 bg-rose-50/70 font-semibold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-60 ${buttonHeightClass}`}
          >
            <Ban className="h-4 w-4" aria-hidden="true" />
            <span>Chặn</span>
          </button>
        )}
      </div>

      {errorMessage && (
        <p
          role="alert"
          className="mt-2 flex items-start gap-1.5 text-xs font-medium text-danger"
        >
          <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span>{errorMessage}</span>
        </p>
      )}

      {/* Hộp thoại xác nhận Hủy kết bạn */}
      <Modal
        open={confirmMode === "unfriend"}
        onClose={() => {
          if (!isBusy) setConfirmMode(null);
        }}
        title="Xác nhận hủy kết bạn"
        description={`Bạn có chắc muốn hủy kết bạn với ${labelName} không? Sau khi hủy, hai bạn sẽ không thể nhắn tin 1–1 cho đến khi kết bạn lại.`}
        footer={
          <>
            <button
              type="button"
              onClick={() => setConfirmMode(null)}
              disabled={isBusy}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Giữ kết bạn
            </button>
            <button
              type="button"
              onClick={() => handleRemoveOrReject("unfriend")}
              disabled={isBusy}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-danger px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-red-700 disabled:opacity-60"
            >
              {pendingAction === "unfriend" && (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              )}
              <span>Hủy kết bạn</span>
            </button>
          </>
        }
      >
        <p className="text-sm text-ink-muted">
          Bạn vẫn có thể gửi lại lời mời kết bạn cho{" "}
          <strong className="font-semibold text-ink">{labelName}</strong> bất cứ
          lúc nào nếu muốn kết nối lại.
        </p>
      </Modal>

      {/* Hộp thoại xác nhận Chặn người dùng (RULE-S07) */}
      <Modal
        open={confirmMode === "block"}
        onClose={() => {
          if (!isBusy) setConfirmMode(null);
        }}
        title={`Chặn ${labelName}?`}
        description="Hành động chặn giúp bảo vệ không gian an toàn của bạn trên ViKids."
        footer={
          <>
            <button
              type="button"
              onClick={() => setConfirmMode(null)}
              disabled={isBusy}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Quay lại
            </button>
            <button
              type="button"
              onClick={handleConfirmBlock}
              disabled={isBusy}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-danger px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-red-700 disabled:opacity-60"
            >
              {pendingAction === "block" && (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              )}
              <span>Xác nhận chặn</span>
            </button>
          </>
        }
      >
        <ul className="space-y-2 text-sm text-ink-muted">
          <li>
            • Hai bạn sẽ tự động hủy kết bạn và không thể nhắn tin 1–1 hay gửi
            lời mời kết bạn/mời nhóm cho nhau.
          </li>
          <li>
            • Bài viết và hồ sơ cá nhân của hai bên sẽ được ẩn 2 chiều khỏi
            Bảng tin và tìm kiếm.
          </li>
          <li>
            • Nếu ở chung nhóm chat, tin nhắn của người này sẽ được che thành{" "}
            <span className="font-semibold text-ink">
              &ldquo;Tin nhắn từ người bạn đã chặn&rdquo;
            </span>
            . Bạn luôn có thể bỏ chặn tại trang Bạn bè.
          </li>
        </ul>
      </Modal>
    </div>
  );
}
