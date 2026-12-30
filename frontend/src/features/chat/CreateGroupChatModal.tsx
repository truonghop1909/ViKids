"use client";

import {
  useCallback,
  useEffect,
  useId,
  useMemo,
  useState,
  type FormEvent,
} from "react";
import {
  AlertCircle,
  Check,
  Loader2,
  Search,
  UsersRound,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { getPresetLabel, PresetAvatar } from "@/components/ui/PresetVisual";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi, friendApi, userApi } from "@/lib/endpoints";
import { FALLBACK_PRESETS } from "@/lib/presets";
import type { PresetsResponse } from "@/lib/types/auth";
import type {
  ConversationResponse,
  FriendshipItemResponse,
} from "@/lib/types/social";

export interface CreateGroupChatModalProps {
  open: boolean;
  onClose: () => void;
  onCreated: (conversation: ConversationResponse) => void;
}

const MAX_GROUP_NAME_LENGTH = 120;
const MAX_INVITE_PER_REQUEST = 50;

/**
 * Hộp thoại tạo Nhóm chat mới (POST /api/v1/conversations, type = "GROUP").
 * Chỉ cho mời bạn bè đã kết bạn ACCEPTED (tối đa 50 bạn/lượt — RULE-S06, RULE-S07) và chọn avatar từ whitelist preset.
 */
export function CreateGroupChatModal({
  open,
  onClose,
  onCreated,
}: CreateGroupChatModalProps) {
  const nameInputId = useId();
  const formId = useId();

  const [presets, setPresets] = useState<PresetsResponse>(FALLBACK_PRESETS);
  const [groupName, setGroupName] = useState("");
  const [avatarUrl, setAvatarUrl] = useState<string | null>(null);
  const [selectedIds, setSelectedIds] = useState<string[]>([]);

  const [friends, setFriends] = useState<FriendshipItemResponse[]>([]);
  const [friendsPage, setFriendsPage] = useState(1);
  const [friendsHasNext, setFriendsHasNext] = useState(false);
  const [friendsLoading, setFriendsLoading] = useState(false);
  const [friendsError, setFriendsError] = useState<string | null>(null);
  const [friendFilter, setFriendFilter] = useState("");

  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  const loadFriends = useCallback(async (pageNum: number, append: boolean) => {
    setFriendsLoading(true);
    setFriendsError(null);
    try {
      const res = await friendApi.listFriendships({
        status: "ACCEPTED",
        page: pageNum,
        size: 50,
      });
      setFriends((prev) => {
        if (!append) return res.items;
        const seen = new Set(prev.map((item) => item.user.id));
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
          "Không thể tải danh sách bạn bè lúc này."
        )
      );
    } finally {
      setFriendsLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!open) return;
    setGroupName("");
    setAvatarUrl(null);
    setSelectedIds([]);
    setFriendFilter("");
    setErrorMessage(null);
    void loadFriends(1, false);

    let cancelled = false;
    (async () => {
      try {
        const res = await userApi.getPresets();
        if (!cancelled) {
          setPresets(res);
        }
      } catch {
        // Fallback an toàn với FALLBACK_PRESETS
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [open, loadFriends]);

  const filteredFriends = useMemo(() => {
    const keyword = friendFilter.trim().toLowerCase();
    if (!keyword) return friends;
    return friends.filter(
      (item) =>
        item.user.displayName.toLowerCase().includes(keyword) ||
        item.user.username.toLowerCase().includes(keyword)
    );
  }, [friends, friendFilter]);

  function toggleFriend(userId: string) {
    setErrorMessage(null);
    setSelectedIds((prev) => {
      if (prev.includes(userId)) {
        return prev.filter((id) => id !== userId);
      }
      if (prev.length >= MAX_INVITE_PER_REQUEST) {
        return prev;
      }
      return [...prev, userId];
    });
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;

    const trimmedName = groupName.trim();
    if (!trimmedName) {
      setErrorMessage("Vui lòng nhập tên nhóm chat nhé.");
      return;
    }
    if (trimmedName.length > MAX_GROUP_NAME_LENGTH) {
      setErrorMessage(
        `Tên nhóm chat không được vượt quá ${MAX_GROUP_NAME_LENGTH} ký tự.`
      );
      return;
    }
    if (selectedIds.length > MAX_INVITE_PER_REQUEST) {
      setErrorMessage(
        `Mỗi lượt tạo nhóm chỉ được mời tối đa ${MAX_INVITE_PER_REQUEST} bạn bè.`
      );
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);
    try {
      const created = await chatApi.createConversation({
        type: "GROUP",
        name: trimmedName,
        avatarUrl,
        participantIds: selectedIds,
      });
      onCreated(created);
      onClose();
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể tạo nhóm chat lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  const trimmedLength = groupName.trim().length;
  const isOverNameLimit = trimmedLength > MAX_GROUP_NAME_LENGTH;

  return (
    <Modal
      open={open}
      onClose={() => {
        if (!submitting) onClose();
      }}
      title="Tạo nhóm chat mới"
      description="Lập nhóm trò chuyện học tập, câu lạc bộ cùng các bạn đã kết bạn trên ViKids."
      maxWidthClassName="max-w-2xl"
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
            type="submit"
            form={formId}
            disabled={submitting || isOverNameLimit || trimmedLength === 0}
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
          >
            {submitting ? (
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
            ) : (
              <UsersRound className="h-4 w-4" aria-hidden="true" />
            )}
            <span>{submitting ? "Đang tạo nhóm..." : "Tạo nhóm chat"}</span>
          </button>
        </>
      }
    >
      <form id={formId} onSubmit={handleSubmit} className="space-y-5">
        {errorMessage && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-800"
          >
            <AlertCircle
              className="mt-0.5 h-4 w-4 shrink-0"
              aria-hidden="true"
            />
            <span>{errorMessage}</span>
          </div>
        )}

        {/* Tên nhóm chat */}
        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <label
              htmlFor={nameInputId}
              className="text-sm font-bold text-ink"
            >
              Tên nhóm chat <span className="text-danger">*</span>
            </label>
            <span
              className={`text-xs font-semibold tabular-nums ${
                isOverNameLimit ? "text-danger" : "text-ink-muted"
              }`}
            >
              {trimmedLength}/{MAX_GROUP_NAME_LENGTH}
            </span>
          </div>
          <input
            id={nameInputId}
            type="text"
            value={groupName}
            onChange={(e) => {
              setGroupName(e.target.value);
              setErrorMessage(null);
            }}
            maxLength={140}
            disabled={submitting}
            required
            placeholder="Ví dụ: Nhóm ôn Toán lớp 5A, CLB Đọc truyện..."
            className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
          />
        </div>

        {/* Bộ chọn ảnh đại diện nhóm preset an toàn */}
        <fieldset className="space-y-2.5">
          <legend className="text-sm font-bold text-ink">
            Biểu tượng nhóm (Preset an toàn)
          </legend>
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
            <button
              type="button"
              onClick={() => setAvatarUrl(null)}
              disabled={submitting}
              aria-pressed={avatarUrl === null}
              className={[
                "flex flex-col items-center gap-1.5 rounded-xl border p-2.5 text-center transition-all",
                avatarUrl === null
                  ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                  : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
              ].join(" ")}
            >
              <PresetAvatar
                presetUrl={null}
                displayName={groupName || "Nhóm chat"}
                size="md"
                shape="rounded"
                isGroupFallback
              />
              <span className="text-xs font-semibold text-ink">Mặc định</span>
            </button>

            {presets.groupAvatars.map((url) => {
              const selected = avatarUrl === url;
              return (
                <button
                  key={url}
                  type="button"
                  onClick={() => setAvatarUrl(url)}
                  disabled={submitting}
                  aria-pressed={selected}
                  className={[
                    "relative flex flex-col items-center gap-1.5 rounded-xl border p-2.5 text-center transition-all",
                    selected
                      ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                      : "border-line bg-surface hover:border-line-strong hover:bg-surface-muted/50",
                  ].join(" ")}
                >
                  {selected && (
                    <span
                      aria-hidden="true"
                      className="absolute right-1.5 top-1.5 flex h-5 w-5 items-center justify-center rounded-full bg-brand text-white"
                    >
                      <Check className="h-3 w-3" />
                    </span>
                  )}
                  <PresetAvatar
                    presetUrl={url}
                    displayName={groupName || "Nhóm chat"}
                    size="md"
                    shape="rounded"
                    isGroupFallback
                  />
                  <span className="line-clamp-1 text-xs font-semibold text-ink">
                    {getPresetLabel(url)}
                  </span>
                </button>
              );
            })}
          </div>
        </fieldset>

        {/* Chọn bạn bè ACCEPTED để mời vào nhóm */}
        <div className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="text-sm font-bold text-ink">
              Mời bạn bè vào nhóm (tùy chọn)
            </span>
            <span className="rounded-full bg-brand-soft px-2.5 py-0.5 text-xs font-bold text-blue-900">
              Đã chọn {selectedIds.length}/{MAX_INVITE_PER_REQUEST}
            </span>
          </div>

          <div className="relative">
            <Search
              className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <input
              type="search"
              value={friendFilter}
              onChange={(e) => setFriendFilter(e.target.value)}
              disabled={submitting}
              placeholder="Tìm nhanh trong danh sách bạn bè..."
              aria-label="Lọc bạn bè để mời vào nhóm chat"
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

          {friendsLoading && friends.length === 0 ? (
            <div className="space-y-2" role="status" aria-label="Đang tải bạn bè">
              {[0, 1, 2].map((i) => (
                <div
                  key={i}
                  className="h-12 animate-pulse rounded-xl bg-surface-muted/80"
                />
              ))}
            </div>
          ) : friendsError ? (
            <p className="text-xs font-medium text-danger">{friendsError}</p>
          ) : friends.length === 0 ? (
            <EmptyState
              title="Bạn chưa có bạn bè nào để mời"
              description="Bạn vẫn có thể tạo nhóm trước và mời thêm bạn bè sau khi kết bạn."
              className="py-5"
            />
          ) : filteredFriends.length === 0 ? (
            <p className="py-4 text-center text-xs text-ink-muted">
              Không có bạn bè nào khớp với &ldquo;{friendFilter}&rdquo;.
            </p>
          ) : (
            <div className="max-h-56 space-y-1.5 overflow-y-auto rounded-xl border border-line bg-surface-muted/25 p-2">
              {filteredFriends.map((item) => {
                const isSelected = selectedIds.includes(item.user.id);
                const disabledByCap =
                  !isSelected && selectedIds.length >= MAX_INVITE_PER_REQUEST;
                return (
                  <label
                    key={item.user.id}
                    className={[
                      "flex cursor-pointer items-center justify-between gap-3 rounded-xl border px-3 py-2 transition-colors",
                      isSelected
                        ? "border-brand bg-brand-soft/60"
                        : "border-transparent bg-surface hover:border-line",
                      disabledByCap ? "cursor-not-allowed opacity-50" : "",
                    ].join(" ")}
                  >
                    <div className="flex min-w-0 items-center gap-2.5">
                      <input
                        type="checkbox"
                        checked={isSelected}
                        disabled={submitting || disabledByCap}
                        onChange={() => toggleFriend(item.user.id)}
                        className="h-4 w-4 rounded border-line-strong text-brand focus:ring-brand"
                      />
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
                  </label>
                );
              })}

              {friendsHasNext && (
                <div className="pt-1 text-center">
                  <button
                    type="button"
                    onClick={() => void loadFriends(friendsPage + 1, true)}
                    disabled={friendsLoading}
                    className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-line-strong bg-surface px-3 py-1 text-xs font-semibold text-ink hover:bg-surface-muted disabled:opacity-50"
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
      </form>
    </Modal>
  );
}
