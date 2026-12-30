"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  ChevronDown,
  ChevronUp,
  CornerDownRight,
  EyeOff,
  Heart,
  Loader2,
  MessageSquare,
  Pencil,
  ShieldAlert,
  Trash2,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { StatusBadge } from "@/components/ui/StatusBadge";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { commentApi } from "@/lib/endpoints";
import {
  formatDateTime,
  formatNumber,
  formatRelativeTime,
} from "@/lib/formatters";
import type { UserSummaryDto } from "@/lib/types/auth";
import type { CommentResponse } from "@/lib/types/content";
import { CommentForm, MAX_COMMENT_BODY_LENGTH } from "./CommentForm";

/** Giới hạn độ sâu phản hồi đồng bộ với CHECK (depth BETWEEN 0 AND 32) tại Backend (RULE-D05). */
const MAX_COMMENT_DEPTH = 32;

/** Số phản hồi con hiển thị mặc định ở cấp 0–1 trước khi hiện nút "Xem thêm X phản hồi". */
const DEFAULT_VISIBLE_REPLIES = 2;

/**
 * Thụt lề trực quan giới hạn tối đa 3 cấp (visualDepth = min(depth, 3)).
 * Các nút được render ngang hàng theo DFS để margin không cộng dồn làm vỡ khung trên màn hình di động.
 */
const VISUAL_INDENT_CLASSES: readonly string[] = [
  "ml-0",
  "ml-4 sm:ml-6",
  "ml-8 sm:ml-12",
  "ml-10 sm:ml-16",
];

interface CommentTreeNode {
  comment: CommentResponse;
  children: CommentTreeNode[];
  parentAuthorUsername: string | null;
  totalDescendants: number;
}

export type CommentUpdateArg =
  | CommentResponse
  | ((prev: CommentResponse) => CommentResponse);

export interface CommentTreeProps {
  postId: string;
  comments: CommentResponse[];
  /** Cho phép Chủ nhóm cộng đồng xóa bình luận vi phạm nội quy trong nhóm ở P2-15. */
  canDeleteAsGroupOwner?: boolean;
  /** Chỉ cho phép thả tim / trả lời khi bài viết đang công khai (PUBLISHED / PUBLISHED_FLAGGED). */
  postInteractable?: boolean;
  onCommentCreated: (comment: CommentResponse) => void;
  onCommentUpdated: (commentId: string, update: CommentUpdateArg) => void;
  onCommentDeleted: (commentId: string) => void;
}

function getInitials(displayName: string, username: string): string {
  const source = (displayName || username || "V").trim();
  const parts = source.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase();
  }
  return source.slice(0, 2).toUpperCase();
}

function CommentAvatar({ author }: { author: UserSummaryDto }) {
  const [imageError, setImageError] = useState(false);

  useEffect(() => {
    setImageError(false);
  }, [author.avatarUrl]);

  if (author.avatarUrl && !imageError) {
    return (
      // eslint-disable-next-line @next/next/no-img-element
      <img
        src={author.avatarUrl}
        alt={`Ảnh đại diện của ${author.displayName}`}
        onError={() => setImageError(true)}
        className="h-8 w-8 shrink-0 rounded-full border border-line bg-surface-muted object-cover"
      />
    );
  }

  return (
    <span
      aria-hidden="true"
      className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-brand text-xs font-bold text-on-brand"
    >
      {getInitials(author.displayName, author.username)}
    </span>
  );
}

/**
 * Chuyển mảng phẳng CommentResponse[] từ API thành cây đa cấp theo parentId.
 * Nếu bình luận cha đã bị ẩn/xóa hoặc nằm ở trang khác, nhánh con tự được đẩy lên cấp gần nhất để không mất hội thoại.
 */
function buildCommentTree(comments: CommentResponse[]): CommentTreeNode[] {
  const ordered = [...comments].sort((a, b) => {
    const timeDiff =
      new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime();
    if (timeDiff !== 0) {
      return timeDiff;
    }
    return a.id.localeCompare(b.id);
  });

  const nodeMap = new Map<string, CommentTreeNode>();
  for (const comment of ordered) {
    nodeMap.set(comment.id, {
      comment,
      children: [],
      parentAuthorUsername: null,
      totalDescendants: 0,
    });
  }

  const roots: CommentTreeNode[] = [];
  for (const comment of ordered) {
    const node = nodeMap.get(comment.id);
    if (!node) {
      continue;
    }
    if (
      comment.parentId &&
      comment.parentId !== comment.id &&
      nodeMap.has(comment.parentId)
    ) {
      const parentNode = nodeMap.get(comment.parentId)!;
      node.parentAuthorUsername = parentNode.comment.author.username;
      parentNode.children.push(node);
    } else {
      roots.push(node);
    }
  }

  function countDescendants(node: CommentTreeNode): number {
    let total = 0;
    for (const child of node.children) {
      total += 1 + countDescendants(child);
    }
    node.totalDescendants = total;
    return total;
  }

  for (const root of roots) {
    countDescendants(root);
  }

  return roots;
}

/**
 * Cây bình luận đa cấp responsive (giới hạn thụt lề tối đa 3 cấp, gắn @username ở cấp sâu hơn,
 * thu gọn/mở rộng phản hồi, Optimistic Like, Sửa từ rawBody và Xóa có xác nhận).
 */
export function CommentTree({
  postId,
  comments,
  canDeleteAsGroupOwner = false,
  postInteractable = true,
  onCommentCreated,
  onCommentUpdated,
  onCommentDeleted,
}: CommentTreeProps) {
  const { user, isAuthenticated } = useAuth();
  const isUserRole = isAuthenticated && user?.role === "USER";

  const [expandedNodeIds, setExpandedNodeIds] = useState<Record<string, boolean>>(
    {}
  );
  const [replyingToId, setReplyingToId] = useState<string | null>(null);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editBody, setEditBody] = useState("");
  const [savingEdit, setSavingEdit] = useState(false);
  const [editError, setEditError] = useState<string | null>(null);

  const [deleteTarget, setDeleteTarget] = useState<CommentResponse | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  const [likeErrors, setLikeErrors] = useState<Record<string, string>>({});
  const likeInFlightRef = useRef<Set<string>>(new Set());

  const roots = useMemo(() => buildCommentTree(comments), [comments]);

  function toggleExpand(commentId: string) {
    setExpandedNodeIds((prev) => ({
      ...prev,
      [commentId]: !prev[commentId],
    }));
  }

  async function handleToggleLike(comment: CommentResponse) {
    const isCommentInteractable =
      comment.visibilityStatus === "PUBLISHED" ||
      comment.visibilityStatus === "PUBLISHED_FLAGGED";
    if (
      !isUserRole ||
      !postInteractable ||
      !isCommentInteractable ||
      likeInFlightRef.current.has(comment.id)
    ) {
      return;
    }

    const commentId = comment.id;
    likeInFlightRef.current.add(commentId);
    setLikeErrors((prev) => {
      if (!prev[commentId]) return prev;
      const next = { ...prev };
      delete next[commentId];
      return next;
    });

    const prevLiked = comment.likedByMe;
    const prevCount = comment.likeCount;
    const nextLiked = !prevLiked;
    const nextCount = Math.max(0, prevCount + (nextLiked ? 1 : -1));

    // Optimistic UI: chỉ vá 2 trường like trên bản ghi mới nhất, không ghi đè body/contentRevision
    onCommentUpdated(commentId, (prev) => ({
      ...prev,
      likedByMe: nextLiked,
      likeCount: nextCount,
    }));

    try {
      const serverResult = prevLiked
        ? await commentApi.unlikeComment(commentId)
        : await commentApi.likeComment(commentId);

      onCommentUpdated(commentId, (prev) => ({
        ...prev,
        likedByMe: serverResult.likedByMe,
        likeCount: serverResult.likeCount,
      }));
    } catch (err) {
      // Rollback chính xác chỉ 2 trường like trên bản ghi mới nhất nếu API thất bại
      onCommentUpdated(commentId, (prev) => ({
        ...prev,
        likedByMe: prevLiked,
        likeCount: prevCount,
      }));
      setLikeErrors((prev) => ({
        ...prev,
        [commentId]: getFriendlyErrorMessage(
          err,
          "Không thể thả tim bình luận lúc này."
        ),
      }));
    } finally {
      likeInFlightRef.current.delete(commentId);
    }
  }

  function handleStartEdit(comment: CommentResponse) {
    // RULE-A06: prefill từ rawBody gốc chưa che *** để không ghi đè *** vào CSDL
    setEditingId(comment.id);
    setEditBody(comment.rawBody ?? comment.body);
    setEditError(null);
    setReplyingToId(null);
  }

  async function handleSaveEdit(comment: CommentResponse) {
    if (savingEdit) {
      return;
    }
    const trimmed = editBody.trim();
    if (trimmed.length === 0) {
      setEditError("Nội dung bình luận không được để trống.");
      return;
    }
    if (editBody.length > MAX_COMMENT_BODY_LENGTH) {
      setEditError(
        `Nội dung bình luận không được vượt quá ${MAX_COMMENT_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    setSavingEdit(true);
    setEditError(null);
    try {
      const updated = await commentApi.updateComment(comment.id, {
        body: editBody,
      });
      onCommentUpdated(updated.id, (prev) =>
        likeInFlightRef.current.has(updated.id)
          ? {
              ...updated,
              likedByMe: prev.likedByMe,
              likeCount: prev.likeCount,
            }
          : updated
      );
      setEditingId(null);
      setEditBody("");
    } catch (err) {
      setEditError(
        getFriendlyErrorMessage(
          err,
          "Không thể lưu chỉnh sửa bình luận lúc này."
        )
      );
    } finally {
      setSavingEdit(false);
    }
  }

  async function handleConfirmDelete() {
    if (!deleteTarget || deleting) {
      return;
    }
    setDeleting(true);
    setDeleteError(null);
    try {
      await commentApi.deleteComment(deleteTarget.id);
      const removedId = deleteTarget.id;
      setDeleteTarget(null);
      if (replyingToId === removedId) {
        setReplyingToId(null);
      }
      if (editingId === removedId) {
        setEditingId(null);
      }
      onCommentDeleted(removedId);
    } catch (err) {
      setDeleteError(
        getFriendlyErrorMessage(
          err,
          "Không thể xóa bình luận lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setDeleting(false);
    }
  }

  function renderNode(node: CommentTreeNode, renderDepth: number) {
    const { comment, children, parentAuthorUsername, totalDescendants } = node;
    const visualDepth = Math.min(renderDepth, 3);
    const indentClass = VISUAL_INDENT_CLASSES[visualDepth];
    const isDeepAligned = renderDepth > 3 || comment.depth > 3;

    const isAuthor = isUserRole && user?.id === comment.author.id;
    const isCommentInteractable =
      comment.visibilityStatus === "PUBLISHED" ||
      comment.visibilityStatus === "PUBLISHED_FLAGGED";
    const isHeldForReview = comment.visibilityStatus === "HELD_FOR_REVIEW";
    const isHidden = comment.visibilityStatus === "HIDDEN";

    const canReply =
      isUserRole &&
      postInteractable &&
      isCommentInteractable &&
      comment.depth < MAX_COMMENT_DEPTH;
    const canEdit = isUserRole && comment.canEdit;
    const canDelete =
      isUserRole &&
      ((isAuthor && isCommentInteractable) || canDeleteAsGroupOwner);

    const isEditing = editingId === comment.id;
    const isReplying = replyingToId === comment.id;
    const isExpanded = Boolean(expandedNodeIds[comment.id]);

    // Cấp >= 2 mặc định thu gọn toàn bộ nhánh con; cấp 0–1 mặc định hiển thị 2 phản hồi đầu
    const defaultVisibleCount = renderDepth >= 2 ? 0 : DEFAULT_VISIBLE_REPLIES;
    const visibleChildren = isExpanded
      ? children
      : children.slice(0, defaultVisibleCount);
    const hiddenChildren = children.slice(visibleChildren.length);
    const hiddenReplyCount = hiddenChildren.reduce(
      (sum, child) => sum + 1 + child.totalDescendants,
      0
    );
    const canCollapse = isExpanded && children.length > defaultVisibleCount;
    const commentLikeError = likeErrors[comment.id];

    return (
      <div key={comment.id} className="space-y-2">
        <div
          className={[
            indentClass,
            visualDepth > 0 ? "border-l-2 border-line pl-3 sm:pl-4" : "",
          ]
            .filter(Boolean)
            .join(" ")}
        >
          <article className="rounded-2xl border border-line bg-surface p-3.5 shadow-xs">
            <div className="flex items-start gap-2.5">
              <Link
                href={`/profile/${encodeURIComponent(comment.author.username)}`}
                className="shrink-0 rounded-full"
              >
                <CommentAvatar author={comment.author} />
              </Link>

              <div className="min-w-0 flex-1">
                <header className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex min-w-0 flex-wrap items-center gap-x-1.5 gap-y-0.5">
                    <Link
                      href={`/profile/${encodeURIComponent(comment.author.username)}`}
                      className="truncate text-sm font-bold text-ink hover:text-brand hover:underline"
                    >
                      {comment.author.displayName}
                    </Link>
                    <span className="truncate text-xs text-ink-muted">
                      @{comment.author.username}
                    </span>
                    <span aria-hidden="true" className="text-xs text-ink-muted">
                      •
                    </span>
                    <time
                      dateTime={comment.createdAt}
                      title={formatDateTime(comment.createdAt)}
                      className="text-xs text-ink-muted"
                    >
                      {formatRelativeTime(comment.createdAt)}
                    </time>
                    {comment.contentRevision > 1 && (
                      <span className="text-[11px] text-ink-muted">
                        (Đã sửa)
                      </span>
                    )}
                    {comment.visibilityStatus !== "PUBLISHED" && (
                      <StatusBadge status={comment.visibilityStatus} size="sm" />
                    )}
                  </div>

                  {(canEdit || canDelete) && !isEditing && (
                    <div className="flex shrink-0 items-center gap-0.5">
                      {canEdit && (
                        <button
                          type="button"
                          onClick={() => handleStartEdit(comment)}
                          aria-label="Sửa bình luận"
                          title="Sửa bình luận"
                          className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-brand"
                        >
                          <Pencil className="h-3.5 w-3.5" aria-hidden="true" />
                        </button>
                      )}
                      {canDelete && (
                        <button
                          type="button"
                          onClick={() => {
                            setDeleteError(null);
                            setDeleteTarget(comment);
                          }}
                          aria-label="Xóa bình luận"
                          title="Xóa bình luận"
                          className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-rose-50 hover:text-danger"
                        >
                          <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                        </button>
                      )}
                    </div>
                  )}
                </header>

                {/* Nội dung bình luận hoặc form Sửa / thẻ trạng thái kiểm duyệt */}
                {isHeldForReview ? (
                  <div className="mt-2 flex items-center gap-2 rounded-xl border border-orange-200 bg-orange-50 px-3 py-2 text-xs font-medium text-orange-900">
                    <ShieldAlert
                      className="h-4 w-4 shrink-0 text-orange-700"
                      aria-hidden="true"
                    />
                    <span>
                      Bình luận đang được kiểm duyệt viên ưu tiên kiểm tra.
                    </span>
                  </div>
                ) : isHidden ? (
                  <div className="mt-2 flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900">
                    <EyeOff
                      className="h-4 w-4 shrink-0 text-rose-700"
                      aria-hidden="true"
                    />
                    <span>
                      Bình luận đã bị ẩn do vi phạm tiêu chuẩn an toàn.
                    </span>
                  </div>
                ) : isEditing ? (
                  <div className="mt-2 space-y-2">
                    <textarea
                      rows={3}
                      value={editBody}
                      onChange={(e) => {
                        setEditBody(e.target.value);
                        setEditError(null);
                      }}
                      disabled={savingEdit}
                      aria-label="Chỉnh sửa nội dung bình luận"
                      className="w-full resize-y rounded-xl border border-line-strong bg-surface-muted/40 px-3 py-2 text-sm text-ink focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
                    />

                    {editError && (
                      <p
                        role="alert"
                        className="flex items-center gap-1.5 text-xs font-medium text-danger"
                      >
                        <AlertCircle
                          className="h-3.5 w-3.5 shrink-0"
                          aria-hidden="true"
                        />
                        <span>{editError}</span>
                      </p>
                    )}

                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span
                        className={[
                          "text-xs font-semibold tabular-nums",
                          editBody.length > MAX_COMMENT_BODY_LENGTH
                            ? "text-danger"
                            : "text-ink-muted",
                        ].join(" ")}
                      >
                        {editBody.length.toLocaleString("vi-VN")}/
                        {MAX_COMMENT_BODY_LENGTH.toLocaleString("vi-VN")}
                      </span>
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() => {
                            setEditingId(null);
                            setEditError(null);
                          }}
                          disabled={savingEdit}
                          className="inline-flex min-h-8 items-center rounded-lg border border-line-strong bg-surface px-3 py-1 text-xs font-semibold text-ink hover:bg-surface-muted disabled:opacity-50"
                        >
                          Hủy
                        </button>
                        <button
                          type="button"
                          onClick={() => void handleSaveEdit(comment)}
                          disabled={
                            savingEdit ||
                            editBody.trim().length === 0 ||
                            editBody.length > MAX_COMMENT_BODY_LENGTH
                          }
                          className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-brand px-3 py-1 text-xs font-semibold text-on-brand hover:bg-brand-hover disabled:opacity-50"
                        >
                          {savingEdit && (
                            <Loader2
                              className="h-3.5 w-3.5 animate-spin"
                              aria-hidden="true"
                            />
                          )}
                          <span>{savingEdit ? "Đang lưu..." : "Lưu"}</span>
                        </button>
                      </div>
                    </div>
                  </div>
                ) : (
                  <p className="mt-1.5 whitespace-pre-wrap break-words text-sm leading-relaxed text-ink">
                    {isDeepAligned && parentAuthorUsername && (
                      <Link
                        href={`/profile/${encodeURIComponent(parentAuthorUsername)}`}
                        className="mr-1.5 inline-flex items-center rounded-md bg-brand-soft px-1.5 py-0.5 text-xs font-bold text-blue-900 hover:underline"
                      >
                        @{parentAuthorUsername}
                      </Link>
                    )}
                    {comment.body}
                  </p>
                )}

                {commentLikeError && (
                  <p
                    role="alert"
                    className="mt-1.5 text-xs font-medium text-danger"
                  >
                    {commentLikeError}
                  </p>
                )}

                {/* Thanh hành động bình luận: Thả tim & Trả lời */}
                {!isEditing && isCommentInteractable && (
                  <div className="mt-2 flex flex-wrap items-center gap-3 text-xs font-semibold text-ink-muted">
                    {!isAuthenticated ? (
                      <Link
                        href="/login"
                        className="inline-flex min-h-7 items-center gap-1 rounded-lg px-1.5 py-1 transition-colors hover:bg-surface-muted hover:text-rose-600"
                      >
                        <Heart className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>Thích</span>
                        {comment.likeCount > 0 && (
                          <span className="tabular-nums">
                            ({formatNumber(comment.likeCount)})
                          </span>
                        )}
                      </Link>
                    ) : (
                      <button
                        type="button"
                        onClick={() => void handleToggleLike(comment)}
                        disabled={!postInteractable}
                        aria-pressed={comment.likedByMe}
                        className={[
                          "inline-flex min-h-7 items-center gap-1 rounded-lg px-1.5 py-1 transition-colors disabled:opacity-50",
                          comment.likedByMe
                            ? "bg-rose-50 text-rose-700 hover:bg-rose-100"
                            : "hover:bg-surface-muted hover:text-rose-600",
                        ].join(" ")}
                      >
                        <Heart
                          className={`h-3.5 w-3.5 ${comment.likedByMe ? "fill-rose-500 text-rose-500" : ""}`}
                          aria-hidden="true"
                        />
                        <span>{comment.likedByMe ? "Đã thích" : "Thích"}</span>
                        {comment.likeCount > 0 && (
                          <span className="tabular-nums">
                            ({formatNumber(comment.likeCount)})
                          </span>
                        )}
                      </button>
                    )}

                    {canReply && (
                      <button
                        type="button"
                        onClick={() =>
                          setReplyingToId((prev) =>
                            prev === comment.id ? null : comment.id
                          )
                        }
                        className={[
                          "inline-flex min-h-7 items-center gap-1 rounded-lg px-1.5 py-1 transition-colors",
                          isReplying
                            ? "bg-brand-soft text-blue-900"
                            : "hover:bg-surface-muted hover:text-brand",
                        ].join(" ")}
                      >
                        <CornerDownRight
                          className="h-3.5 w-3.5"
                          aria-hidden="true"
                        />
                        <span>Trả lời</span>
                      </button>
                    )}
                  </div>
                )}
              </div>
            </div>
          </article>

          {/* Form phản hồi trực tiếp dưới bình luận này */}
          {isReplying && (
            <div className="mt-2">
              <CommentForm
                postId={postId}
                parentId={comment.id}
                replyToUsername={comment.author.username}
                onCancelReply={() => setReplyingToId(null)}
                onCreated={(created) => {
                  setReplyingToId(null);
                  setExpandedNodeIds((prev) => ({
                    ...prev,
                    [comment.id]: true,
                  }));
                  onCommentCreated(created);
                }}
                autoFocus
                compact
              />
            </div>
          )}
        </div>

        {/* Các phản hồi con (xếp ngang hàng với visualDepth = min(depth, 3) để không cộng dồn margin) */}
        {visibleChildren.map((child) => renderNode(child, renderDepth + 1))}

        {/* Nút Xem thêm / Thu gọn phản hồi */}
        {hiddenReplyCount > 0 && (
          <div className={VISUAL_INDENT_CLASSES[Math.min(renderDepth + 1, 3)]}>
            <button
              type="button"
              onClick={() => toggleExpand(comment.id)}
              aria-expanded={false}
              className="inline-flex min-h-8 items-center gap-1.5 rounded-xl px-2.5 py-1 text-xs font-bold text-brand transition-colors hover:bg-brand-soft/70"
            >
              <ChevronDown className="h-4 w-4" aria-hidden="true" />
              <span>
                Xem thêm {formatNumber(hiddenReplyCount)} phản hồi
              </span>
            </button>
          </div>
        )}

        {canCollapse && totalDescendants > 0 && (
          <div className={VISUAL_INDENT_CLASSES[Math.min(renderDepth + 1, 3)]}>
            <button
              type="button"
              onClick={() => toggleExpand(comment.id)}
              aria-expanded={true}
              className="inline-flex min-h-8 items-center gap-1.5 rounded-xl px-2.5 py-1 text-xs font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              <ChevronUp className="h-4 w-4" aria-hidden="true" />
              <span>Thu gọn phản hồi</span>
            </button>
          </div>
        )}
      </div>
    );
  }

  if (roots.length === 0) {
    return (
      <EmptyState
        icon={<MessageSquare className="h-6 w-6" />}
        title="Chưa có bình luận nào"
        description={
          isUserRole
            ? "Hãy là người đầu tiên gửi lời bình luận thân thiện cho bài viết này nhé!"
            : "Đăng nhập tài khoản học sinh ViKids để tham gia thảo luận nhé."
        }
      />
    );
  }

  return (
    <>
      <div className="space-y-3">
        {roots.map((root) => renderNode(root, 0))}
      </div>

      {/* Modal xác nhận xóa bình luận */}
      <Modal
        open={Boolean(deleteTarget)}
        onClose={deleting ? () => undefined : () => setDeleteTarget(null)}
        title="Xóa bình luận?"
        description="Bình luận sẽ được gỡ khỏi cuộc trò chuyện."
        maxWidthClassName="max-w-md"
        footer={
          <>
            <button
              type="button"
              onClick={() => setDeleteTarget(null)}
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
              <span>{deleting ? "Đang xóa..." : "Xóa bình luận"}</span>
            </button>
          </>
        }
      >
        <p className="text-sm text-ink-muted">
          Bạn có chắc chắn muốn xóa bình luận này không?
        </p>
        {deleteError && (
          <div
            role="alert"
            className="mt-3 flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-900"
          >
            <AlertCircle
              className="h-4 w-4 shrink-0 text-rose-700"
              aria-hidden="true"
            />
            <span>{deleteError}</span>
          </div>
        )}
      </Modal>
    </>
  );
}
