"use client";

import {
  useEffect,
  useId,
  useState,
  type ChangeEvent,
  type FormEvent,
} from "react";
import {
  AlertCircle,
  Globe,
  Image as ImageIcon,
  Loader2,
  Lock,
  RefreshCw,
  Share2,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { ProtectedMediaImage } from "@/components/ui/ProtectedMediaImage";
import { useIdempotencyKey } from "@/hooks/useIdempotencyKey";
import { getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import { postApi } from "@/lib/endpoints";
import { formatDateTime, formatRelativeTime } from "@/lib/formatters";
import type { PostResponse } from "@/lib/types/content";
import { MAX_POST_BODY_LENGTH } from "./PostComposer";

export interface SharePostModalProps {
  open: boolean;
  post: PostResponse | null;
  onClose: () => void;
  /** Trả về bài chia sẻ mới tạo để cập nhật ngay lên Feed và tăng shareCount bài gốc. */
  onShared: (newPost: PostResponse) => void;
}

/**
 * Hộp thoại chia sẻ bài viết kèm caption tùy chọn (<= 5000 ký tự) và Idempotency-Key.
 * Tuân thủ RULE-S02: chặn chia sẻ bài viết thuộc nhóm cộng đồng PRIVATE.
 */
export function SharePostModal({
  open,
  post,
  onClose,
  onShared,
}: SharePostModalProps) {
  const { getKey, resetKey } = useIdempotencyKey();
  const captionId = useId();
  const counterId = useId();

  const [caption, setCaption] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // Làm mới trạng thái mỗi khi mở modal cho một bài viết khác
  useEffect(() => {
    if (open) {
      setCaption("");
      setErrorMessage(null);
      resetKey();
    }
  }, [open, post?.id, resetKey]);

  const isPrivateGroupPost = post?.group?.privacy === "PRIVATE";
  const charCount = caption.length;
  const isOverLimit = charCount > MAX_POST_BODY_LENGTH;
  const isNearLimit = !isOverLimit && charCount >= MAX_POST_BODY_LENGTH - 500;
  const canSubmit =
    Boolean(post) && !isPrivateGroupPost && !submitting && !isOverLimit;

  function handleCaptionChange(event: ChangeEvent<HTMLTextAreaElement>) {
    setCaption(event.target.value);
    setErrorMessage(null);
    resetKey();
  }

  async function submitShare() {
    if (!post || submitting) {
      return;
    }
    if (isPrivateGroupPost) {
      setErrorMessage("Không thể chia sẻ bài viết từ nhóm riêng tư ra bên ngoài.");
      return;
    }
    if (isOverLimit) {
      setErrorMessage(
        `Lời chia sẻ không được vượt quá ${MAX_POST_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);

    const trimmedCaption = caption.trim();
    const idempotencyKey = getKey();

    try {
      const created = await postApi.createPost(
        {
          body: trimmedCaption.length > 0 ? caption : null,
          sharedPostId: post.id,
        },
        idempotencyKey
      );
      resetKey();
      setCaption("");
      setErrorMessage(null);
      onShared(created);
      onClose();
    } catch (err) {
      if (isApiError(err) && err.errorCode === "IDEMPOTENCY_CONFLICT") {
        resetKey();
      }
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể chia sẻ bài viết lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  function handleFormSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void submitShare();
  }

  if (!post) {
    return null;
  }

  const previewMedia = post.media[0] ?? null;

  return (
    <Modal
      open={open}
      onClose={submitting ? () => undefined : onClose}
      title="Chia sẻ bài viết"
      description="Thêm vài dòng suy nghĩ của bạn trước khi chia sẻ lên bảng tin nhé."
      maxWidthClassName="max-w-xl"
      footer={
        <>
          <button
            type="button"
            onClick={onClose}
            disabled={submitting}
            className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
          >
            Hủy
          </button>
          <button
            type="button"
            onClick={() => void submitShare()}
            disabled={!canSubmit}
            className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
          >
            {submitting ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <Share2 className="h-4 w-4" aria-hidden="true" />
            )}
            <span>{submitting ? "Đang chia sẻ..." : "Chia sẻ ngay"}</span>
          </button>
        </>
      }
    >
      <form onSubmit={handleFormSubmit} noValidate className="space-y-4">
        {isPrivateGroupPost && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2.5 text-sm font-medium text-amber-900"
          >
            <Lock className="mt-0.5 h-4 w-4 shrink-0 text-amber-700" aria-hidden="true" />
            <span>
              Bài viết thuộc nhóm riêng tư nên không thể chia sẻ ra bảng tin bên ngoài.
            </span>
          </div>
        )}

        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <label
              htmlFor={captionId}
              className="text-sm font-semibold text-ink"
            >
              Lời chia sẻ (tùy chọn)
            </label>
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
              {MAX_POST_BODY_LENGTH.toLocaleString("vi-VN")}
            </span>
          </div>

          <textarea
            id={captionId}
            rows={3}
            value={caption}
            onChange={handleCaptionChange}
            disabled={submitting || isPrivateGroupPost}
            placeholder="Bạn nghĩ gì về bài viết này?"
            aria-invalid={isOverLimit}
            aria-describedby={counterId}
            className={[
              "w-full resize-y rounded-xl border bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:outline-none focus:ring-2",
              isOverLimit
                ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                : "border-line-strong focus:border-brand focus:ring-brand/20",
            ].join(" ")}
          />
        </div>

        {/* Khung xem trước bài viết gốc */}
        <div className="rounded-xl border border-line bg-surface-muted/45 p-3.5">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-ink-muted">
            <div className="flex min-w-0 items-center gap-1.5">
              <span className="truncate font-bold text-ink">
                {post.author.displayName}
              </span>
              <span className="truncate">@{post.author.username}</span>
              {post.group && (
                <span className="inline-flex items-center gap-1 rounded-full bg-surface px-2 py-0.5 text-[11px] font-semibold text-ink-muted border border-line">
                  {post.group.privacy === "PRIVATE" ? (
                    <Lock className="h-3 w-3" aria-hidden="true" />
                  ) : (
                    <Globe className="h-3 w-3" aria-hidden="true" />
                  )}
                  <span className="max-w-36 truncate">{post.group.name}</span>
                </span>
              )}
            </div>
            <time
              dateTime={post.createdAt}
              title={formatDateTime(post.createdAt)}
              className="shrink-0"
            >
              {formatRelativeTime(post.createdAt)}
            </time>
          </div>

          {post.body && (
            <p className="mt-2 line-clamp-4 whitespace-pre-line break-words text-sm text-ink">
              {post.body}
            </p>
          )}

          {previewMedia && (
            <div className="mt-2.5 flex items-center gap-3">
              <div className="w-24 shrink-0">
                <ProtectedMediaImage
                  src={previewMedia.url}
                  alt={`Ảnh minh họa bài viết của ${post.author.displayName}`}
                  requiresAuth={post.group?.privacy === "PRIVATE"}
                  aspectClassName="aspect-square"
                />
              </div>
              {post.media.length > 1 && (
                <span className="inline-flex items-center gap-1.5 rounded-lg border border-line bg-surface px-2.5 py-1 text-xs font-semibold text-ink-muted">
                  <ImageIcon className="h-3.5 w-3.5 text-brand" aria-hidden="true" />
                  <span>+{post.media.length - 1} ảnh khác</span>
                </span>
              )}
            </div>
          )}

          {!post.body && !previewMedia && post.sharedPost && (
            <p className="mt-2 text-xs italic text-ink-muted">
              Bài viết chia sẻ kèm nội dung lồng bên trong.
            </p>
          )}
        </div>

        {errorMessage && (
          <div
            role="alert"
            aria-live="assertive"
            className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-900 sm:text-sm"
          >
            <div className="flex items-start gap-2">
              <AlertCircle
                className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
                aria-hidden="true"
              />
              <span>{errorMessage}</span>
            </div>
            {canSubmit && (
              <button
                type="button"
                onClick={() => void submitShare()}
                className="inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-lg border border-rose-300 bg-white px-3 py-1 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100"
              >
                <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                <span>Thử lại</span>
              </button>
            )}
          </div>
        )}
      </form>
    </Modal>
  );
}
