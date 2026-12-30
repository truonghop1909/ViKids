"use client";

import {
  useEffect,
  useId,
  useState,
  type ChangeEvent,
  type FormEvent,
  type KeyboardEvent,
  type RefObject,
} from "react";
import {
  AlertCircle,
  CornerDownRight,
  Loader2,
  RefreshCw,
  Send,
  X,
} from "lucide-react";
import { useAuth } from "@/hooks/useAuth";
import { useIdempotencyKey } from "@/hooks/useIdempotencyKey";
import { getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import { commentApi } from "@/lib/endpoints";
import type { CommentResponse } from "@/lib/types/content";

export const MAX_COMMENT_BODY_LENGTH = 2000;

export interface CommentFormProps {
  postId: string;
  parentId?: string | null;
  replyToUsername?: string | null;
  onCancelReply?: () => void;
  onCreated: (comment: CommentResponse) => void;
  autoFocus?: boolean;
  placeholder?: string;
  compact?: boolean;
  textareaRef?: RefObject<HTMLTextAreaElement | null>;
  disabled?: boolean;
  className?: string;
}

/**
 * Form nhập bình luận mới hoặc phản hồi (body <= 2000 ký tự + Idempotency-Key chống gửi trùng — RULE-S06).
 * Chỉ hiển thị cho tài khoản vai trò USER (RULE-S01).
 */
export function CommentForm({
  postId,
  parentId = null,
  replyToUsername = null,
  onCancelReply,
  onCreated,
  autoFocus = false,
  placeholder,
  compact = false,
  textareaRef,
  disabled = false,
  className = "",
}: CommentFormProps) {
  const { user, isAuthenticated } = useAuth();
  const { getKey, resetKey } = useIdempotencyKey();

  const textareaId = useId();
  const counterId = useId();

  const [body, setBody] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // Đổi bài viết hoặc bình luận cha làm thay đổi request_hash -> reset Idempotency-Key tránh 409
  useEffect(() => {
    resetKey();
  }, [postId, parentId, resetKey]);

  if (!isAuthenticated || !user || user.role !== "USER") {
    return null;
  }

  const trimmedBody = body.trim();
  const charCount = body.length;
  const isOverLimit = charCount > MAX_COMMENT_BODY_LENGTH;
  const isNearLimit = !isOverLimit && charCount >= MAX_COMMENT_BODY_LENGTH - 200;
  const canSubmit =
    !disabled && !submitting && !isOverLimit && trimmedBody.length > 0;

  function handleChange(event: ChangeEvent<HTMLTextAreaElement>) {
    setBody(event.target.value);
    setErrorMessage(null);
    resetKey();
  }

  async function submitComment() {
    if (disabled || submitting) {
      return;
    }
    if (trimmedBody.length === 0) {
      setErrorMessage("Bạn hãy nhập nội dung bình luận nhé.");
      return;
    }
    if (isOverLimit) {
      setErrorMessage(
        `Nội dung bình luận không được vượt quá ${MAX_COMMENT_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);

    // Giữ nguyên Idempotency-Key qua các lần bấm Thử lại nếu lỗi mạng/5xx (RULE-S06)
    const idempotencyKey = getKey();

    try {
      const created = await commentApi.createComment(
        postId,
        {
          body,
          parentId: parentId ?? null,
        },
        idempotencyKey
      );
      resetKey();
      setBody("");
      setErrorMessage(null);
      onCreated(created);
    } catch (err) {
      if (isApiError(err) && err.errorCode === "IDEMPOTENCY_CONFLICT") {
        resetKey();
      }
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể gửi bình luận lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void submitComment();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter") {
      event.preventDefault();
      if (canSubmit) {
        void submitComment();
      }
    }
  }

  const resolvedPlaceholder =
    placeholder ??
    (replyToUsername
      ? `Viết phản hồi cho @${replyToUsername}...`
      : "Viết bình luận tích cực và thân thiện...");

  return (
    <form
      onSubmit={handleSubmit}
      noValidate
      className={[
        "rounded-2xl border border-line bg-surface",
        compact ? "p-3" : "p-4 shadow-card",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      {replyToUsername && (
        <div className="mb-2 flex items-center justify-between gap-2 rounded-xl bg-brand-soft/70 px-3 py-1.5 text-xs font-semibold text-blue-900">
          <span className="inline-flex min-w-0 items-center gap-1.5">
            <CornerDownRight className="h-3.5 w-3.5 shrink-0 text-brand" aria-hidden="true" />
            <span className="truncate">
              Đang trả lời <strong>@{replyToUsername}</strong>
            </span>
          </span>
          {onCancelReply && (
            <button
              type="button"
              onClick={onCancelReply}
              disabled={submitting}
              className="inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-0.5 text-xs font-bold text-blue-900 transition-colors hover:bg-blue-200/70 disabled:opacity-50"
            >
              <X className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Hủy</span>
            </button>
          )}
        </div>
      )}

      <label htmlFor={textareaId} className="sr-only">
        {replyToUsername
          ? `Nội dung phản hồi cho @${replyToUsername}`
          : "Nội dung bình luận"}
      </label>
      <textarea
        ref={textareaRef}
        id={textareaId}
        rows={compact ? 2 : 3}
        value={body}
        onChange={handleChange}
        onKeyDown={handleKeyDown}
        autoFocus={autoFocus}
        disabled={disabled || submitting}
        placeholder={resolvedPlaceholder}
        aria-invalid={isOverLimit}
        aria-describedby={counterId}
        className={[
          "w-full resize-y rounded-xl border bg-surface-muted/40 px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:bg-surface focus:outline-none focus:ring-2",
          isOverLimit
            ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
            : "border-line-strong focus:border-brand focus:ring-brand/20",
        ].join(" ")}
      />

      {errorMessage && (
        <div
          role="alert"
          aria-live="assertive"
          className="mt-2.5 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
        >
          <div className="flex items-start gap-1.5">
            <AlertCircle
              className="mt-0.5 h-3.5 w-3.5 shrink-0 text-rose-700"
              aria-hidden="true"
            />
            <span>{errorMessage}</span>
          </div>
          {canSubmit && (
            <button
              type="button"
              onClick={() => void submitComment()}
              className="inline-flex min-h-7 shrink-0 items-center gap-1 rounded-lg border border-rose-300 bg-white px-2.5 py-1 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100"
            >
              <RefreshCw className="h-3 w-3" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          )}
        </div>
      )}

      <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2">
        <span
          id={counterId}
          className={[
            "text-xs font-semibold tabular-nums",
            isOverLimit
              ? "text-danger"
              : isNearLimit
                ? "text-amber-700"
                : "text-ink-muted",
          ].join(" ")}
        >
          {charCount.toLocaleString("vi-VN")}/
          {MAX_COMMENT_BODY_LENGTH.toLocaleString("vi-VN")} ký tự
        </span>

        <div className="flex items-center gap-2">
          {replyToUsername && onCancelReply && (
            <button
              type="button"
              onClick={onCancelReply}
              disabled={submitting}
              className="inline-flex min-h-9 items-center justify-center rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Hủy
            </button>
          )}
          <button
            type="submit"
            disabled={!canSubmit}
            className="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50 sm:text-sm"
          >
            {submitting ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <Send className="h-3.5 w-3.5" aria-hidden="true" />
            )}
            <span>
              {submitting
                ? "Đang gửi..."
                : replyToUsername
                  ? "Gửi phản hồi"
                  : "Bình luận"}
            </span>
          </button>
        </div>
      </div>
    </form>
  );
}
