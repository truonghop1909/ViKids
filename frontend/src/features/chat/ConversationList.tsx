"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import Link from "next/link";
import {
  AlertCircle,
  Image as ImageIcon,
  Loader2,
  MessageCirclePlus,
  MessageSquare,
  RefreshCw,
  Search,
  Users,
  UsersRound,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi, friendApi } from "@/lib/endpoints";
import { formatRelativeTime } from "@/lib/formatters";
import type { UserSummaryDto } from "@/lib/types/auth";
import type {
  ConversationResponse,
  FriendshipItemResponse,
} from "@/lib/types/social";

export interface ConversationDisplayInfo {
  title: string;
  subtitle: string | null;
  avatarUrl: string | null;
  isGroup: boolean;
  directPeer: UserSummaryDto | null;
}

/**
 * Chuẩn hóa tên hiển thị, ảnh đại diện và đối phương cho cả hội thoại DIRECT và GROUP
 * để dùng nhất quán giữa ConversationList và ChatWindow.
 */
export function getConversationDisplayInfo(
  conversation: ConversationResponse,
  currentUserId: string | null | undefined
): ConversationDisplayInfo {
  if (conversation.type === "GROUP") {
    return {
      title: conversation.name?.trim() || "Nhóm chat ViKids",
      subtitle: `${conversation.memberCount.toLocaleString("vi-VN")} thành viên`,
      avatarUrl: conversation.avatarUrl,
      isGroup: true,
      directPeer: null,
    };
  }

  const peer =
    conversation.previewParticipants.find((p) => p.id !== currentUserId) ??
    conversation.previewParticipants[0] ??
    null;

  return {
    title: peer?.displayName?.trim() || peer?.username || "Cuộc trò chuyện 1–1",
    subtitle: peer ? `@${peer.username}` : null,
    avatarUrl: peer?.avatarUrl ?? null,
    isGroup: false,
    directPeer: peer,
  };
}

function formatLastMessagePreview(
  conversation: ConversationResponse,
  currentUserId: string | null | undefined
): { prefix: string | null; text: string; isImageOnly: boolean } {
  const preview = conversation.lastMessagePreview;
  if (!preview) {
    return {
      prefix: null,
      text: "Chưa có tin nhắn nào. Hãy gửi lời chào nhé!",
      isImageOnly: false,
    };
  }

  const isMe = Boolean(currentUserId && preview.senderId === currentUserId);
  if (preview.visibilityStatus === "HELD_FOR_REVIEW") {
    return {
      prefix: null,
      text: preview.hasMedia
        ? "Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"
        : "Tin nhắn đang được kiểm duyệt viên ưu tiên kiểm tra",
      isImageOnly: false,
    };
  }
  if (preview.visibilityStatus === "HIDDEN") {
    return {
      prefix: null,
      text: preview.hasMedia
        ? "Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"
        : "Tin nhắn đã bị ẩn do vi phạm tiêu chuẩn an toàn",
      isImageOnly: false,
    };
  }

  const body = preview.body?.trim() ?? "";
  const isImageOnly = preview.hasMedia && body.length === 0;
  const text = isImageOnly
    ? "[Hình ảnh]"
    : body.length > 0
      ? body
      : "[Tin nhắn]";

  let prefix: string | null = null;
  if (isMe) {
    prefix = "Bạn";
  } else if (conversation.type === "GROUP" && preview.sender) {
    prefix = preview.sender.displayName || preview.sender.username;
  }

  return { prefix, text, isImageOnly };
}

export interface ConversationListProps {
  conversations: ConversationResponse[];
  selectedConversationId: string | null;
  loading: boolean;
  error: string | null;
  page: number;
  totalPages: number;
  totalItems: number;
  hasNext: boolean;
  onSelectConversation: (conversation: ConversationResponse) => void;
  onPageChange: (nextPage: number) => void;
  onRetry: () => void;
  onOpenCreateGroup: () => void;
  onConversationCreated: (conversation: ConversationResponse) => void;
}

function ConversationSkeleton({ count = 5 }: { count?: number }) {
  return (
    <div
      role="status"
      aria-label="Đang tải danh sách hội thoại"
      className="space-y-2 p-2"
    >
      {Array.from({ length: count }).map((_, idx) => (
        <div
          key={idx}
          className="flex items-center gap-3 rounded-xl border border-line/60 bg-surface p-3"
        >
          <div className="h-11 w-11 shrink-0 animate-pulse rounded-full bg-surface-muted" />
          <div className="min-w-0 flex-1 space-y-2">
            <div className="flex items-center justify-between gap-2">
              <div className="h-3.5 w-32 animate-pulse rounded bg-surface-muted" />
              <div className="h-3 w-12 animate-pulse rounded bg-surface-muted" />
            </div>
            <div className="h-3 w-44 animate-pulse rounded bg-surface-muted" />
          </div>
        </div>
      ))}
    </div>
  );
}

/**
 * Danh sách hội thoại 1–1 (DIRECT) & Nhóm chat (GROUP) kèm nút tạo nhóm và mở chat mới với bạn bè ACCEPTED (RULE-S07).
 */
export function ConversationList({
  conversations,
  selectedConversationId,
  loading,
  error,
  page,
  totalPages,
  totalItems,
  hasNext,
  onSelectConversation,
  onPageChange,
  onRetry,
  onOpenCreateGroup,
  onConversationCreated,
}: ConversationListProps) {
  const { user } = useAuth();

  // Modal Nhắn tin mới (Stranger DM Protection: chỉ chọn trong danh sách bạn bè ACCEPTED)
  const [newDmOpen, setNewDmOpen] = useState(false);
  const [friends, setFriends] = useState<FriendshipItemResponse[]>([]);
  const [friendsPage, setFriendsPage] = useState(1);
  const [friendsHasNext, setFriendsHasNext] = useState(false);
  const [friendsLoading, setFriendsLoading] = useState(false);
  const [friendsError, setFriendsError] = useState<string | null>(null);
  const [friendFilter, setFriendFilter] = useState("");
  const [startingUserId, setStartingUserId] = useState<string | null>(null);
  const [startDmError, setStartDmError] = useState<string | null>(null);

  const loadAcceptedFriends = useCallback(
    async (nextPage: number, append: boolean) => {
      setFriendsLoading(true);
      setFriendsError(null);
      try {
        const res = await friendApi.listFriendships({
          status: "ACCEPTED",
          page: nextPage,
          size: 50,
        });
        setFriends((prev) => {
          if (!append) return res.items;
          const seen = new Set(prev.map((f) => f.user.id));
          const merged = [...prev];
          for (const item of res.items) {
            if (!seen.has(item.user.id)) {
              merged.push(item);
            }
          }
          return merged;
        });
        setFriendsPage(res.page);
        setFriendsHasNext(res.hasNext);
      } catch (err) {
        setFriendsError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách bạn bè lúc này. Bạn thử lại nhé."
          )
        );
      } finally {
        setFriendsLoading(false);
      }
    },
    []
  );

  useEffect(() => {
    if (!newDmOpen) return;
    setFriendFilter("");
    setStartDmError(null);
    void loadAcceptedFriends(1, false);
  }, [newDmOpen, loadAcceptedFriends]);

  const filteredFriends = useMemo(() => {
    const keyword = friendFilter.trim().toLowerCase();
    if (!keyword) return friends;
    return friends.filter(
      (item) =>
        item.user.displayName.toLowerCase().includes(keyword) ||
        item.user.username.toLowerCase().includes(keyword)
    );
  }, [friends, friendFilter]);

  async function handleStartDirectChat(targetUserId: string) {
    if (startingUserId) return;
    setStartingUserId(targetUserId);
    setStartDmError(null);
    try {
      const conversation = await chatApi.createConversation({
        type: "DIRECT",
        participantId: targetUserId,
      });
      setNewDmOpen(false);
      onConversationCreated(conversation);
    } catch (err) {
      setStartDmError(
        getFriendlyErrorMessage(
          err,
          "Không thể mở cuộc trò chuyện với bạn này lúc này."
        )
      );
    } finally {
      setStartingUserId(null);
    }
  }

  return (
    <aside
      aria-label="Danh sách cuộc trò chuyện"
      className="flex h-full flex-col overflow-hidden rounded-2xl border border-line bg-surface shadow-card"
    >
      {/* Thanh tiêu đề & 2 nút hành động nhanh */}
      <div className="border-b border-line px-4 py-3.5">
        <div className="flex items-center justify-between gap-2">
          <div>
            <h1 className="text-lg font-extrabold text-ink">Tin nhắn</h1>
            <p className="text-xs text-ink-muted">
              Trò chuyện an toàn với bạn bè &amp; nhóm chat
            </p>
          </div>
          <button
            type="button"
            onClick={onRetry}
            disabled={loading}
            aria-label="Làm mới danh sách hội thoại"
            title="Làm mới danh sách hội thoại"
            className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-line bg-surface text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink disabled:opacity-50"
          >
            <RefreshCw
              className={`h-4 w-4 ${loading ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
          </button>
        </div>

        <div className="mt-3 grid grid-cols-2 gap-2">
          <button
            type="button"
            onClick={() => setNewDmOpen(true)}
            className="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-xl bg-brand px-3 py-1.5 text-xs font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
          >
            <MessageCirclePlus className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>Nhắn tin mới</span>
          </button>
          <button
            type="button"
            onClick={onOpenCreateGroup}
            className="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted"
          >
            <UsersRound className="h-4 w-4 shrink-0 text-brand" aria-hidden="true" />
            <span>Tạo nhóm chat</span>
          </button>
        </div>
      </div>

      {/* Nội dung danh sách hội thoại */}
      <div className="flex-1 overflow-y-auto">
        {loading && conversations.length === 0 ? (
          <ConversationSkeleton count={5} />
        ) : error && conversations.length === 0 ? (
          <div
            role="alert"
            className="flex flex-col items-center gap-3 px-4 py-10 text-center"
          >
            <AlertCircle className="h-7 w-7 text-danger" aria-hidden="true" />
            <p className="text-sm font-medium text-rose-900">{error}</p>
            <button
              type="button"
              onClick={onRetry}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand hover:bg-brand-hover"
            >
              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          </div>
        ) : conversations.length === 0 ? (
          <div className="p-4">
            <EmptyState
              title="Chưa có cuộc trò chuyện nào"
              description="Bạn chỉ có thể nhắn tin 1–1 hoặc lập nhóm chat cùng những người bạn đã kết bạn trên ViKids."
              icon={<MessageSquare className="h-6 w-6" />}
              action={
                <button
                  type="button"
                  onClick={() => setNewDmOpen(true)}
                  className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand hover:bg-brand-hover"
                >
                  <MessageCirclePlus className="h-4 w-4" aria-hidden="true" />
                  <span>Bắt đầu trò chuyện</span>
                </button>
              }
              className="border-none px-2 py-8"
            />
          </div>
        ) : (
          <ul className="divide-y divide-line/60 p-2">
            {conversations.map((conv) => {
              const info = getConversationDisplayInfo(conv, user?.id);
              const preview = formatLastMessagePreview(conv, user?.id);
              const isSelected = conv.id === selectedConversationId;
              const hasUnread = conv.unreadCount > 0;
              const timestamp =
                conv.lastMessagePreview?.createdAt ??
                conv.lastMessageAt ??
                conv.createdAt;

              return (
                <li key={conv.id} className="py-1 first:pt-0 last:pb-0">
                  <button
                    type="button"
                    onClick={() => onSelectConversation(conv)}
                    aria-current={isSelected ? "true" : undefined}
                    className={[
                      "flex w-full items-start gap-3 rounded-xl px-3 py-2.5 text-left transition-colors",
                      isSelected
                        ? "bg-brand-soft/90 ring-1 ring-inset ring-blue-200"
                        : hasUnread
                          ? "bg-surface-muted/60 hover:bg-surface-muted"
                          : "hover:bg-surface-muted/70",
                    ].join(" ")}
                  >
                    <PresetAvatar
                      presetUrl={info.avatarUrl}
                      displayName={info.title}
                      username={info.directPeer?.username}
                      size="md"
                      shape={info.isGroup ? "rounded" : "circle"}
                      isGroupFallback={info.isGroup}
                      className="mt-0.5"
                    />

                    <div className="min-w-0 flex-1">
                      <div className="flex items-center justify-between gap-2">
                        <div className="flex min-w-0 items-center gap-1.5">
                          <span
                            className={`truncate text-sm ${
                              hasUnread || isSelected
                                ? "font-extrabold text-ink"
                                : "font-bold text-ink"
                            }`}
                          >
                            {info.title}
                          </span>
                          {info.isGroup && (
                            <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-surface-muted px-1.5 py-0.5 text-[11px] font-semibold text-ink-muted">
                              <Users className="h-3 w-3" aria-hidden="true" />
                              <span>{conv.memberCount}</span>
                            </span>
                          )}
                        </div>
                        <time
                          dateTime={timestamp}
                          className="shrink-0 text-[11px] font-medium text-ink-muted"
                        >
                          {formatRelativeTime(timestamp)}
                        </time>
                      </div>

                      <div className="mt-1 flex items-center justify-between gap-2">
                        <p
                          className={[
                            "flex min-w-0 items-center gap-1 truncate text-xs",
                            hasUnread
                              ? "font-semibold text-ink"
                              : "text-ink-muted",
                          ].join(" ")}
                        >
                          {preview.prefix && (
                            <span className="shrink-0 font-semibold">
                              {preview.prefix}:
                            </span>
                          )}
                          {preview.isImageOnly && (
                            <ImageIcon
                              className="h-3.5 w-3.5 shrink-0 text-brand"
                              aria-hidden="true"
                            />
                          )}
                          <span className="truncate">{preview.text}</span>
                        </p>

                        {hasUnread && (
                          <span
                            aria-label={`${conv.unreadCount} tin nhắn chưa đọc`}
                            className="inline-flex min-w-5 shrink-0 items-center justify-center rounded-full bg-danger px-1.5 py-0.5 text-[11px] font-bold leading-none text-white"
                          >
                            {conv.unreadCount > 99 ? "99+" : conv.unreadCount}
                          </span>
                        )}
                      </div>
                    </div>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>

      {/* Phân trang danh sách hội thoại */}
      {totalPages > 1 && (
        <div className="border-t border-line p-2.5">
          <Pagination
            page={page}
            totalPages={totalPages}
            totalItems={totalItems}
            hasNext={hasNext}
            onPageChange={onPageChange}
            disabled={loading}
            className="border-none px-1 py-1"
          />
        </div>
      )}

      {/* Modal chọn bạn bè ACCEPTED để mở chat 1–1 (Stranger DM Protection — RULE-S07) */}
      <Modal
        open={newDmOpen}
        onClose={() => {
          if (!startingUserId) setNewDmOpen(false);
        }}
        title="Nhắn tin mới với bạn bè"
        description="Để bảo vệ an toàn trên ViKids, bạn chỉ có thể mở trò chuyện 1–1 với những người đã kết bạn."
      >
        <div className="space-y-3.5">
          <div className="relative">
            <Search
              className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <input
              type="search"
              value={friendFilter}
              onChange={(e) => setFriendFilter(e.target.value)}
              placeholder="Lọc nhanh bạn bè theo tên hoặc @username..."
              aria-label="Lọc danh sách bạn bè"
              className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-9 pr-9 text-sm text-ink focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
            {friendFilter.length > 0 && (
              <button
                type="button"
                onClick={() => setFriendFilter("")}
                aria-label="Xóa từ khóa lọc"
                className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </div>

          {startDmError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800"
            >
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{startDmError}</span>
            </div>
          )}

          {friendsLoading && friends.length === 0 ? (
            <div className="space-y-2" role="status" aria-label="Đang tải bạn bè">
              {[0, 1, 2].map((i) => (
                <div
                  key={i}
                  className="flex items-center gap-3 rounded-xl border border-line p-3"
                >
                  <div className="h-10 w-10 animate-pulse rounded-full bg-surface-muted" />
                  <div className="space-y-1.5">
                    <div className="h-3.5 w-32 animate-pulse rounded bg-surface-muted" />
                    <div className="h-3 w-20 animate-pulse rounded bg-surface-muted" />
                  </div>
                </div>
              ))}
            </div>
          ) : friendsError ? (
            <div
              role="alert"
              className="rounded-xl border border-rose-200 bg-rose-50 p-4 text-center text-sm text-rose-800"
            >
              <p>{friendsError}</p>
              <button
                type="button"
                onClick={() => void loadAcceptedFriends(1, false)}
                className="mt-2 inline-flex min-h-9 items-center gap-1 rounded-xl bg-brand px-3 py-1 text-xs font-semibold text-on-brand"
              >
                Thử lại
              </button>
            </div>
          ) : friends.length === 0 ? (
            <EmptyState
              title="Bạn chưa có bạn bè nào"
              description="Hãy kết bạn trước tại trang Bạn bè để bắt đầu nhắn tin an toàn nhé."
              icon={<Users className="h-6 w-6" />}
              action={
                <Link
                  href="/friends"
                  onClick={() => setNewDmOpen(false)}
                  className="inline-flex min-h-9 items-center justify-center rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand hover:bg-brand-hover"
                >
                  Đi tới trang Bạn bè
                </Link>
              }
              className="py-6"
            />
          ) : filteredFriends.length === 0 ? (
            <p className="py-6 text-center text-sm text-ink-muted">
              Không tìm thấy bạn bè nào khớp với &ldquo;{friendFilter}&rdquo;.
            </p>
          ) : (
            <div className="space-y-2">
              <ul className="space-y-2">
                {filteredFriends.map((item) => {
                  const isStarting = startingUserId === item.user.id;
                  return (
                    <li key={item.user.id}>
                      <button
                        type="button"
                        onClick={() => void handleStartDirectChat(item.user.id)}
                        disabled={startingUserId !== null}
                        className="flex w-full items-center justify-between gap-3 rounded-xl border border-line bg-surface p-2.5 text-left transition-colors hover:border-brand/50 hover:bg-brand-soft/40 disabled:opacity-60"
                      >
                        <div className="flex min-w-0 items-center gap-3">
                          <PresetAvatar
                            presetUrl={item.user.avatarUrl}
                            displayName={item.user.displayName}
                            username={item.user.username}
                            size="sm"
                          />
                          <div className="min-w-0">
                            <p className="truncate text-sm font-bold text-ink">
                              {item.user.displayName}
                            </p>
                            <p className="truncate text-xs text-ink-muted">
                              @{item.user.username}
                            </p>
                          </div>
                        </div>
                        <span className="inline-flex shrink-0 items-center gap-1 rounded-lg bg-brand-soft px-2.5 py-1 text-xs font-semibold text-blue-900">
                          {isStarting && (
                            <Loader2
                              className="h-3.5 w-3.5 animate-spin"
                              aria-hidden="true"
                            />
                          )}
                          <span>{isStarting ? "Đang mở..." : "Nhắn tin"}</span>
                        </span>
                      </button>
                    </li>
                  );
                })}
              </ul>

              {friendsHasNext && (
                <div className="pt-1 text-center">
                  <button
                    type="button"
                    onClick={() =>
                      void loadAcceptedFriends(friendsPage + 1, true)
                    }
                    disabled={friendsLoading}
                    className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-1.5 text-xs font-semibold text-ink hover:bg-surface-muted disabled:opacity-50"
                  >
                    {friendsLoading && (
                      <Loader2
                        className="h-3.5 w-3.5 animate-spin"
                        aria-hidden="true"
                      />
                    )}
                    <span>Tải thêm bạn bè</span>
                  </button>
                </div>
              )}
            </div>
          )}
        </div>
      </Modal>
    </aside>
  );
}
