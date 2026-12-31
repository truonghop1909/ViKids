"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import {
  AlertCircle,
  ArrowLeft,
  Flag,
  GraduationCap,
  KeyRound,
  Pencil,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  User as UserIcon,
  UserX,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { PresetAvatar, PresetCover } from "@/components/ui/PresetVisual";
import { PostCard, type PostUpdateArg } from "@/features/feed/PostCard";
import {
  FriendActionButtons,
  type FriendRelationStatus,
} from "@/features/friends/FriendActionButtons";
import { ChangePasswordModal } from "@/features/profile/ChangePasswordModal";
import { EditProfileModal } from "@/features/profile/EditProfileModal";
import { useAuth } from "@/hooks/useAuth";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import { userApi } from "@/lib/endpoints";
import {
  applyModerationEventToPost,
  isVisibilityRestrictedForOthers,
  redactSharedPostOnModerationEvent,
} from "@/lib/moderation-realtime";
import {
  GENDER_LABELS,
  getInterestLabel,
  GRADE_LEVEL_LABELS,
} from "@/lib/presets";
import type { PageResponse, UserProfileResponse } from "@/lib/types/auth";
import type { PostResponse } from "@/lib/types/content";

const PROFILE_POSTS_PAGE_SIZE = 10;

function ProfileSkeleton() {
  return (
    <div
      role="status"
      aria-label="Đang tải trang cá nhân"
      className="space-y-5"
    >
      <div className="overflow-hidden rounded-2xl border border-line bg-surface shadow-card">
        <div className="h-36 w-full animate-pulse bg-surface-muted sm:h-48" />
        <div className="px-5 pb-6 pt-0 sm:px-6">
          <div className="-mt-12 flex flex-col gap-4 sm:-mt-14 sm:flex-row sm:items-end sm:justify-between">
            <div className="h-24 w-24 animate-pulse rounded-full border-4 border-surface bg-surface-muted" />
            <div className="flex gap-2">
              <div className="h-10 w-32 animate-pulse rounded-xl bg-surface-muted" />
              <div className="h-10 w-28 animate-pulse rounded-xl bg-surface-muted" />
            </div>
          </div>
          <div className="mt-4 space-y-2.5">
            <div className="h-6 w-48 animate-pulse rounded bg-surface-muted" />
            <div className="h-4 w-32 animate-pulse rounded bg-surface-muted" />
            <div className="h-4 w-3/4 animate-pulse rounded bg-surface-muted" />
          </div>
        </div>
      </div>

      <div className="space-y-4">
        <div className="h-40 animate-pulse rounded-2xl border border-line bg-surface" />
        <div className="h-40 animate-pulse rounded-2xl border border-line bg-surface" />
      </div>
    </div>
  );
}

function ProfileContent() {
  const params = useParams<{ username: string }>();
  const router = useRouter();
  const { user, isAuthenticated } = useAuth();

  const rawParam = Array.isArray(params?.username)
    ? params.username[0]
    : params?.username ?? "";
  let username = rawParam;
  try {
    username = decodeURIComponent(rawParam);
  } catch {
    username = rawParam;
  }

  const [profile, setProfile] = useState<UserProfileResponse | null>(null);
  const [profileLoading, setProfileLoading] = useState(true);
  const [notFound, setNotFound] = useState(false);
  const [profileError, setProfileError] = useState<string | null>(null);

  const [postsPage, setPostsPage] = useState(1);
  const [postsData, setPostsData] = useState<PageResponse<PostResponse> | null>(
    null
  );
  const [postsLoading, setPostsLoading] = useState(true);
  const [postsError, setPostsError] = useState<string | null>(null);

  const [editModalOpen, setEditModalOpen] = useState(false);
  const [passwordModalOpen, setPasswordModalOpen] = useState(false);
  // Hook Chặng 5: thay nội dung Modal này bằng ReportModal(entityType="USER", entityId=profile.id) tại P5-05
  const [reportModalOpen, setReportModalOpen] = useState(false);

  const profileRequestSeqRef = useRef(0);
  const postsRequestSeqRef = useRef(0);
  const lastFetchedUsernameRef = useRef(username);

  const loadProfile = useCallback(async () => {
    const currentSeq = ++profileRequestSeqRef.current;
    if (!username) {
      setNotFound(true);
      setProfileLoading(false);
      return;
    }
    setProfileLoading(true);
    setNotFound(false);
    setProfileError(null);
    try {
      const data = await userApi.getPublicProfile(username);
      if (currentSeq !== profileRequestSeqRef.current) {
        return;
      }
      setProfile(data);
    } catch (err) {
      if (currentSeq !== profileRequestSeqRef.current) {
        return;
      }
      if (isApiError(err) && err.status === 404) {
        setNotFound(true);
        setProfile(null);
      } else {
        setProfileError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải hồ sơ người dùng lúc này. Bạn thử lại nhé."
          )
        );
      }
    } finally {
      if (currentSeq === profileRequestSeqRef.current) {
        setProfileLoading(false);
      }
    }
  }, [username]);

  const loadPosts = useCallback(
    async (pageNumber: number) => {
      const currentSeq = ++postsRequestSeqRef.current;
      if (!username) {
        setPostsLoading(false);
        return;
      }
      setPostsLoading(true);
      setPostsError(null);
      try {
        const res = await userApi.getUserPosts(username, {
          page: pageNumber,
          size: PROFILE_POSTS_PAGE_SIZE,
        });
        if (currentSeq !== postsRequestSeqRef.current) {
          return;
        }
        setPostsData(res);
      } catch (err) {
        if (currentSeq !== postsRequestSeqRef.current) {
          return;
        }
        if (isApiError(err) && err.status === 404) {
          setPostsData(null);
        } else {
          setPostsError(
            getFriendlyErrorMessage(
              err,
              "Không thể tải danh sách bài viết lúc này."
            )
          );
        }
      } finally {
        if (currentSeq === postsRequestSeqRef.current) {
          setPostsLoading(false);
        }
      }
    },
    [username]
  );

  useEffect(() => {
    void loadProfile();
  }, [loadProfile]);

  // Gộp kiểm tra reset postsPage = 1 khi đổi username để không bắn thừa 1 request với số trang cũ
  useEffect(() => {
    if (lastFetchedUsernameRef.current !== username) {
      if (postsPage !== 1) {
        setPostsPage(1);
        return;
      }
      lastFetchedUsernameRef.current = username;
    }
    if (notFound) return;
    void loadPosts(postsPage);
  }, [username, postsPage, notFound, loadPosts]);

  // Đồng bộ realtime trạng thái kiểm duyệt cho bài viết đang hiển thị trên trang Hồ sơ (P3-07)
  useSseEvents({
    onModerationUpdated: (event) => {
      if (event.entityType !== "POST") return;
      const currentUserId = user?.id;
      const restrictedForOthers = isVisibilityRestrictedForOthers(
        event.visibilityStatus
      );

      setPostsData((prev) => {
        if (!prev) return prev;
        let removedCount = 0;
        let changed = false;
        const nextItems: PostResponse[] = [];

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
            const updated = applyModerationEventToPost(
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

          // Nếu bài chia sẻ trên Hồ sơ đang nhúng bài gốc vừa bị tạm giữ/ẩn/xóa -> ẩn khung nhúng ngay (RULE-S02)
          const redacted = redactSharedPostOnModerationEvent(item, event);
          if (redacted !== item) {
            changed = true;
            nextItems.push(redacted);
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
    },
  });

  function handlePostUpdated(postId: string, update: PostUpdateArg) {
    setPostsData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.map((item) => {
          if (item.id !== postId) return item;
          return typeof update === "function" ? update(item) : update;
        }),
      };
    });
  }

  function handlePostDeleted(postId: string) {
    setPostsData((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.filter((item) => item.id !== postId),
        totalItems: Math.max(0, prev.totalItems - 1),
      };
    });
  }

  function handleFriendshipStatusChange(nextStatus: FriendRelationStatus) {
    if (nextStatus === "BLOCKED") {
      return;
    }
    setProfile((prev) =>
      prev
        ? {
            ...prev,
            friendshipStatus: nextStatus,
          }
        : prev
    );
  }

  const isSelf =
    profile !== null &&
    (profile.friendshipStatus === "SELF" ||
      (isAuthenticated && user?.id === profile.id));
  const canInteractWithOtherUser =
    isAuthenticated && user?.role === "USER" && profile !== null && !isSelf;

  if (profileLoading) {
    return <ProfileSkeleton />;
  }

  if (notFound) {
    return (
      <div className="rounded-2xl border border-line bg-surface p-8 text-center shadow-card sm:p-10">
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl bg-surface-muted text-ink-muted">
          <UserX className="h-7 w-7" aria-hidden="true" />
        </div>
        <h1 className="mt-4 text-xl font-extrabold text-ink">
          Không tìm thấy hồ sơ người dùng
        </h1>
        <p className="mx-auto mt-2 max-w-md text-sm text-ink-muted">
          Tài khoản <strong className="text-ink">@{username}</strong> không tồn
          tại, hiện đang tạm ngưng hoặc không còn hiển thị do thiết lập chặn
          giữa hai bên.
        </p>
        <div className="mt-6 flex flex-wrap items-center justify-center gap-2.5">
          <Link
            href="/"
            className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            <ArrowLeft className="h-4 w-4" aria-hidden="true" />
            <span>Về Bảng tin</span>
          </Link>
          {isAuthenticated && user?.role === "USER" && (
            <Link
              href="/friends"
              className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink hover:bg-surface-muted"
            >
              <span>Quản lý Bạn bè &amp; Chặn</span>
            </Link>
          )}
        </div>
      </div>
    );
  }

  if (profileError || !profile) {
    return (
      <div
        role="alert"
        className="flex flex-col items-center gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-6 py-10 text-center"
      >
        <AlertCircle className="h-8 w-8 text-danger" aria-hidden="true" />
        <p className="text-sm font-semibold text-rose-900">
          {profileError ?? "Không thể tải hồ sơ lúc này."}
        </p>
        <button
          type="button"
          onClick={() => {
            void loadProfile();
            void loadPosts(postsPage);
          }}
          className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
        >
          <RefreshCw className="h-4 w-4" aria-hidden="true" />
          <span>Thử lại</span>
        </button>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      {/* Thẻ thông tin Hồ sơ cá nhân */}
      <section
        aria-label="Thông tin hồ sơ cá nhân"
        className="overflow-hidden rounded-2xl border border-line bg-surface shadow-card"
      >
        <PresetCover presetUrl={profile.coverUrl} showLabelBadge />

        <div className="px-5 pb-6 pt-0 sm:px-6">
          <div className="-mt-11 flex flex-col gap-4 sm:-mt-13 sm:flex-row sm:items-end sm:justify-between">
            <div className="flex items-end gap-4">
              <div className="rounded-full border-4 border-surface bg-surface shadow-sm">
                <PresetAvatar
                  presetUrl={profile.avatarUrl}
                  displayName={profile.displayName}
                  username={profile.username}
                  size="xl"
                />
              </div>
            </div>

            {/* Nhóm hành động chính của chủ hồ sơ hoặc khách/bạn bè */}
            <div className="flex flex-wrap items-center gap-2">
              {isSelf && (
                <>
                  <button
                    type="button"
                    onClick={() => setEditModalOpen(true)}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
                  >
                    <Pencil className="h-4 w-4" aria-hidden="true" />
                    <span>Chỉnh sửa hồ sơ</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setPasswordModalOpen(true)}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                  >
                    <KeyRound className="h-4 w-4 text-brand" aria-hidden="true" />
                    <span>Đổi mật khẩu</span>
                  </button>
                  <Link
                    href="/me/moderation"
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                  >
                    <ShieldCheck
                      className="h-4 w-4 text-emerald-600"
                      aria-hidden="true"
                    />
                    <span>Kiểm duyệt của tôi</span>
                  </Link>
                </>
              )}

              {canInteractWithOtherUser && (
                <>
                  <FriendActionButtons
                    targetUserId={profile.id}
                    targetUsername={profile.username}
                    targetDisplayName={profile.displayName}
                    friendshipStatus={profile.friendshipStatus}
                    onStatusChange={handleFriendshipStatusChange}
                    onBlocked={() => {
                      // Sau khi chặn 2 chiều, GET /users/{username} sẽ trả 404 nên điều hướng mượt về /friends
                      router.push("/friends");
                    }}
                  />
                  <button
                    type="button"
                    onClick={() => setReportModalOpen(true)}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-amber-200 bg-amber-50/80 px-3.5 py-2 text-sm font-semibold text-amber-900 transition-colors hover:bg-amber-100"
                  >
                    <Flag className="h-4 w-4" aria-hidden="true" />
                    <span>Báo cáo người dùng</span>
                  </button>
                </>
              )}
            </div>
          </div>

          <div className="mt-4">
            <div className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1">
              <h1 className="text-2xl font-extrabold text-ink">
                {profile.displayName}
              </h1>
              <span className="text-sm font-medium text-ink-muted">
                @{profile.username}
              </span>
            </div>

            {profile.bio && (
              <p className="mt-2.5 max-w-2xl whitespace-pre-wrap break-words text-sm leading-relaxed text-ink">
                {profile.bio}
              </p>
            )}

            {/* Metadata học sinh: cấp học, giới tính & sở thích */}
            <div className="mt-4 flex flex-wrap items-center gap-2">
              {profile.gradeLevel && (
                <span className="inline-flex items-center gap-1.5 rounded-full border border-blue-200 bg-brand-soft/80 px-3 py-1 text-xs font-semibold text-blue-900">
                  <GraduationCap className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{GRADE_LEVEL_LABELS[profile.gradeLevel]}</span>
                </span>
              )}

              {profile.gender && profile.gender !== "UNSPECIFIED" && (
                <span className="inline-flex items-center gap-1.5 rounded-full border border-line bg-surface-muted px-3 py-1 text-xs font-semibold text-ink">
                  <UserIcon
                    className="h-3.5 w-3.5 text-ink-muted"
                    aria-hidden="true"
                  />
                  <span>{GENDER_LABELS[profile.gender]}</span>
                </span>
              )}

              {profile.interests.length > 0 && (
                <div
                  aria-label="Sở thích"
                  className="flex flex-wrap items-center gap-1.5"
                >
                  {profile.interests.map((code) => (
                    <span
                      key={code}
                      className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-sunny-soft/75 px-3 py-1 text-xs font-semibold text-amber-950"
                    >
                      <Sparkles
                        className="h-3 w-3 text-amber-600"
                        aria-hidden="true"
                      />
                      <span>{getInterestLabel(code)}</span>
                    </span>
                  ))}
                </div>
              )}
            </div>
          </div>
        </div>
      </section>

      {/* Danh sách bài viết của tác giả */}
      <section aria-labelledby="profile-posts-heading" className="space-y-4">
        <div className="flex items-center justify-between gap-2">
          <h2
            id="profile-posts-heading"
            className="text-lg font-extrabold text-ink"
          >
            Bài viết của {isSelf ? "bạn" : profile.displayName}
            {typeof postsData?.totalItems === "number" && (
              <span className="ml-2 text-sm font-semibold text-ink-muted">
                ({postsData.totalItems.toLocaleString("vi-VN")})
              </span>
            )}
          </h2>
        </div>

        {postsLoading ? (
          <div className="space-y-4" role="status" aria-label="Đang tải bài viết">
            {[0, 1].map((idx) => (
              <div
                key={idx}
                className="space-y-3 rounded-2xl border border-line bg-surface p-5 shadow-card"
              >
                <div className="flex items-center gap-3">
                  <div className="h-10 w-10 animate-pulse rounded-full bg-surface-muted" />
                  <div className="space-y-1.5">
                    <div className="h-4 w-36 animate-pulse rounded bg-surface-muted" />
                    <div className="h-3 w-24 animate-pulse rounded bg-surface-muted" />
                  </div>
                </div>
                <div className="h-16 animate-pulse rounded-xl bg-surface-muted/70" />
              </div>
            ))}
          </div>
        ) : postsError ? (
          <div
            role="alert"
            className="flex flex-col items-center gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-6 py-8 text-center"
          >
            <AlertCircle className="h-6 w-6 text-danger" aria-hidden="true" />
            <p className="text-sm font-medium text-rose-900">{postsError}</p>
            <button
              type="button"
              onClick={() => void loadPosts(postsPage)}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand hover:bg-brand-hover"
            >
              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          </div>
        ) : !postsData || postsData.items.length === 0 ? (
          <EmptyState
            title={
              isSelf
                ? "Bạn chưa có bài viết nào"
                : `${profile.displayName} chưa chia sẻ bài viết công khai nào`
            }
            description={
              isSelf
                ? "Hãy quay lại Bảng tin để chia sẻ câu chuyện học tập hoặc bức tranh đầu tiên của bạn nhé."
                : "Các bài viết công khai của bạn ấy sẽ hiển thị tại đây."
            }
            action={
              isSelf ? (
                <Link
                  href="/"
                  className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
                >
                  Đăng bài trên Bảng tin
                </Link>
              ) : undefined
            }
          />
        ) : (
          <div className="space-y-4">
            {postsData.items.map((post) => (
              <PostCard
                key={post.id}
                post={post}
                onUpdated={handlePostUpdated}
                onDeleted={handlePostDeleted}
              />
            ))}

            <Pagination
              page={postsData.page}
              totalPages={postsData.totalPages}
              totalItems={postsData.totalItems}
              hasNext={postsData.hasNext}
              onPageChange={setPostsPage}
              disabled={postsLoading}
            />
          </div>
        )}
      </section>

      {/* Modals cho chính chủ hồ sơ */}
      {isSelf && (
        <>
          <EditProfileModal
            open={editModalOpen}
            onClose={() => setEditModalOpen(false)}
            profile={profile}
            onSaved={(updated) => {
              setProfile(updated);
              // Làm mới danh sách bài viết để tác giả trên thẻ bài viết đồng bộ tên/avatar mới
              void loadPosts(postsPage);
            }}
          />
          <ChangePasswordModal
            open={passwordModalOpen}
            onClose={() => setPasswordModalOpen(false)}
          />
        </>
      )}

      {/* Điểm nối sạch cho ReportModal (entityType = "USER") ở Chặng 5 (P5-05) */}
      <Modal
        open={reportModalOpen}
        onClose={() => setReportModalOpen(false)}
        title={`Báo cáo tài khoản ${profile.displayName}`}
        description="Gửi báo cáo an toàn đến đội ngũ Kiểm duyệt viên người Việt 24/7."
        footer={
          <button
            type="button"
            onClick={() => setReportModalOpen(false)}
            className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            Đã hiểu
          </button>
        }
      >
        <div className="space-y-2.5 text-sm text-ink-muted">
          <p>
            Tính năng gửi báo cáo tài khoản{" "}
            <strong className="font-semibold text-ink">
              @{profile.username}
            </strong>{" "}
            (<code className="rounded bg-surface-muted px-1.5 py-0.5 text-xs">USER</code>
            ) đến hàng chờ Kiểm duyệt viên 24/7 sẽ được nối hoàn chỉnh vào{" "}
            <strong className="font-semibold text-ink">ReportModal</strong> ở
            Chặng 5.
          </p>
          <p>
            Trong lúc này, nếu tài khoản này làm phiền bạn, bạn có thể nhấn nút{" "}
            <strong className="font-semibold text-ink">Chặn</strong> ngay trên
            trang hồ sơ để lập tức ẩn toàn bộ bài viết và chặn nhắn tin 2 chiều.
          </p>
        </div>
      </Modal>
    </div>
  );
}

export default function UserProfilePage() {
  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
      <main className="mx-auto w-full max-w-4xl px-4 py-6 sm:px-6 sm:py-8">
        <ProfileContent />
      </main>
    </RoleGuard>
  );
}
