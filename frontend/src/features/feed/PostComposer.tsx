"use client";

import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
} from "react";
import {
  AlertCircle,
  CheckCircle2,
  ImagePlus,
  Loader2,
  RefreshCw,
  Send,
  UsersRound,
  X,
} from "lucide-react";
import { useAuth } from "@/hooks/useAuth";
import { useIdempotencyKey } from "@/hooks/useIdempotencyKey";
import {
  generateUuidV4,
  getFriendlyErrorMessage,
  isApiError,
} from "@/lib/api-client";
import { mediaApi, postApi } from "@/lib/endpoints";
import {
  ALLOWED_IMAGE_ACCEPT,
  compressImageIfNeeded,
  formatFileSize,
  validateImageFile,
} from "@/lib/image-compression";
import type { CreatePostRequest, PostResponse } from "@/lib/types/content";

export const MAX_POST_BODY_LENGTH = 5000;
export const MAX_POST_IMAGES = 4;

export interface PostComposerProps {
  /** Truyền khi đăng bài trong Nhóm cộng đồng (tái sử dụng tại P2-15). */
  groupId?: string | null;
  groupName?: string;
  placeholder?: string;
  onPostCreated?: (post: PostResponse) => void;
  className?: string;
}

type AttachmentStatus = "compressing" | "uploading" | "ready" | "error";

interface ComposerAttachment {
  localId: string;
  file: File;
  previewUrl: string;
  status: AttachmentStatus;
  mediaId: string | null;
  errorMessage: string | null;
  originalBytes: number;
  finalBytes: number | null;
  wasCompressed: boolean;
}

function getInitials(displayName: string, username: string): string {
  const source = (displayName || username || "V").trim();
  const parts = source.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase();
  }
  return source.slice(0, 2).toUpperCase();
}

/**
 * Bộ soạn bài viết 100% Publish-First (text <= 5000 ký tự, tối đa 4 ảnh tự nén <= 5MB + Idempotency-Key).
 * Chỉ hiển thị cho tài khoản vai trò USER (RULE-S01).
 */
export function PostComposer({
  groupId = null,
  groupName,
  placeholder,
  onPostCreated,
  className = "",
}: PostComposerProps) {
  const { user, isAuthenticated } = useAuth();
  const { getKey, resetKey } = useIdempotencyKey();

  const textareaId = useId();
  const fileInputId = useId();
  const counterId = useId();
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const [body, setBody] = useState("");
  const [attachments, setAttachments] = useState<ComposerAttachment[]>([]);
  const [selectionNotice, setSelectionNotice] = useState<string | null>(null);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [avatarError, setAvatarError] = useState(false);

  useEffect(() => {
    setAvatarError(false);
  }, [user?.avatarUrl]);

  // Theo dõi các tệp còn sống và dọn sạch toàn bộ objectURL khi unmount để tránh rò rỉ bộ nhớ
  const activeAttachmentIdsRef = useRef<Set<string>>(new Set());
  const previewUrlsRef = useRef<Set<string>>(new Set());

  const revokePreviewUrl = useCallback((url: string) => {
    if (previewUrlsRef.current.has(url)) {
      URL.revokeObjectURL(url);
      previewUrlsRef.current.delete(url);
    }
  }, []);

  useEffect(() => {
    const activeIds = activeAttachmentIdsRef.current;
    const previewUrls = previewUrlsRef.current;
    return () => {
      activeIds.clear();
      for (const url of previewUrls) {
        URL.revokeObjectURL(url);
      }
      previewUrls.clear();
    };
  }, []);

  // Đổi nhóm mục tiêu sẽ làm đổi payload -> cần reset Idempotency-Key tránh 409 IDEMPOTENCY_CONFLICT
  useEffect(() => {
    resetKey();
  }, [groupId, resetKey]);

  const processAndUploadAttachment = useCallback(
    async (localId: string, file: File) => {
      setAttachments((prev) =>
        prev.map((item) =>
          item.localId === localId
            ? {
                ...item,
                status: "compressing",
                errorMessage: null,
              }
            : item
        )
      );

      try {
        const result = await compressImageIfNeeded(file);
        if (!activeAttachmentIdsRef.current.has(localId)) {
          return;
        }

        setAttachments((prev) =>
          prev.map((item) =>
            item.localId === localId
              ? {
                  ...item,
                  status: "uploading",
                  finalBytes: result.finalBytes,
                  wasCompressed: result.compressed,
                }
              : item
          )
        );

        const uploaded = await mediaApi.uploadImage(
          result.file,
          result.file.name
        );
        if (!activeAttachmentIdsRef.current.has(localId)) {
          return;
        }

        // Danh sách mediaIds vừa thay đổi -> reset Idempotency-Key để lần đăng mới sinh key mới
        resetKey();
        setAttachments((prev) =>
          prev.map((item) =>
            item.localId === localId
              ? {
                  ...item,
                  status: "ready",
                  mediaId: uploaded.id,
                  finalBytes: uploaded.fileSizeBytes,
                  errorMessage: null,
                }
              : item
          )
        );
      } catch (err) {
        if (!activeAttachmentIdsRef.current.has(localId)) {
          return;
        }
        const message = getFriendlyErrorMessage(
          err,
          "Không thể tải ảnh lên. Bạn hãy thử lại nhé."
        );
        setAttachments((prev) =>
          prev.map((item) =>
            item.localId === localId
              ? {
                  ...item,
                  status: "error",
                  mediaId: null,
                  errorMessage: message,
                }
              : item
          )
        );
      }
    },
    [resetKey]
  );

  if (!isAuthenticated || !user || user.role !== "USER") {
    return null;
  }

  const trimmedBody = body.trim();
  const charCount = body.length;
  const isOverLimit = charCount > MAX_POST_BODY_LENGTH;
  const isNearLimit = !isOverLimit && charCount >= MAX_POST_BODY_LENGTH - 500;

  const readyMediaIds = attachments
    .filter((item) => item.status === "ready" && item.mediaId !== null)
    .map((item) => item.mediaId as string);
  const hasUploadingImages = attachments.some(
    (item) => item.status === "compressing" || item.status === "uploading"
  );
  const hasFailedImages = attachments.some((item) => item.status === "error");
  const canAddMoreImages = attachments.length < MAX_POST_IMAGES && !submitting;
  const canSubmit =
    !submitting &&
    !isOverLimit &&
    !hasUploadingImages &&
    !hasFailedImages &&
    (trimmedBody.length > 0 || readyMediaIds.length > 0);

  function handleBodyChange(event: ChangeEvent<HTMLTextAreaElement>) {
    setBody(event.target.value);
    setSubmitError(null);
    resetKey();
  }

  function handleSelectFiles(event: ChangeEvent<HTMLInputElement>) {
    const fileList = event.target.files;
    if (!fileList || fileList.length === 0) {
      return;
    }

    const pickedFiles = Array.from(fileList);
    // Reset input value để người dùng có thể chọn lại cùng 1 tệp sau khi gỡ
    event.target.value = "";

    const remainingSlots = MAX_POST_IMAGES - attachments.length;
    if (remainingSlots <= 0) {
      setSelectionNotice(
        `Mỗi bài viết chỉ đính kèm tối đa ${MAX_POST_IMAGES} ảnh nhé.`
      );
      return;
    }

    const notices: string[] = [];
    let filesToInspect = pickedFiles;
    if (pickedFiles.length > remainingSlots) {
      notices.push(
        `Mỗi bài viết chỉ đính kèm tối đa ${MAX_POST_IMAGES} ảnh. ViKids đã giữ lại ${remainingSlots} ảnh đầu tiên.`
      );
      filesToInspect = pickedFiles.slice(0, remainingSlots);
    }

    const validEntries: ComposerAttachment[] = [];
    for (const file of filesToInspect) {
      try {
        validateImageFile(file);
      } catch (err) {
        notices.push(
          getFriendlyErrorMessage(err, "Tệp ảnh không hợp lệ.")
        );
        continue;
      }

      const localId = generateUuidV4();
      const previewUrl = URL.createObjectURL(file);
      activeAttachmentIdsRef.current.add(localId);
      previewUrlsRef.current.add(previewUrl);

      validEntries.push({
        localId,
        file,
        previewUrl,
        status: "compressing",
        mediaId: null,
        errorMessage: null,
        originalBytes: file.size,
        finalBytes: null,
        wasCompressed: false,
      });
    }

    setSelectionNotice(notices.length > 0 ? notices.join(" ") : null);
    setSubmitError(null);

    if (validEntries.length === 0) {
      return;
    }

    resetKey();
    setAttachments((prev) => [...prev, ...validEntries]);

    for (const entry of validEntries) {
      void processAndUploadAttachment(entry.localId, entry.file);
    }
  }

  function handleRemoveAttachment(localId: string) {
    activeAttachmentIdsRef.current.delete(localId);
    resetKey();
    setSubmitError(null);
    setSelectionNotice(null);

    setAttachments((prev) => {
      const target = prev.find((item) => item.localId === localId);
      if (target) {
        revokePreviewUrl(target.previewUrl);
      }
      return prev.filter((item) => item.localId !== localId);
    });
  }

  function handleRetryAttachment(item: ComposerAttachment) {
    setSubmitError(null);
    void processAndUploadAttachment(item.localId, item.file);
  }

  async function submitPost() {
    if (submitting) {
      return;
    }

    if (isOverLimit) {
      setSubmitError(
        `Nội dung bài viết không được vượt quá ${MAX_POST_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }
    if (hasUploadingImages) {
      setSubmitError("Ảnh đang được xử lý và tải lên, bạn chờ một chút nhé.");
      return;
    }
    if (hasFailedImages) {
      setSubmitError(
        "Có ảnh tải lên bị lỗi. Bạn hãy bấm thử lại hoặc gỡ ảnh lỗi trước khi đăng nhé."
      );
      return;
    }
    if (trimmedBody.length === 0 && readyMediaIds.length === 0) {
      setSubmitError(
        "Bạn hãy viết nội dung hoặc chọn ít nhất 1 ảnh trước khi đăng nhé."
      );
      return;
    }

    setSubmitting(true);
    setSubmitError(null);

    const payload: CreatePostRequest = {
      body: trimmedBody.length > 0 ? body : null,
      mediaIds: readyMediaIds,
      groupId: groupId ?? null,
    };

    // Giữ nguyên Idempotency-Key qua các lần bấm Thử lại nếu lỗi mạng/5xx để Backend replay thay vì tạo trùng (RULE-S06)
    const idempotencyKey = getKey();

    try {
      const createdPost = await postApi.createPost(payload, idempotencyKey);
      resetKey();

      for (const item of attachments) {
        activeAttachmentIdsRef.current.delete(item.localId);
        revokePreviewUrl(item.previewUrl);
      }
      setAttachments([]);
      setBody("");
      setSelectionNotice(null);
      setSubmitError(null);

      onPostCreated?.(createdPost);
    } catch (err) {
      if (isApiError(err) && err.errorCode === "IDEMPOTENCY_CONFLICT") {
        resetKey();
      }
      setSubmitError(
        getFriendlyErrorMessage(
          err,
          "Không thể đăng bài viết lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  function handleFormSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void submitPost();
  }

  const resolvedPlaceholder =
    placeholder ??
    (groupName
      ? `Chia sẻ điều thú vị với nhóm ${groupName}...`
      : `${user.displayName} ơi, hôm nay bạn muốn chia sẻ điều gì?`);

  return (
    <section
      aria-label="Soạn bài viết mới"
      className={[
        "rounded-2xl border border-line bg-surface p-4 shadow-card sm:p-5",
        className,
      ]
        .filter(Boolean)
        .join(" ")}
    >
      <form onSubmit={handleFormSubmit} noValidate className="space-y-3.5">
        {/* Đầu thẻ: avatar tác giả & ngữ cảnh nhóm (nếu có) */}
        <div className="flex items-start gap-3">
          {user.avatarUrl && !avatarError ? (
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={user.avatarUrl}
              alt={`Ảnh đại diện của ${user.displayName}`}
              onError={() => setAvatarError(true)}
              className="h-10 w-10 shrink-0 rounded-full border border-line bg-surface-muted object-cover"
            />
          ) : (
            <div
              aria-hidden="true"
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-brand text-sm font-bold text-on-brand shadow-xs"
            >
              {getInitials(user.displayName, user.username)}
            </div>
          )}

          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <p className="truncate text-sm font-bold text-ink">
                {user.displayName}
              </p>
              {groupName && (
                <span className="inline-flex items-center gap-1 rounded-full border border-blue-200 bg-brand-soft px-2.5 py-0.5 text-xs font-semibold text-blue-900">
                  <UsersRound className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span className="max-w-48 truncate">{groupName}</span>
                </span>
              )}
            </div>

            <label htmlFor={textareaId} className="sr-only">
              Nội dung bài viết
            </label>
            <textarea
              id={textareaId}
              rows={3}
              value={body}
              onChange={handleBodyChange}
              placeholder={resolvedPlaceholder}
              disabled={submitting}
              aria-invalid={isOverLimit}
              aria-describedby={counterId}
              className={[
                "mt-2 w-full resize-y rounded-xl border bg-surface-muted/40 px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/75 transition-colors focus:bg-surface focus:outline-none focus:ring-2",
                isOverLimit
                  ? "border-rose-400 focus:border-rose-500 focus:ring-rose-500/20"
                  : "border-line-strong focus:border-brand focus:ring-brand/20",
              ].join(" ")}
            />
          </div>
        </div>

        {/* Lưới xem trước ảnh đính kèm (tối đa 4 ảnh, giữ tỷ lệ 1:1 chống nhảy layout) */}
        {attachments.length > 0 && (
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
            {attachments.map((item) => (
              <div
                key={item.localId}
                className="relative overflow-hidden rounded-xl border border-line bg-surface-muted"
              >
                <div className="relative aspect-square w-full">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src={item.previewUrl}
                    alt={`Ảnh xem trước ${item.file.name}`}
                    className={[
                      "h-full w-full object-cover",
                      item.status === "error" ? "opacity-45" : "",
                    ].join(" ")}
                  />

                  {/* Nút gỡ ảnh luôn sẵn sàng */}
                  <button
                    type="button"
                    onClick={() => handleRemoveAttachment(item.localId)}
                    disabled={submitting}
                    aria-label={`Gỡ ảnh ${item.file.name}`}
                    className="absolute right-1.5 top-1.5 inline-flex h-7 w-7 items-center justify-center rounded-full bg-slate-900/75 text-white transition-colors hover:bg-slate-900 disabled:opacity-50"
                  >
                    <X className="h-4 w-4" aria-hidden="true" />
                  </button>

                  {/* Lớp phủ trạng thái nén / tải lên / lỗi */}
                  {(item.status === "compressing" ||
                    item.status === "uploading") && (
                    <div
                      role="status"
                      className="absolute inset-0 flex flex-col items-center justify-center gap-1.5 bg-slate-900/55 px-2 text-center text-white"
                    >
                      <Loader2
                        className="h-5 w-5 animate-spin"
                        aria-hidden="true"
                      />
                      <span className="text-[11px] font-semibold">
                        {item.status === "compressing"
                          ? "Đang nén ảnh..."
                          : "Đang tải lên..."}
                      </span>
                    </div>
                  )}

                  {item.status === "error" && (
                    <div className="absolute inset-0 flex flex-col items-center justify-center gap-1.5 bg-rose-950/70 p-2 text-center text-white">
                      <AlertCircle className="h-5 w-5 text-rose-200" aria-hidden="true" />
                      <p className="line-clamp-2 text-[11px] font-medium leading-tight">
                        {item.errorMessage ?? "Tải ảnh thất bại"}
                      </p>
                      <button
                        type="button"
                        onClick={() => handleRetryAttachment(item)}
                        className="inline-flex items-center gap-1 rounded-lg bg-white px-2.5 py-1 text-[11px] font-bold text-rose-900 transition-colors hover:bg-rose-50"
                      >
                        <RefreshCw className="h-3 w-3" aria-hidden="true" />
                        <span>Thử lại</span>
                      </button>
                    </div>
                  )}
                </div>

                {/* Dải chân hiển thị dung lượng & trạng thái sẵn sàng */}
                <div className="flex items-center justify-between gap-1 border-t border-line bg-surface px-2 py-1 text-[11px] text-ink-muted">
                  <span className="truncate tabular-nums">
                    {item.finalBytes !== null
                      ? formatFileSize(item.finalBytes)
                      : formatFileSize(item.originalBytes)}
                    {item.wasCompressed ? " (đã nén)" : ""}
                  </span>
                  {item.status === "ready" && (
                    <CheckCircle2
                      className="h-3.5 w-3.5 shrink-0 text-emerald-600"
                      aria-label="Ảnh đã sẵn sàng"
                    />
                  )}
                </div>
              </div>
            ))}
          </div>
        )}

        {/* Cảnh báo chọn tệp hoặc lỗi gửi bài */}
        {selectionNotice && (
          <div
            role="status"
            aria-live="polite"
            className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2.5 text-xs font-medium text-amber-900 sm:text-sm"
          >
            <AlertCircle
              className="mt-0.5 h-4 w-4 shrink-0 text-amber-700"
              aria-hidden="true"
            />
            <span>{selectionNotice}</span>
          </div>
        )}

        {submitError && (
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
              <span>{submitError}</span>
            </div>
            <button
              type="button"
              onClick={() => void submitPost()}
              disabled={!canSubmit}
              className="inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-lg border border-rose-300 bg-white px-3 py-1 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-50"
            >
              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          </div>
        )}

        {/* Thanh công cụ dưới: chọn ảnh, đếm ký tự và nút đăng */}
        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-line pt-3">
          <div className="flex flex-wrap items-center gap-2">
            <input
              ref={fileInputRef}
              id={fileInputId}
              type="file"
              accept={ALLOWED_IMAGE_ACCEPT}
              multiple
              onChange={handleSelectFiles}
              disabled={!canAddMoreImages}
              className="sr-only"
            />
            <button
              type="button"
              onClick={() => fileInputRef.current?.click()}
              disabled={!canAddMoreImages}
              className="inline-flex min-h-10 items-center gap-2 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              <ImagePlus className="h-4 w-4 text-brand" aria-hidden="true" />
              <span>
                Thêm ảnh ({attachments.length}/{MAX_POST_IMAGES})
              </span>
            </button>
            <span className="hidden text-xs text-ink-muted sm:inline">
              JPG, PNG, WebP • Tự nén &le; 5MB
            </span>
          </div>

          <div className="flex items-center gap-3">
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

            <button
              type="submit"
              disabled={!canSubmit}
              className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
            >
              {submitting ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <Send className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{submitting ? "Đang đăng..." : "Đăng bài"}</span>
            </button>
          </div>
        </div>
      </form>
    </section>
  );
}
