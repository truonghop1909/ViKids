"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import {
  AlertCircle,
  ArrowLeft,
  Lock,
  LogIn,
  MessageCircle,
  RefreshCw,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { Pagination } from "@/components/ui/Pagination";
import { CommentForm } from "@/features/comments/CommentForm";
import {
  CommentTree,
  type CommentUpdateArg,
} from "@/features/comments/CommentTree";
import { PostCard, type PostUpdateArg } from "@/features/feed/PostCard";
import { useAuth } from "@/hooks/useAuth";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import { commentApi, postApi } from "@/lib/endpoints";
import { formatNumber } from "@/lib/formatters";
import {
  applyModerationEventToComment,
  applyModerationEventToPost,
  isVisibilityRestrictedForOthers,
  redactSharedPostOnModerationEvent,
} from "@/lib/moderation-realtime";
import type { PageResponse } from "@/lib/types/auth";
import type { CommentResponse, PostResponse } from "@/lib/types/content";

const COMMENTS_PAGE_SIZE = 50;

function PostDetailSkeleton() {
  return (
    <div
      role="status"
      aria-live="polite"
      aria-label="Đang tải chi tiết bài viết"
      className="space-y-4"
    >
      <div className="rounded-2xl border border-line bg-surface p-5 shadow-card">
        <div className="flex items-center gap-3">
          <div className="h-10 w-10 animate-pulse rounded-full bg-surface-muted" />
          <div className="space-y-2">
            <div className="h-4 w-44 animate-pulse rounded bg-surface-muted" />
            <div className="h-3 w-28 animate-pulse rounded bg-surface-muted" />
          </div>
        </div>
        <div className="mt-4 space-y-2">
          <div className="h-4 w-full animate-pulse rounded bg-surface-muted" />
          <div className="h-4 w-4/5 animate-pulse rounded bg-surface-muted" />
        </div>
        <div className="mt-4 aspect-[16/9] w-full animate-pulse rounded-xl bg-surface-muted/80" />
      </div>

      <div className="space-y-3 rounded-2xl border border-line bg-surface p-4 shadow-card">
        <div className="h-4 w-36 animate-pulse rounded bg-surface-muted" />
        <div className="h-16 w-full animate-pulse rounded-xl bg-surface-muted/70" />
        <div className="h-16 w-full animate-pulse rounded-xl bg-surface-muted/70" />
      </div>
    </div>
  );
}

function CommentsSkeleton() {
  return (
    <div
      role="status"
      aria-live="polite"
      aria-label="Đang tải danh sách bình luận"
      className="space-y-3"
    >
      {[1, 2, 3].map((item) => (
        <div
          key={item}
          className="rounded-2xl border border-line bg-surface p-3.5 shadow-xs"
        >
          <div className="flex items-center gap-2.5">
            <div className="h-8 w-8 animate-pulse rounded-full bg-surface-muted" />
            <div className="h-3.5 w-36 animate-pulse rounded bg-surface-muted" />
          </div>
          <div className="mt-2.5 space-y-1.5 pl-10">
            <div className="h-3 w-5/6 animate-pulse rounded bg-surface-muted" />
            <div className="h-3 w-1/2 animate-pulse rounded bg-surface-muted" />
          </div>
        </div>
      ))}
    </div>
  );
}

function PostDetailContent({ postId }: { postId: string }) {
  const router = useRouter();
  const { user, isAuthenticated, isLoading: authLoading } = useAuth();

  const isUserRole = isAuthenticated && user?.role === "USER";

  const [post, setPost] = useState<PostResponse | null>(null);
  const [postLoading, setPostLoading] = useState(true);
  const [postError, setPostError] = useState<{
    status: number | null;
    message: string;
  } | null>(null);

  const [commentPage, setCommentPage] = useState(1);
  const [commentsData, setCommentsData] =
    useState<PageResponse<CommentResponse> | null>(null);
  const [commentsLoading, setCommentsLoading] = useState(true);
  const [commentsError, setCommentsError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const commentInputRef = useRef<HTMLTextAreaElement | null>(null);
  const recordedViewPostIdRef = useRef<string | null>(null);
  const isMountedRef = useRef(true);
  const postRequestSeqRef = useRef(0);
  const commentRequestSeqRef = useRef(0);
  const postRef = useRef<PostResponse | null>(null);
  postRef.current = post;
  const commentsDataRef = useRef<PageResponse<CommentResponse> | null>(null);
  commentsDataRef.current = commentsData;

  useEffect(() => {
    isMountedRef.current = true;
    return () => {
      isMountedRef.current = false;
    };
  }, []);

  // Reset trạng thái phân trang bình luận khi chuyển sang bài viết khác
  useEffect(() => {
    setCommentPage(1);
    setCommentsData(null);
    setPost(null);
  }, [postId]);

  // Tải chi tiết bài viết
  useEffect(() => {
    if (authLoading || !postId) {
      return;
    }

    const currentSeq = ++postRequestSeqRef.current;
    setPostLoading(true);
    setPostError(null);

    (async () => {
      try {
        const fetched = await postApi.getPostById(postId);
        if (currentSeq !== postRequestSeqRef.current) {
          return;
        }
        setPost(fetched);
      } catch (err) {
        if (currentSeq !== postRequestSeqRef.current) {
          return;
        }
        setPost(null);
        setPostError({
          status: isApiError(err) ? err.status : null,
          message: getFriendlyErrorMessage(
            err,
            "Không thể tải chi tiết bài viết lúc này."
          ),
        });
      } finally {
        if (currentSeq === postRequestSeqRef.current) {
          setPostLoading(false);
        }
      }
    })();
  }, [authLoading, postId, user?.id, reloadNonce]);

  const currentPostId = post?.id ?? null;
  const currentPostVisibility = post?.visibilityStatus ?? null;

  // Ghi nhận lượt xem đúng 1 lần mỗi lần mở bài (Backend khử trùng 15 phút chống F5),
  // chỉ phụ thuộc [post?.id, post?.visibilityStatus] và dùng isMountedRef để an toàn dưới React StrictMode.
  useEffect(() => {
    if (!currentPostId || recordedViewPostIdRef.current === currentPostId) {
      return;
    }
    const isPubliclyVisible =
      currentPostVisibility === "PUBLISHED" ||
      currentPostVisibility === "PUBLISHED_FLAGGED";
    if (!isPubliclyVisible) {
      return;
    }

    recordedViewPostIdRef.current = currentPostId;

    void postApi
      .recordView(currentPostId)
      .then((result) => {
        if (!isMountedRef.current) return;
        setPost((prev) =>
          prev && prev.id === result.postId
            ? { ...prev, viewCount: Math.max(prev.viewCount, result.viewCount) }
            : prev
        );
      })
      .catch(() => {
        // Không làm ảnh hưởng trải nghiệm đọc nếu lời gọi thống kê lượt xem lỗi tạm thời
      });
  }, [currentPostId, currentPostVisibility]);

  const loadComments = useCallback(
    async (targetPostId: string, targetPage: number) => {
      const currentSeq = ++commentRequestSeqRef.current;
      setCommentsLoading(true);
      setCommentsError(null);

      try {
        const result = await commentApi.getPostComments(targetPostId, {
          page: targetPage,
          size: COMMENTS_PAGE_SIZE,
        });
        if (currentSeq !== commentRequestSeqRef.current) {
          return;
        }
        setCommentsData(result);
      } catch (err) {
        if (currentSeq !== commentRequestSeqRef.current) {
          return;
        }
        setCommentsError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách bình luận lúc này."
          )
        );
      } finally {
        if (currentSeq === commentRequestSeqRef.current) {
          setCommentsLoading(false);
        }
      }
    },
    []
  );

  useEffect(() => {
    if (authLoading || !currentPostId) {
      return;
    }
    void loadComments(currentPostId, commentPage);
  }, [authLoading, currentPostId, commentPage, reloadNonce, loadComments]);

  // Cập nhật realtime trạng thái kiểm duyệt của bài viết hiện tại & bình luận trong trang Chi tiết bài viết (P3-07)
  useSseEvents({
    onModerationUpdated: (event) => {
      const currentUserId = user?.id;

      if (event.entityType === "POST" && event.entityId === postId) {
        if (event.visibilityStatus === "DELETED_BY_AUTHOR") {
          setPost(null);
          setPostError({
            status: 404,
            message: "Bài viết này không còn tồn tại hoặc đã bị tác giả xóa.",
          });
          return;
        }

        const currentPost = postRef.current;
        const shouldRefetchPost = Boolean(
          currentPost &&
            currentPost.id === event.entityId &&
            isVisibilityRestrictedForOthers(currentPost.visibilityStatus) &&
            event.visibilityStatus === "PUBLISHED"
        );

        setPost((prev) => {
          if (!prev || prev.id !== event.entityId) return prev;
          return applyModerationEventToPost(prev, event, currentUserId);
        });

        if (shouldRefetchPost) {
          void postApi
            .getPostById(postId)
            .then((fresh) => {
              if (isMountedRef.current) {
                setPost(fresh);
              }
            })
            .catch(() => {
              // Giữ nguyên trạng thái đã cập nhật từ SSE nếu gọi lại API lỗi tạm thời
            });
        }
        return;
      }

      // Nếu bài viết hiện tại đang chia sẻ bài gốc vừa bị tạm giữ/ẩn/xóa -> ẩn khung nhúng ngay (RULE-S02)
      if (event.entityType === "POST") {
        setPost((prev) => {
          if (!prev) return prev;
          return redactSharedPostOnModerationEvent(prev, event);
        });
        return;
      }

      if (event.entityType === "COMMENT") {
        const restrictedForOthers = isVisibilityRestrictedForOthers(
          event.visibilityStatus
        );
        const existingComment = commentsDataRef.current?.items.find(
          (item) => item.id === event.entityId
        );
        if (!existingComment) {
          return;
        }
        const isExistingAuthor = Boolean(
          currentUserId && existingComment.author.id === currentUserId
        );
        const willRemoveFromVisible = !isExistingAuthor && restrictedForOthers;

        setCommentsData((prev) => {
          if (!prev) return prev;
          let removedCount = 0;
          let changed = false;
          const nextItems: CommentResponse[] = [];

          for (const item of prev.items) {
            if (item.id === event.entityId) {
              const isAuthor = Boolean(
                currentUserId && item.author.id === currentUserId
              );
              if (!isAuthor && restrictedForOthers) {
                removedCount += 1;
                changed = true;
                continue;
              }
              const updated = applyModerationEventToComment(
                item,
                event,
                currentUserId
              );
              if (updated !== item) {
                changed = true;
              }
              nextItems.push(updated);
              continue;
            }
            nextItems.push(item);
          }

          if (!changed) return prev;
          return {
            ...prev,
            items: nextItems,
            totalItems: Math.max(0, prev.totalItems - removedCount),
          };
        });

        if (willRemoveFromVisible) {
          setPost((prev) =>
            prev
              ? {
                  ...prev,
                  commentCount: Math.max(0, prev.commentCount - 1),
                }
              : prev
          );
        }
      }
    },
  });

  function handleFocusCommentForm() {
    commentInputRef.current?.focus();
    commentInputRef.current?.scrollIntoView({
      behavior: "smooth",
      block: "center",
    });
  }

  function handlePostUpdated(updatedPostId: string, update: PostUpdateArg) {
    setPost((prev) => {
      if (!prev || prev.id !== updatedPostId) return prev;
      return typeof update === "function" ? update(prev) : update;
    });
  }

  function handleCommentCreated(created: CommentResponse) {
    // Tránh cộng thừa commentCount khi Backend replay cùng bản ghi qua Idempotency-Key
    const alreadyExists = Boolean(
      commentsDataRef.current?.items.some((item) => item.id === created.id)
    );
    if (alreadyExists) {
      return;
    }

    setCommentsData((prev) => {
      if (!prev) {
        return {
          items: [created],
          page: 1,
          size: COMMENTS_PAGE_SIZE,
          totalItems: 1,
          totalPages: 1,
          hasNext: false,
        };
      }
      if (prev.items.some((item) => item.id === created.id)) {
        return prev;
      }
      return {
        ...prev,
        items: [...prev.items, created],
        totalItems: prev.totalItems + 1,
      };
    });

    setPost((prev) =>
      prev ? { ...prev, commentCount: prev.commentCount + 1 } : prev
    );
  }

  function handleCommentUpdated(
    commentId: string,
    update: CommentUpdateArg
  ) {
    setCommentsData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.map((item) => {
          if (item.id !== commentId) return item;
          return typeof update === "function" ? update(item) : update;
        }),
      };
    });
  }

  function handleCommentDeleted(commentId: string) {
    setCommentsData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.filter((item) => item.id !== commentId),
        totalItems: Math.max(0, prev.totalItems - 1),
      };
    });

    setPost((prev) =>
      prev
        ? { ...prev, commentCount: Math.max(0, prev.commentCount - 1) }
        : prev
    );
  }

  const isPostInteractable =
    post !== null &&
    (post.visibilityStatus === "PUBLISHED" ||
      post.visibilityStatus === "PUBLISHED_FLAGGED");
  const isForbiddenOrNotFound =
    postError?.status === 403 || postError?.status === 404;

  return (
    <main className="mx-auto w-full max-w-3xl space-y-5 px-4 py-6 sm:px-6 sm:py-8">
      {/* Thanh quay lại Bảng tin */}
      <div className="flex items-center justify-between gap-3">
        <Link
          href="/"
          className="inline-flex min-h-10 items-center gap-2 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink shadow-xs transition-colors hover:bg-surface-muted"
        >
          <ArrowLeft className="h-4 w-4 text-brand" aria-hidden="true" />
          <span>Quay lại Bảng tin</span>
        </Link>
      </div>

      {/* Loading bài viết */}
      {(authLoading || postLoading) && <PostDetailSkeleton />}

      {/* Lỗi 403/404 hoặc lỗi tải bài viết */}
      {!authLoading && !postLoading && postError && (
        <section
          role="alert"
          className="rounded-2xl border border-line bg-surface p-6 text-center shadow-card sm:p-8"
        >
          <div
            className={[
              "mx-auto flex h-12 w-12 items-center justify-center rounded-2xl",
              postError.status === 403
                ? "bg-amber-50 text-amber-700"
                : "bg-rose-50 text-danger",
            ].join(" ")}
          >
            {postError.status === 403 ? (
              <Lock className="h-6 w-6" aria-hidden="true" />
            ) : (
              <AlertCircle className="h-6 w-6" aria-hidden="true" />
            )}
          </div>

          <h1 className="mt-4 text-xl font-bold text-ink">
            {postError.status === 403
              ? "Bạn chưa có quyền xem bài viết này"
              : postError.status === 404
                ? "Bài viết không còn tồn tại hoặc đã bị ẩn"
                : "Không thể tải chi tiết bài viết"}
          </h1>
          <p className="mx-auto mt-2 max-w-md text-sm text-ink-muted">
            {postError.message}
          </p>

          <div className="mt-6 flex flex-wrap items-center justify-center gap-2.5">
            <Link
              href="/"
              className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
            >
              <ArrowLeft className="h-4 w-4" aria-hidden="true" />
              <span>Về Bảng tin</span>
            </Link>

            {postError.status === 403 && !isAuthenticated && (
              <Link
                href={`/login?next=${encodeURIComponent(`/posts/${postId}`)}`}
                className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <LogIn className="h-4 w-4 text-brand" aria-hidden="true" />
                <span>Đăng nhập</span>
              </Link>
            )}

            {!isForbiddenOrNotFound && (
              <button
                type="button"
                onClick={() => setReloadNonce((prev) => prev + 1)}
                className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <RefreshCw className="h-4 w-4" aria-hidden="true" />
                <span>Thử lại</span>
              </button>
            )}
          </div>
        </section>
      )}

      {/* Chi tiết bài viết & Khu vực bình luận */}
      {!authLoading && !postLoading && post && (
        <>
          <PostCard
            post={post}
            isDetailView
            onCommentClick={handleFocusCommentForm}
            onUpdated={handlePostUpdated}
            onDeleted={() => router.push("/")}
          />

          <section
            id="comments"
            aria-labelledby="comments-heading"
            className="space-y-4"
          >
            <div className="flex items-center justify-between gap-2 px-1">
              <h2
                id="comments-heading"
                className="inline-flex items-center gap-2 text-lg font-bold text-ink"
              >
                <MessageCircle className="h-5 w-5 text-brand" aria-hidden="true" />
                <span>Bình luận ({formatNumber(post.commentCount)})</span>
              </h2>
            </div>

            {/* Form nhập bình luận mới cho USER hoặc lời nhắc đăng nhập cho Guest */}
            {isPostInteractable && isUserRole && (
              <CommentForm
                postId={post.id}
                textareaRef={commentInputRef}
                onCreated={handleCommentCreated}
              />
            )}

            {isPostInteractable && !isAuthenticated && (
              <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-line bg-surface p-4 shadow-xs">
                <p className="text-sm text-ink-muted">
                  Đăng nhập tài khoản học sinh ViKids để viết bình luận và thả
                  tim nhé.
                </p>
                <Link
                  href={`/login?next=${encodeURIComponent(`/posts/${post.id}`)}`}
                  className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                >
                  <LogIn className="h-4 w-4" aria-hidden="true" />
                  <span>Đăng nhập</span>
                </Link>
              </div>
            )}

            {/* Danh sách bình luận */}
            {commentsLoading ? (
              <CommentsSkeleton />
            ) : commentsError ? (
              <div
                role="alert"
                className="rounded-2xl border border-rose-200 bg-surface p-5 text-center shadow-xs"
              >
                <p className="text-sm font-medium text-rose-900">
                  {commentsError}
                </p>
                <button
                  type="button"
                  onClick={() => void loadComments(post.id, commentPage)}
                  className="mt-3 inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-1.5 text-xs font-semibold text-ink hover:bg-surface-muted"
                >
                  <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Tải lại bình luận</span>
                </button>
              </div>
            ) : (
              <>
                <CommentTree
                  postId={post.id}
                  comments={commentsData?.items ?? []}
                  postInteractable={isPostInteractable}
                  onCommentCreated={handleCommentCreated}
                  onCommentUpdated={handleCommentUpdated}
                  onCommentDeleted={handleCommentDeleted}
                />

                {commentsData && (
                  <Pagination
                    page={commentsData.page}
                    totalPages={commentsData.totalPages}
                    totalItems={commentsData.totalItems}
                    hasNext={commentsData.hasNext}
                    onPageChange={(nextPage) => setCommentPage(nextPage)}
                  />
                )}
              </>
            )}
          </section>
        </>
      )}
    </main>
  );
}

export default function PostDetailPage() {
  const params = useParams<{ postId: string }>();
  const rawPostId = params?.postId;
  const postId = Array.isArray(rawPostId) ? rawPostId[0] : (rawPostId ?? "");

  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
      <PostDetailContent postId={postId} />
    </RoleGuard>
  );
}
