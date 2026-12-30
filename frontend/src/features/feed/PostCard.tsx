"use client";

import { useEffect, useId, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Eye,
  EyeOff,
  FileWarning,
  Globe,
  Heart,
  Loader2,
  Lock,
  MessageCircle,
  Pencil,
  Share2,
  ShieldAlert,
  Trash2,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { ProtectedMediaImage } from "@/components/ui/ProtectedMediaImage";
import { StatusBadge } from "@/components/ui/StatusBadge";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { postApi } from "@/lib/endpoints";
import {
  formatDateTime,
  formatNumber,
  formatRelativeTime,
} from "@/lib/formatters";
import type { UserSummaryDto } from "@/lib/types/auth";
import type {
  PostMediaDto,
  PostResponse,
  SharedPostDto,
} from "@/lib/types/content";
import { MAX_POST_BODY_LENGTH } from "./PostComposer";
import { SharePostModal } from "./SharePostModal";

export type PostUpdateArg =
  | PostResponse
  | ((prev: PostResponse) => PostResponse);

export interface PostCardProps {
  post: PostResponse;
  /** Cho phép Chủ nhóm cộng đồng xóa bài trong nhóm ở P2-15 (Backend kiểm tra GROUP_POST:DELETE_ANY). */
  canDeleteAsGroupOwner?: boolean;
  /** Đánh dấu đang ở trang Chi tiết bài viết để tùy biến hành vi nút Bình luận và link thời gian. */
  isDetailView?: boolean;
  onCommentClick?: () => void;
  onUpdated?: (postId: string, update: PostUpdateArg) => void;
  onDeleted?: (postId: string) => void;
  onShared?: (newPost: PostResponse, sourcePostId: string) => void;
  className?: string;
}

interface LightboxState {
  mediaList: PostMediaDto[];
  index: number;
  requiresAuth: boolean;
  authorName: string;
}

function getInitials(displayName: string, username: string): string {
  const source = (displayName || username || "V").trim();
  const parts = source.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase();
  }
  return source.slice(0, 2).toUpperCase();
}

function AuthorAvatar({
  author,
  size = "md",
}: {
  author: UserSummaryDto;
  size?: "sm" | "md";
}) {
  const [imageError, setImageError] = useState(false);

  useEffect(() => {
    setImageError(false);
  }, [author.avatarUrl]);

  const sizeClass =
    size === "sm" ? "h-8 w-8 text-xs" : "h-10 w-10 text-sm";

  if (author.avatarUrl && !imageError) {
    return (
      // eslint-disable-next-line @next/next/no-img-element
      <img
        src={author.avatarUrl}
        alt={`Ảnh đại diện của ${author.displayName}`}
        onError={() => setImageError(true)}
        className={`${sizeClass} shrink-0 rounded-full border border-line bg-surface-muted object-cover`}
      />
    );
  }

  return (
    <span
      aria-hidden="true"
      className={`${sizeClass} flex shrink-0 items-center justify-center rounded-full bg-brand font-bold text-on-brand shadow-xs`}
    >
      {getInitials(author.displayName, author.username)}
    </span>
  );
}

function MediaGrid({
  media,
  authorName,
  requiresAuth,
  onOpenLightbox,
  compact = false,
}: {
  media: PostMediaDto[];
  authorName: string;
  requiresAuth: boolean;
  onOpenLightbox: (index: number) => void;
  compact?: boolean;
}) {
  if (media.length === 0) {
    return null;
  }

  const visibleItems = compact ? media.slice(0, 2) : media.slice(0, 4);
  const hiddenCount = media.length - visibleItems.length;

  if (visibleItems.length === 1) {
    return (
      <div className="mt-3">
        <ProtectedMediaImage
          src={visibleItems[0].url}
          alt={`Ảnh bài viết của ${authorName}`}
          requiresAuth={requiresAuth}
          aspectClassName={compact ? "aspect-[16/9]" : "aspect-[16/10]"}
          onClick={() => onOpenLightbox(0)}
        />
      </div>
    );
  }

  return (
    <div className="mt-3 grid grid-cols-2 gap-2">
      {visibleItems.map((item, idx) => {
        const spanFull = !compact && visibleItems.length === 3 && idx === 0;
        const isLastWithMore =
          hiddenCount > 0 && idx === visibleItems.length - 1;

        return (
          <div
            key={item.id}
            className={spanFull ? "relative col-span-2" : "relative"}
          >
            <ProtectedMediaImage
              src={item.url}
              alt={`Ảnh ${idx + 1} bài viết của ${authorName}`}
              requiresAuth={requiresAuth}
              aspectClassName={spanFull ? "aspect-[16/9]" : "aspect-[4/3]"}
              onClick={() => onOpenLightbox(idx)}
            />
            {isLastWithMore && (
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-0 flex items-center justify-center rounded-xl bg-slate-900/50 text-lg font-extrabold text-white"
              >
                +{hiddenCount}
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}

function SharedPostEmbed({
  sharedPost,
  onOpenLightbox,
}: {
  sharedPost: SharedPostDto;
  onOpenLightbox: (state: LightboxState) => void;
}) {
  // RULE-S02: khi bài gốc đã bị ẩn, xóa hoặc tạm giữ chờ duyệt thì tuyệt đối không hiển thị dữ liệu gốc
  if (!sharedPost.available || !sharedPost.author) {
    return (
      <div className="mt-3 flex items-center gap-2.5 rounded-xl border border-dashed border-line-strong bg-surface-muted/60 px-4 py-3.5 text-sm text-ink-muted">
        <FileWarning className="h-5 w-5 shrink-0 text-ink-muted/80" aria-hidden="true" />
        <span>Nội dung bài viết gốc hiện không còn hiển thị</span>
      </div>
    );
  }

  const sharedAuthor = sharedPost.author;
  const requiresAuth = sharedPost.group?.privacy === "PRIVATE";

  return (
    <div className="mt-3 rounded-xl border border-line bg-surface-muted/40 p-3.5 transition-colors hover:border-line-strong">
      <div className="flex items-start justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2.5">
          <Link
            href={`/profile/${encodeURIComponent(sharedAuthor.username)}`}
            className="shrink-0 rounded-full"
          >
            <AuthorAvatar author={sharedAuthor} size="sm" />
          </Link>
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-x-1.5 gap-y-0.5">
              <Link
                href={`/profile/${encodeURIComponent(sharedAuthor.username)}`}
                className="truncate text-sm font-bold text-ink hover:text-brand hover:underline"
              >
                {sharedAuthor.displayName}
              </Link>
              <span className="truncate text-xs text-ink-muted">
                @{sharedAuthor.username}
              </span>
            </div>
            <div className="flex flex-wrap items-center gap-1.5 text-xs text-ink-muted">
              {sharedPost.createdAt && (
                <Link
                  href={`/posts/${encodeURIComponent(sharedPost.id)}`}
                  className="hover:underline"
                >
                  <time
                    dateTime={sharedPost.createdAt}
                    title={formatDateTime(sharedPost.createdAt)}
                  >
                    {formatRelativeTime(sharedPost.createdAt)}
                  </time>
                </Link>
              )}
              {sharedPost.group && (
                <>
                  <span aria-hidden="true">•</span>
                  <Link
                    href={`/groups/${encodeURIComponent(sharedPost.group.id)}`}
                    className="inline-flex items-center gap-1 font-semibold text-brand hover:underline"
                  >
                    {sharedPost.group.privacy === "PRIVATE" ? (
                      <Lock className="h-3 w-3 shrink-0" aria-hidden="true" />
                    ) : (
                      <Globe className="h-3 w-3 shrink-0" aria-hidden="true" />
                    )}
                    <span className="max-w-40 truncate">
                      {sharedPost.group.name}
                    </span>
                  </Link>
                </>
              )}
            </div>
          </div>
        </div>

        <Link
          href={`/posts/${encodeURIComponent(sharedPost.id)}`}
          className="shrink-0 rounded-lg border border-line bg-surface px-2.5 py-1 text-xs font-semibold text-brand transition-colors hover:bg-brand-soft"
        >
          Xem bài gốc
        </Link>
      </div>

      {sharedPost.body && (
        <Link
          href={`/posts/${encodeURIComponent(sharedPost.id)}`}
          className="mt-2.5 block"
        >
          <p className="line-clamp-5 whitespace-pre-wrap break-words text-sm leading-relaxed text-ink">
            {sharedPost.body}
          </p>
        </Link>
      )}

      {sharedPost.media.length > 0 && (
        <MediaGrid
          media={sharedPost.media}
          authorName={sharedAuthor.displayName}
          requiresAuth={requiresAuth}
          compact
          onOpenLightbox={(index) =>
            onOpenLightbox({
              mediaList: sharedPost.media,
              index,
              requiresAuth,
              authorName: sharedAuthor.displayName,
            })
          }
        />
      )}
    </div>
  );
}

/**
 * Thẻ hiển thị một bài viết trên Social Feed, trang Nhóm cộng đồng, trang Cá nhân và trang Chi tiết bài viết.
 * Hỗ trợ Optimistic UI Thả tim, Sửa bài từ rawBody (RULE-A06), Xóa bài có xác nhận, Chia sẻ (ẩn với nhóm PRIVATE — RULE-S02)
 * và khung bảo vệ an toàn khi bài đang HELD_FOR_REVIEW / HIDDEN (RULE-A05).
 */
export function PostCard({
  post,
  canDeleteAsGroupOwner = false,
  isDetailView = false,
  onCommentClick,
  onUpdated,
  onDeleted,
  onShared,
  className = "",
}: PostCardProps) {
  const { user, isAuthenticated } = useAuth();
  const editTextareaId = useId();
  const editCounterId = useId();

  const [currentPost, setCurrentPost] = useState<PostResponse>(post);

  // Trạng thái Optimistic UI cho Thả tim & khóa re-entry chống spam click song song
  const likeInFlightRef = useRef(false);
  const [likePending, setLikePending] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);

  // Đồng bộ lại khi props post từ danh sách cha thay đổi (VD: reload Feed, recordView hoặc SSE),
  // nhưng giữ nguyên trạng thái thả tim lạc quan nếu request like/unlike đang chạy để tránh nhấp nháy.
  useEffect(() => {
    setCurrentPost((prev) => {
      if (likeInFlightRef.current && prev.id === post.id) {
        return {
          ...post,
          likedByMe: prev.likedByMe,
          likeCount: prev.likeCount,
        };
      }
      return post;
    });
  }, [post]);

  // Trạng thái Sửa bài inline
  const [isEditing, setIsEditing] = useState(false);
  const [editBody, setEditBody] = useState("");
  const [savingEdit, setSavingEdit] = useState(false);
  const [editError, setEditError] = useState<string | null>(null);

  // Trạng thái Xóa bài
  const [deleteModalOpen, setDeleteModalOpen] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  // Trạng thái Chia sẻ & Phóng to ảnh
  const [shareModalOpen, setShareModalOpen] = useState(false);
  const [lightbox, setLightbox] = useState<LightboxState | null>(null);

  const isUserRole = isAuthenticated && user?.role === "USER";
  const isAuthor = isUserRole && user?.id === currentPost.author.id;
  const isPubliclyInteractable =
    currentPost.visibilityStatus === "PUBLISHED" ||
    currentPost.visibilityStatus === "PUBLISHED_FLAGGED";
  const isHeldForReview = currentPost.visibilityStatus === "HELD_FOR_REVIEW";
  const isHidden = currentPost.visibilityStatus === "HIDDEN";

  const canEditPost = isUserRole && currentPost.canEdit;
  const canDeletePost =
    isUserRole &&
    ((isAuthor && isPubliclyInteractable) || canDeleteAsGroupOwner);

  // RULE-S02: tuyệt đối ẩn nút Chia sẻ nếu bài thuộc nhóm PRIVATE, không công khai hoặc người xem là Guest
  const canSharePost =
    isUserRole &&
    isPubliclyInteractable &&
    currentPost.group?.privacy !== "PRIVATE";

  const requiresAuthForMedia = currentPost.group?.privacy === "PRIVATE";

  const editCharCount = editBody.length;
  const isEditOverLimit = editCharCount > MAX_POST_BODY_LENGTH;

  async function handleToggleLike() {
    if (!isUserRole || !isPubliclyInteractable || likeInFlightRef.current) {
      return;
    }

    likeInFlightRef.current = true;
    setLikePending(true);
    setActionError(null);

    const targetPostId = currentPost.id;
    const prevLiked = currentPost.likedByMe;
    const prevCount = currentPost.likeCount;
    const nextLiked = !prevLiked;
    const nextCount = Math.max(0, prevCount + (nextLiked ? 1 : -1));

    setCurrentPost((prev) =>
      prev.id === targetPostId
        ? {
            ...prev,
            likedByMe: nextLiked,
            likeCount: nextCount,
          }
        : prev
    );

    try {
      const serverResult = prevLiked
        ? await postApi.unlikePost(targetPostId)
        : await postApi.likePost(targetPostId);

      const applyLikeResult = (prev: PostResponse): PostResponse =>
        prev.id === targetPostId
          ? {
              ...prev,
              likedByMe: serverResult.likedByMe,
              likeCount: serverResult.likeCount,
            }
          : prev;

      setCurrentPost(applyLikeResult);
      onUpdated?.(targetPostId, applyLikeResult);
    } catch (err) {
      // Rollback chính xác chỉ 2 trường like trên bản ghi mới nhất nếu API thất bại
      setCurrentPost((prev) =>
        prev.id === targetPostId
          ? {
              ...prev,
              likedByMe: prevLiked,
              likeCount: prevCount,
            }
          : prev
      );
      setActionError(
        getFriendlyErrorMessage(
          err,
          "Không thể cập nhật lượt thả tim lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      likeInFlightRef.current = false;
      setLikePending(false);
    }
  }

  function handleOpenEdit() {
    // RULE-A06: luôn prefill từ rawBody gốc chưa che *** để tránh ghi đè *** vào CSDL khi lưu
    setEditBody(currentPost.rawBody ?? currentPost.body ?? "");
    setEditError(null);
    setActionError(null);
    setIsEditing(true);
  }

  async function handleSaveEdit() {
    if (savingEdit) {
      return;
    }
    if (isEditOverLimit) {
      setEditError(
        `Nội dung bài viết không được vượt quá ${MAX_POST_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    const trimmed = editBody.trim();
    if (
      trimmed.length === 0 &&
      currentPost.media.length === 0 &&
      !currentPost.sharedPost
    ) {
      setEditError(
        "Bài viết cần có nội dung văn bản, hình ảnh hoặc bài viết chia sẻ."
      );
      return;
    }

    setSavingEdit(true);
    setEditError(null);
    try {
      const updated = await postApi.updatePost(currentPost.id, {
        body: trimmed.length > 0 ? editBody : "",
      });
      const mergeEditedPost = (prev: PostResponse): PostResponse =>
        likeInFlightRef.current && prev.id === updated.id
          ? {
              ...updated,
              likedByMe: prev.likedByMe,
              likeCount: prev.likeCount,
            }
          : updated;
      setCurrentPost(mergeEditedPost);
      setIsEditing(false);
      onUpdated?.(updated.id, mergeEditedPost);
    } catch (err) {
      setEditError(
        getFriendlyErrorMessage(
          err,
          "Không thể lưu chỉnh sửa lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSavingEdit(false);
    }
  }

  async function handleConfirmDelete() {
    if (deleting) {
      return;
    }
    setDeleting(true);
    setDeleteError(null);
    try {
      await postApi.deletePost(currentPost.id);
      setDeleteModalOpen(false);
      onDeleted?.(currentPost.id);
    } catch (err) {
      setDeleteError(
        getFriendlyErrorMessage(
          err,
          "Không thể xóa bài viết lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setDeleting(false);
    }
  }

  function handlePostShared(newPost: PostResponse) {
    const targetPostId = currentPost.id;
    const incrementShareCount = (prev: PostResponse): PostResponse =>
      prev.id === targetPostId
        ? {
            ...prev,
            shareCount: prev.shareCount + 1,
          }
        : prev;
    setCurrentPost(incrementShareCount);
    onUpdated?.(targetPostId, incrementShareCount);
    onShared?.(newPost, targetPostId);
  }

  const currentLightboxItem =
    lightbox && lightbox.mediaList[lightbox.index]
      ? lightbox.mediaList[lightbox.index]
      : null;

  return (
    <>
      <article
        className={[
          "rounded-2xl border border-line bg-surface p-4 shadow-card transition-shadow duration-200 hover:shadow-card-hover sm:p-5",
          className,
        ]
          .filter(Boolean)
          .join(" ")}
      >
        {/* Header: tác giả, nhóm cộng đồng, thời gian, StatusBadge & nút Sửa/Xóa */}
        <header className="flex items-start justify-between gap-3">
          <div className="flex min-w-0 items-start gap-3">
            <Link
              href={`/profile/${encodeURIComponent(currentPost.author.username)}`}
              className="shrink-0 rounded-full"
            >
              <AuthorAvatar author={currentPost.author} />
            </Link>

            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                <Link
                  href={`/profile/${encodeURIComponent(currentPost.author.username)}`}
                  className="truncate text-sm font-bold text-ink hover:text-brand hover:underline sm:text-[15px]"
                >
                  {currentPost.author.displayName}
                </Link>
                <Link
                  href={`/profile/${encodeURIComponent(currentPost.author.username)}`}
                  className="truncate text-xs font-medium text-ink-muted hover:text-ink"
                >
                  @{currentPost.author.username}
                </Link>

                {currentPost.group && (
                  <Link
                    href={`/groups/${encodeURIComponent(currentPost.group.id)}`}
                    className={[
                      "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold transition-colors",
                      currentPost.group.privacy === "PRIVATE"
                        ? "border-indigo-200 bg-indigo-50 text-indigo-900 hover:bg-indigo-100"
                        : "border-blue-200 bg-brand-soft text-blue-900 hover:bg-blue-200/70",
                    ].join(" ")}
                    title={
                      currentPost.group.privacy === "PRIVATE"
                        ? `Nhóm riêng tư: ${currentPost.group.name}`
                        : `Nhóm công khai: ${currentPost.group.name}`
                    }
                  >
                    {currentPost.group.privacy === "PRIVATE" ? (
                      <Lock className="h-3 w-3 shrink-0" aria-hidden="true" />
                    ) : (
                      <Globe className="h-3 w-3 shrink-0" aria-hidden="true" />
                    )}
                    <span className="max-w-44 truncate">
                      {currentPost.group.name}
                    </span>
                  </Link>
                )}
              </div>

              <div className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-ink-muted">
                {isDetailView ? (
                  <time
                    dateTime={currentPost.createdAt}
                    title={formatDateTime(currentPost.createdAt)}
                  >
                    {formatRelativeTime(currentPost.createdAt)}
                  </time>
                ) : (
                  <Link
                    href={`/posts/${encodeURIComponent(currentPost.id)}`}
                    className="hover:text-ink hover:underline"
                  >
                    <time
                      dateTime={currentPost.createdAt}
                      title={formatDateTime(currentPost.createdAt)}
                    >
                      {formatRelativeTime(currentPost.createdAt)}
                    </time>
                  </Link>
                )}

                {currentPost.contentRevision > 1 && (
                  <>
                    <span aria-hidden="true">•</span>
                    <span>Đã chỉnh sửa</span>
                  </>
                )}

                {currentPost.visibilityStatus !== "PUBLISHED" && (
                  <StatusBadge status={currentPost.visibilityStatus} size="sm" />
                )}
              </div>
            </div>
          </div>

          {(canEditPost || canDeletePost) && !isEditing && (
            <div className="flex shrink-0 items-center gap-1">
              {canEditPost && (
                <button
                  type="button"
                  onClick={handleOpenEdit}
                  aria-label="Chỉnh sửa bài viết"
                  title="Chỉnh sửa bài viết"
                  className="inline-flex h-9 w-9 items-center justify-center rounded-xl text-ink-muted transition-colors hover:bg-surface-muted hover:text-brand"
                >
                  <Pencil className="h-4 w-4" aria-hidden="true" />
                </button>
              )}
              {canDeletePost && (
                <button
                  type="button"
                  onClick={() => {
                    setDeleteError(null);
                    setDeleteModalOpen(true);
                  }}
                  aria-label="Xóa bài viết"
                  title="Xóa bài viết"
                  className="inline-flex h-9 w-9 items-center justify-center rounded-xl text-ink-muted transition-colors hover:bg-rose-50 hover:text-danger"
                >
                  <Trash2 className="h-4 w-4" aria-hidden="true" />
                </button>
              )}
            </div>
          )}
        </header>

        {/* Cảnh báo nhẹ cho bài viết văn bản PUBLISHED_FLAGGED */}
        {currentPost.visibilityStatus === "PUBLISHED_FLAGGED" && (
          <div className="mt-3 flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50/90 px-3.5 py-2.5 text-xs font-medium text-amber-900">
            <AlertTriangle
              className="mt-0.5 h-4 w-4 shrink-0 text-amber-700"
              aria-hidden="true"
            />
            <span>
              Bài viết này đang có cảnh báo an toàn và được kiểm duyệt viên
              ViKids xem xét.
            </span>
          </div>
        )}

        {/* Nội dung bài viết hoặc khung bảo vệ HELD_FOR_REVIEW / HIDDEN */}
        {isHeldForReview ? (
          // RULE-A05 & RULE-S02: khung mờ cứng chờ kiểm duyệt — tuyệt đối không có nút "Nhấn để xem"
          <div className="mt-3 rounded-xl border border-orange-200 bg-orange-50/80 p-4">
            <div className="flex items-start gap-3">
              <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-orange-100 text-orange-700">
                <ShieldAlert className="h-5 w-5" aria-hidden="true" />
              </span>
              <div className="min-w-0 flex-1 space-y-1">
                <p className="text-sm font-bold text-orange-950">
                  {currentPost.media.length > 0
                    ? "Ảnh và nội dung đang được kiểm duyệt viên ưu tiên kiểm tra"
                    : "Bài viết đang được kiểm duyệt viên ưu tiên kiểm tra"}
                </p>
                <p className="text-xs leading-relaxed text-orange-900/90">
                  Để bảo vệ an toàn cho cộng đồng học sinh ViKids, nội dung này
                  được tạm giữ chờ kiểm duyệt viên người Việt thẩm định.
                </p>
                {currentPost.canAppeal && (
                  <div className="pt-1.5">
                    <Link
                      href="/me/moderation"
                      className="inline-flex items-center gap-1.5 rounded-lg border border-orange-300 bg-white px-3 py-1.5 text-xs font-bold text-orange-900 transition-colors hover:bg-orange-100"
                    >
                      Theo dõi tại Kiểm duyệt của tôi
                    </Link>
                  </div>
                )}
              </div>
            </div>
          </div>
        ) : isHidden ? (
          <div className="mt-3 rounded-xl border border-rose-200 bg-rose-50/80 p-4">
            <div className="flex items-start gap-3">
              <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-rose-100 text-rose-700">
                <EyeOff className="h-5 w-5" aria-hidden="true" />
              </span>
              <div className="min-w-0 flex-1 space-y-1">
                <p className="text-sm font-bold text-rose-950">
                  Nội dung đã bị ẩn do vi phạm tiêu chuẩn an toàn
                </p>
                <p className="text-xs leading-relaxed text-rose-900/90">
                  Nếu bạn cho rằng đây là nhầm lẫn, bạn có thể gửi kháng nghị để
                  kiểm duyệt viên người Việt xem xét lại.
                </p>
                {currentPost.canAppeal && (
                  <div className="pt-1.5">
                    <Link
                      href="/me/moderation"
                      className="inline-flex items-center gap-1.5 rounded-lg border border-rose-300 bg-white px-3 py-1.5 text-xs font-bold text-rose-900 transition-colors hover:bg-rose-100"
                    >
                      Gửi kháng nghị
                    </Link>
                  </div>
                )}
              </div>
            </div>
          </div>
        ) : (
          <>
            {isEditing ? (
              <div className="mt-3 space-y-2.5 rounded-xl border border-line-strong bg-surface-muted/40 p-3.5">
                <div className="flex items-center justify-between gap-2">
                  <label
                    htmlFor={editTextareaId}
                    className="text-xs font-bold text-ink"
                  >
                    Chỉnh sửa nội dung bài viết
                  </label>
                  <span
                    id={editCounterId}
                    className={[
                      "text-xs font-semibold tabular-nums",
                      isEditOverLimit ? "text-danger" : "text-ink-muted",
                    ].join(" ")}
                  >
                    {editCharCount.toLocaleString("vi-VN")}/
                    {MAX_POST_BODY_LENGTH.toLocaleString("vi-VN")}
                  </span>
                </div>

                <textarea
                  id={editTextareaId}
                  rows={4}
                  value={editBody}
                  onChange={(e) => {
                    setEditBody(e.target.value);
                    setEditError(null);
                  }}
                  disabled={savingEdit}
                  aria-invalid={isEditOverLimit}
                  aria-describedby={editCounterId}
                  className="w-full resize-y rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
                />

                {editError && (
                  <p
                    role="alert"
                    className="flex items-center gap-1.5 text-xs font-medium text-danger"
                  >
                    <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                    <span>{editError}</span>
                  </p>
                )}

                <div className="flex flex-wrap items-center justify-end gap-2">
                  <button
                    type="button"
                    onClick={() => {
                      setIsEditing(false);
                      setEditError(null);
                    }}
                    disabled={savingEdit}
                    className="inline-flex min-h-9 items-center justify-center rounded-xl border border-line-strong bg-surface px-3.5 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
                  >
                    Hủy
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleSaveEdit()}
                    disabled={savingEdit || isEditOverLimit}
                    className="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand transition-colors hover:bg-brand-hover disabled:opacity-50"
                  >
                    {savingEdit && (
                      <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                    )}
                    <span>{savingEdit ? "Đang lưu..." : "Lưu thay đổi"}</span>
                  </button>
                </div>
              </div>
            ) : (
              currentPost.body && (
                <p className="mt-3 whitespace-pre-wrap break-words text-[15px] leading-relaxed text-ink">
                  {currentPost.body}
                </p>
              )
            )}

            {/* Lưới ảnh đính kèm (1–4 ảnh) */}
            {currentPost.media.length > 0 && (
              <MediaGrid
                media={currentPost.media}
                authorName={currentPost.author.displayName}
                requiresAuth={requiresAuthForMedia}
                onOpenLightbox={(index) =>
                  setLightbox({
                    mediaList: currentPost.media,
                    index,
                    requiresAuth: requiresAuthForMedia,
                    authorName: currentPost.author.displayName,
                  })
                }
              />
            )}

            {/* Bài viết chia sẻ lồng bên trong */}
            {currentPost.sharedPost && (
              <SharedPostEmbed
                sharedPost={currentPost.sharedPost}
                onOpenLightbox={(nextLightbox) => setLightbox(nextLightbox)}
              />
            )}
          </>
        )}

        {/* Thông báo lỗi tương tác (VD: lỗi thả tim) */}
        {actionError && (
          <div
            role="alert"
            className="mt-3 flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
          >
            <AlertCircle className="h-4 w-4 shrink-0 text-rose-700" aria-hidden="true" />
            <span>{actionError}</span>
          </div>
        )}

        {/* Hàng thống kê nhỏ gọn */}
        <div className="mt-3.5 flex flex-wrap items-center justify-between gap-2 text-xs text-ink-muted">
          <div className="flex items-center gap-3 tabular-nums">
            <span className="inline-flex items-center gap-1">
              <Heart
                className={`h-3.5 w-3.5 ${currentPost.likedByMe ? "fill-rose-500 text-rose-500" : ""}`}
                aria-hidden="true"
              />
              <span>{formatNumber(currentPost.likeCount)} lượt thích</span>
            </span>
            <span>{formatNumber(currentPost.commentCount)} bình luận</span>
            {currentPost.shareCount > 0 && (
              <span>{formatNumber(currentPost.shareCount)} chia sẻ</span>
            )}
          </div>
          <span
            className="inline-flex items-center gap-1 tabular-nums"
            title="Lượt xem bài viết"
          >
            <Eye className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{formatNumber(currentPost.viewCount)} lượt xem</span>
          </span>
        </div>

        {/* Thanh tương tác: Thả tim / Bình luận / Chia sẻ */}
        <footer className="mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-line pt-2.5">
          {!isAuthenticated ? (
            <Link
              href="/login"
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-3 py-2 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-rose-600"
            >
              <Heart className="h-4 w-4" aria-hidden="true" />
              <span>Thả tim</span>
              <span className="text-xs tabular-nums">
                ({formatNumber(currentPost.likeCount)})
              </span>
            </Link>
          ) : (
            <button
              type="button"
              onClick={() => void handleToggleLike()}
              disabled={!isPubliclyInteractable || likePending}
              aria-pressed={currentPost.likedByMe}
              className={[
                "inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-3 py-2 text-sm font-semibold transition-colors disabled:opacity-50",
                currentPost.likedByMe
                  ? "bg-rose-50 text-rose-700 hover:bg-rose-100"
                  : "text-ink-muted hover:bg-surface-muted hover:text-rose-600",
              ].join(" ")}
            >
              <Heart
                className={`h-4 w-4 ${currentPost.likedByMe ? "fill-rose-500 text-rose-500" : ""}`}
                aria-hidden="true"
              />
              <span>{currentPost.likedByMe ? "Đã thích" : "Thả tim"}</span>
              <span className="text-xs tabular-nums">
                ({formatNumber(currentPost.likeCount)})
              </span>
            </button>
          )}

          {isDetailView && onCommentClick ? (
            <button
              type="button"
              onClick={onCommentClick}
              disabled={!isPubliclyInteractable}
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-3 py-2 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-brand disabled:opacity-50"
            >
              <MessageCircle className="h-4 w-4" aria-hidden="true" />
              <span>Bình luận</span>
              <span className="text-xs tabular-nums">
                ({formatNumber(currentPost.commentCount)})
              </span>
            </button>
          ) : (
            <Link
              href={`/posts/${encodeURIComponent(currentPost.id)}`}
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-3 py-2 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-brand"
            >
              <MessageCircle className="h-4 w-4" aria-hidden="true" />
              <span>Bình luận</span>
              <span className="text-xs tabular-nums">
                ({formatNumber(currentPost.commentCount)})
              </span>
            </Link>
          )}

          {canSharePost && (
            <button
              type="button"
              onClick={() => setShareModalOpen(true)}
              className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 rounded-xl px-3 py-2 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-brand"
            >
              <Share2 className="h-4 w-4" aria-hidden="true" />
              <span>Chia sẻ</span>
              <span className="text-xs tabular-nums">
                ({formatNumber(currentPost.shareCount)})
              </span>
            </button>
          )}
        </footer>
      </article>

      {/* Modal chia sẻ bài viết */}
      {canSharePost && (
        <SharePostModal
          open={shareModalOpen}
          post={currentPost}
          onClose={() => setShareModalOpen(false)}
          onShared={handlePostShared}
        />
      )}

      {/* Modal xác nhận xóa bài viết */}
      <Modal
        open={deleteModalOpen}
        onClose={deleting ? () => undefined : () => setDeleteModalOpen(false)}
        title="Xóa bài viết?"
        description="Bài viết sẽ được gỡ khỏi bảng tin và không còn hiển thị với mọi người."
        maxWidthClassName="max-w-md"
        footer={
          <>
            <button
              type="button"
              onClick={() => setDeleteModalOpen(false)}
              disabled={deleting}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Hủy
            </button>
            <button
              type="button"
              onClick={() => void handleConfirmDelete()}
              disabled={deleting}
              className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-danger px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-rose-700 disabled:opacity-50"
            >
              {deleting ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <Trash2 className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{deleting ? "Đang xóa..." : "Xóa bài viết"}</span>
            </button>
          </>
        }
      >
        <p className="text-sm text-ink-muted">
          Bạn có chắc chắn muốn xóa bài viết này không? Hành động này không thể
          hoàn tác trên giao diện.
        </p>
        {deleteError && (
          <div
            role="alert"
            className="mt-3 flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
          >
            <AlertCircle className="h-4 w-4 shrink-0 text-rose-700" aria-hidden="true" />
            <span>{deleteError}</span>
          </div>
        )}
      </Modal>

      {/* Modal phóng to xem ảnh */}
      <Modal
        open={Boolean(currentLightboxItem)}
        onClose={() => setLightbox(null)}
        title={
          lightbox
            ? `Ảnh từ ${lightbox.authorName} (${lightbox.index + 1}/${lightbox.mediaList.length})`
            : "Xem ảnh"
        }
        maxWidthClassName="max-w-3xl"
      >
        {lightbox && currentLightboxItem && (
          <div className="space-y-3">
            <ProtectedMediaImage
              src={currentLightboxItem.url}
              alt={`Ảnh phóng to ${lightbox.index + 1} của ${lightbox.authorName}`}
              requiresAuth={lightbox.requiresAuth}
              aspectClassName="aspect-[4/3] sm:aspect-[16/10]"
              imgClassName="object-contain bg-slate-950/5"
              loading="eager"
            />
            {lightbox.mediaList.length > 1 && (
              <div className="flex items-center justify-between gap-2">
                <button
                  type="button"
                  onClick={() =>
                    setLightbox((prev) =>
                      prev
                        ? {
                            ...prev,
                            index:
                              (prev.index - 1 + prev.mediaList.length) %
                              prev.mediaList.length,
                          }
                        : null
                    )
                  }
                  className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  <ChevronLeft className="h-4 w-4" aria-hidden="true" />
                  <span>Ảnh trước</span>
                </button>
                <span className="text-xs font-semibold tabular-nums text-ink-muted">
                  {lightbox.index + 1} / {lightbox.mediaList.length}
                </span>
                <button
                  type="button"
                  onClick={() =>
                    setLightbox((prev) =>
                      prev
                        ? {
                            ...prev,
                            index: (prev.index + 1) % prev.mediaList.length,
                          }
                        : null
                    )
                  }
                  className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  <span>Ảnh tiếp</span>
                  <ChevronRight className="h-4 w-4" aria-hidden="true" />
                </button>
              </div>
            )}
          </div>
        )}
      </Modal>
    </>
  );
}
