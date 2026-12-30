"use client";

import {
  useCallback,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  type FormEvent,
} from "react";
import Link from "next/link";
import {
  AlertCircle,
  Check,
  CheckCircle2,
  Crown,
  Info,
  Loader2,
  LogOut,
  Search,
  UserMinus,
  UserPlus,
  Users,
  X,
} from "lucide-react";
import { EmptyState } from "@/components/ui/EmptyState";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { getPresetLabel, PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { useDebounce } from "@/hooks/useDebounce";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi, friendApi, userApi } from "@/lib/endpoints";
import { formatRelativeTime } from "@/lib/formatters";
import { FALLBACK_PRESETS } from "@/lib/presets";
import type { PageResponse, PresetsResponse } from "@/lib/types/auth";
import type {
  ConversationMemberResponse,
  ConversationResponse,
  FriendshipItemResponse,
  UpdateConversationRequest,
} from "@/lib/types/social";

export interface GroupChatSettingsModalProps {
  open: boolean;
  onClose: () => void;
  conversation: ConversationResponse;
  onConversationUpdated: (updated: ConversationResponse) => void;
  onLeftGroup: (conversationId: string) => void;
}

type SettingsTab = "info" | "members" | "invite";

const MAX_GROUP_NAME_LENGTH = 120;
const MAX_INVITE_PER_REQUEST = 50;
const MEMBERS_PAGE_SIZE = 20;

/**
 * Hộp thoại cài đặt & quản trị Nhóm chat (GROUP):
 * - Đổi tên/avatar preset (chỉ OWNER — CHAT_GROUP_INFO:UPDATE)
 * - Xem & tìm kiếm thành viên phân trang (?q= Debounce 350ms) + gỡ thành viên cho OWNER (CHAT_GROUP_MEMBER:REMOVE)
 * - Mời thêm bạn bè ACCEPTED (tối đa 50/lượt — CHAT_GROUP_MEMBER:INVITE)
 * - Tự rời nhóm (chuyển quyền OWNER tự động nếu là chủ nhóm)
 */
export function GroupChatSettingsModal({
  open,
  onClose,
  conversation,
  onConversationUpdated,
  onLeftGroup,
}: GroupChatSettingsModalProps) {
  const { user } = useAuth();
  const groupNameId = useId();

  const isOwner = conversation.myRole === "OWNER";
  const [activeTab, setActiveTab] = useState<SettingsTab>("info");
  const [presets, setPresets] = useState<PresetsResponse>(FALLBACK_PRESETS);

  // Tab Thông tin nhóm
  const [groupName, setGroupName] = useState(conversation.name ?? "");
  const [avatarUrl, setAvatarUrl] = useState<string | null>(
    conversation.avatarUrl
  );
  const [savingInfo, setSavingInfo] = useState(false);
  const [infoError, setInfoError] = useState<string | null>(null);
  const [infoSuccess, setInfoSuccess] = useState<string | null>(null);

  // Xác nhận Rời nhóm
  const [confirmLeaveOpen, setConfirmLeaveOpen] = useState(false);
  const [leavingGroup, setLeavingGroup] = useState(false);
  const [leaveError, setLeaveError] = useState<string | null>(null);

  // Tab Thành viên (?q= Debounce 350ms + Pagination)
  const [memberSearch, setMemberSearch] = useState("");
  const trimmedMemberSearch = memberSearch.trim();
  const debouncedMemberQuery = useDebounce(trimmedMemberSearch, 350);
  const [membersPage, setMembersPage] = useState(1);
  const [membersData, setMembersData] =
    useState<PageResponse<ConversationMemberResponse> | null>(null);
  const [membersLoading, setMembersLoading] = useState(false);
  const [membersError, setMembersError] = useState<string | null>(null);
  const [knownMemberIds, setKnownMemberIds] = useState<Set<string>>(new Set());

  const conversationRef = useRef<ConversationResponse>(conversation);
  conversationRef.current = conversation;
  const membersRequestSeqRef = useRef(0);
  const inviteMembersLoadedForConvRef = useRef<string | null>(null);
  const lastFetchedMemberQueryRef = useRef(debouncedMemberQuery);
  const latestTrimmedMemberSearchRef = useRef(trimmedMemberSearch);
  latestTrimmedMemberSearchRef.current = trimmedMemberSearch;

  // Gỡ thành viên (OWNER)
  const [memberToRemove, setMemberToRemove] =
    useState<ConversationMemberResponse | null>(null);
  const [removingMember, setRemovingMember] = useState(false);
  const [removeError, setRemoveError] = useState<string | null>(null);

  // Tab Mời thêm bạn bè
  const [friends, setFriends] = useState<FriendshipItemResponse[]>([]);
  const [friendsPage, setFriendsPage] = useState(1);
  const [friendsHasNext, setFriendsHasNext] = useState(false);
  const [friendsLoading, setFriendsLoading] = useState(false);
  const [friendsError, setFriendsError] = useState<string | null>(null);
  const [inviteFilter, setInviteFilter] = useState("");
  const [selectedInviteIds, setSelectedInviteIds] = useState<string[]>([]);
  const [inviting, setInviting] = useState(false);
  const [inviteFeedback, setInviteFeedback] = useState<{
    type: "success" | "error";
    message: string;
  } | null>(null);

  // Chỉ reset toàn bộ trạng thái khi modal mở hoặc đổi sang hội thoại khác (không phụ thuộc tham chiếu toàn bộ object conversation)
  useEffect(() => {
    if (!open) {
      inviteMembersLoadedForConvRef.current = null;
      return;
    }

    const currentConv = conversationRef.current;
    membersRequestSeqRef.current += 1;
    inviteMembersLoadedForConvRef.current = null;
    lastFetchedMemberQueryRef.current = "";

    setActiveTab("info");
    setGroupName(currentConv.name ?? "");
    setAvatarUrl(currentConv.avatarUrl);
    setInfoError(null);
    setInfoSuccess(null);
    setConfirmLeaveOpen(false);
    setLeaveError(null);
    setMemberSearch("");
    setMembersPage(1);
    setMembersData(null);
    setMembersError(null);
    setMemberToRemove(null);
    setRemoveError(null);
    setInviteFilter("");
    setSelectedInviteIds([]);
    setInviteFeedback(null);

    const seedMemberIds = new Set<string>(
      currentConv.previewParticipants.map((p) => p.id)
    );
    if (user?.id) {
      seedMemberIds.add(user.id);
    }
    setKnownMemberIds(seedMemberIds);

    let cancelled = false;
    (async () => {
      try {
        const res = await userApi.getPresets();
        if (!cancelled) setPresets(res);
      } catch {
        // Fallback giữ FALLBACK_PRESETS
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [open, conversation.id, user?.id]);

  const loadMembers = useCallback(
    async (query: string, pageNum: number) => {
      const currentSeq = ++membersRequestSeqRef.current;
      setMembersLoading(true);
      setMembersError(null);
      try {
        const res = await chatApi.listMembers(conversation.id, {
          q: query || undefined,
          page: pageNum,
          size: MEMBERS_PAGE_SIZE,
        });
        if (currentSeq !== membersRequestSeqRef.current) {
          return;
        }
        setMembersData(res);
        if (!query && pageNum === 1) {
          inviteMembersLoadedForConvRef.current = conversation.id;
        }
        setKnownMemberIds((prev) => {
          const next = new Set(prev);
          for (const member of res.items) {
            next.add(member.user.id);
          }
          return next;
        });
      } catch (err) {
        if (currentSeq !== membersRequestSeqRef.current) {
          return;
        }
        setMembersError(
          getFriendlyErrorMessage(
            err,
            "Không thể tải danh sách thành viên nhóm lúc này."
          )
        );
      } finally {
        if (currentSeq === membersRequestSeqRef.current) {
          setMembersLoading(false);
        }
      }
    },
    [conversation.id]
  );

  // Tải danh sách thành viên cho tab Thành viên (gộp reset trang 1 vào đầu effect để tránh gọi thừa với trang cũ)
  useEffect(() => {
    if (!open || activeTab !== "members") return;

    if (
      latestTrimmedMemberSearchRef.current === "" &&
      debouncedMemberQuery !== ""
    ) {
      return;
    }

    if (lastFetchedMemberQueryRef.current !== debouncedMemberQuery) {
      if (membersPage !== 1) {
        setMembersPage(1);
        return;
      }
      lastFetchedMemberQueryRef.current = debouncedMemberQuery;
    }

    void loadMembers(debouncedMemberQuery, membersPage);
  }, [open, activeTab, debouncedMemberQuery, membersPage, loadMembers]);

  // Nạp danh sách thành viên đúng 1 lần theo conversation.id khi mở tab Mời bạn bè để lọc người đã trong nhóm
  useEffect(() => {
    if (!open || activeTab !== "invite") return;
    if (inviteMembersLoadedForConvRef.current === conversation.id) return;
    inviteMembersLoadedForConvRef.current = conversation.id;
    void loadMembers("", 1);
  }, [open, activeTab, conversation.id, loadMembers]);

  const loadAcceptedFriends = useCallback(
    async (pageNum: number, append: boolean) => {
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
    },
    []
  );

  useEffect(() => {
    if (!open || activeTab !== "invite") return;
    void loadAcceptedFriends(1, false);
  }, [open, activeTab, loadAcceptedFriends]);

  async function handleSaveInfo(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!isOwner || savingInfo) return;

    const trimmedName = groupName.trim();
    if (!trimmedName) {
      setInfoError("Tên nhóm chat không được để trống.");
      return;
    }
    if (trimmedName.length > MAX_GROUP_NAME_LENGTH) {
      setInfoError(
        `Tên nhóm chat không được vượt quá ${MAX_GROUP_NAME_LENGTH} ký tự.`
      );
      return;
    }

    const payload: UpdateConversationRequest = {};
    if (trimmedName !== (conversation.name ?? "").trim()) {
      payload.name = trimmedName;
    }
    if (avatarUrl !== conversation.avatarUrl) {
      payload.avatarUrl = avatarUrl;
    }

    if (Object.keys(payload).length === 0) {
      setInfoSuccess("Thông tin nhóm chưa có thay đổi mới.");
      return;
    }

    setSavingInfo(true);
    setInfoError(null);
    setInfoSuccess(null);
    try {
      const updated = await chatApi.updateGroupConversation(
        conversation.id,
        payload
      );
      setGroupName(updated.name ?? trimmedName);
      setAvatarUrl(updated.avatarUrl);
      onConversationUpdated(updated);
      setInfoSuccess("Đã cập nhật thông tin nhóm chat thành công.");
    } catch (err) {
      setInfoError(
        getFriendlyErrorMessage(
          err,
          "Không thể cập nhật thông tin nhóm lúc này."
        )
      );
    } finally {
      setSavingInfo(false);
    }
  }

  async function handleConfirmRemoveMember() {
    if (!memberToRemove || removingMember) return;
    setRemovingMember(true);
    setRemoveError(null);
    try {
      await chatApi.leaveOrRemoveGroupMember(
        conversation.id,
        memberToRemove.user.id
      );
      const removedUserId = memberToRemove.user.id;
      setMemberToRemove(null);
      setKnownMemberIds((prev) => {
        const next = new Set(prev);
        next.delete(removedUserId);
        return next;
      });
      onConversationUpdated({
        ...conversation,
        memberCount: Math.max(1, conversation.memberCount - 1),
        previewParticipants: conversation.previewParticipants.filter(
          (p) => p.id !== removedUserId
        ),
      });
      const remainingOnPage =
        (membersData?.items ?? []).filter((m) => m.user.id !== removedUserId)
          .length;
      if (remainingOnPage === 0 && membersPage > 1) {
        setMembersPage((prev) => Math.max(1, prev - 1));
      } else {
        void loadMembers(debouncedMemberQuery, membersPage);
      }
    } catch (err) {
      setRemoveError(
        getFriendlyErrorMessage(
          err,
          "Không thể gỡ thành viên này lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setRemovingMember(false);
    }
  }

  async function handleConfirmLeaveGroup() {
    if (!user?.id || leavingGroup) return;
    setLeavingGroup(true);
    setLeaveError(null);
    try {
      await chatApi.leaveOrRemoveGroupMember(conversation.id, user.id);
      setConfirmLeaveOpen(false);
      onLeftGroup(conversation.id);
      onClose();
    } catch (err) {
      setLeaveError(
        getFriendlyErrorMessage(
          err,
          "Không thể rời nhóm lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      setLeavingGroup(false);
    }
  }

  const filteredInviteCandidates = useMemo(() => {
    const keyword = inviteFilter.trim().toLowerCase();
    return friends.filter((item) => {
      if (knownMemberIds.has(item.user.id)) return false;
      if (!keyword) return true;
      return (
        item.user.displayName.toLowerCase().includes(keyword) ||
        item.user.username.toLowerCase().includes(keyword)
      );
    });
  }, [friends, knownMemberIds, inviteFilter]);

  function toggleInviteSelection(userId: string) {
    setInviteFeedback(null);
    setSelectedInviteIds((prev) => {
      if (prev.includes(userId)) {
        return prev.filter((id) => id !== userId);
      }
      if (prev.length >= MAX_INVITE_PER_REQUEST) {
        return prev;
      }
      return [...prev, userId];
    });
  }

  async function handleSubmitInvite() {
    if (selectedInviteIds.length === 0 || inviting) return;
    setInviting(true);
    setInviteFeedback(null);
    try {
      const updated = await chatApi.inviteGroupMembers(conversation.id, {
        participantIds: selectedInviteIds,
      });
      const addedCount = selectedInviteIds.length;
      setKnownMemberIds((prev) => {
        const next = new Set(prev);
        for (const id of selectedInviteIds) {
          next.add(id);
        }
        return next;
      });
      setSelectedInviteIds([]);
      onConversationUpdated(updated);
      setInviteFeedback({
        type: "success",
        message: `Đã mời thành công ${addedCount} bạn bè vào nhóm chat!`,
      });
      void loadMembers(debouncedMemberQuery, 1);
    } catch (err) {
      setInviteFeedback({
        type: "error",
        message: getFriendlyErrorMessage(
          err,
          "Không thể mời thêm bạn bè lúc này. Bạn thử lại nhé."
        ),
      });
    } finally {
      setInviting(false);
    }
  }

  const isBusy = savingInfo || removingMember || leavingGroup || inviting;

  return (
    <Modal
      open={open}
      onClose={() => {
        if (!isBusy) onClose();
      }}
      title={conversation.name || "Cài đặt nhóm chat"}
      description={`${conversation.memberCount.toLocaleString("vi-VN")} thành viên • Vai trò của bạn: ${
        isOwner ? "Chủ nhóm" : "Thành viên"
      }`}
      maxWidthClassName="max-w-2xl"
    >
      <div className="space-y-4">
        {/* Thanh chuyển Tab */}
        <div
          role="tablist"
          aria-label="Mục cài đặt nhóm chat"
          className="grid grid-cols-3 gap-1.5 rounded-xl border border-line bg-surface-muted/50 p-1"
        >
          {(
            [
              { id: "info", label: "Thông tin", icon: Info },
              {
                id: "members",
                label: `Thành viên (${conversation.memberCount})`,
                icon: Users,
              },
              { id: "invite", label: "Mời bạn bè", icon: UserPlus },
            ] as const
          ).map((tab) => {
            const Icon = tab.icon;
            const active = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => setActiveTab(tab.id)}
                className={[
                  "inline-flex min-h-9 items-center justify-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-bold transition-colors sm:text-sm",
                  active
                    ? "bg-surface text-brand shadow-xs ring-1 ring-inset ring-line"
                    : "text-ink-muted hover:text-ink",
                ].join(" ")}
              >
                <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span className="truncate">{tab.label}</span>
              </button>
            );
          })}
        </div>

        {/* TAB 1: Thông tin nhóm & Rời nhóm */}
        {activeTab === "info" && (
          <div className="space-y-5">
            {isOwner ? (
              <form onSubmit={handleSaveInfo} className="space-y-4">
                {infoError && (
                  <div
                    role="alert"
                    className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-800"
                  >
                    <AlertCircle
                      className="mt-0.5 h-4 w-4 shrink-0"
                      aria-hidden="true"
                    />
                    <span>{infoError}</span>
                  </div>
                )}
                {infoSuccess && (
                  <div
                    role="status"
                    className="flex items-start gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2.5 text-sm font-medium text-emerald-900"
                  >
                    <CheckCircle2
                      className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700"
                      aria-hidden="true"
                    />
                    <span>{infoSuccess}</span>
                  </div>
                )}

                <div>
                  <div className="mb-1.5 flex items-center justify-between gap-2">
                    <label
                      htmlFor={groupNameId}
                      className="text-sm font-bold text-ink"
                    >
                      Tên nhóm chat
                    </label>
                    <span className="text-xs font-semibold tabular-nums text-ink-muted">
                      {groupName.trim().length}/{MAX_GROUP_NAME_LENGTH}
                    </span>
                  </div>
                  <input
                    id={groupNameId}
                    type="text"
                    value={groupName}
                    onChange={(e) => {
                      setGroupName(e.target.value);
                      setInfoError(null);
                      setInfoSuccess(null);
                    }}
                    disabled={savingInfo}
                    maxLength={140}
                    required
                    className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
                  />
                </div>

                <fieldset className="space-y-2">
                  <legend className="text-sm font-bold text-ink">
                    Biểu tượng nhóm (Preset an toàn)
                  </legend>
                  <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                    <button
                      type="button"
                      onClick={() => {
                        setAvatarUrl(null);
                        setInfoSuccess(null);
                      }}
                      disabled={savingInfo}
                      aria-pressed={avatarUrl === null}
                      className={[
                        "flex flex-col items-center gap-1.5 rounded-xl border p-2 text-center transition-all",
                        avatarUrl === null
                          ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                          : "border-line bg-surface hover:border-line-strong",
                      ].join(" ")}
                    >
                      <PresetAvatar
                        presetUrl={null}
                        displayName={groupName || "Nhóm chat"}
                        size="sm"
                        shape="rounded"
                        isGroupFallback
                      />
                      <span className="text-xs font-semibold text-ink">
                        Mặc định
                      </span>
                    </button>

                    {presets.groupAvatars.map((url) => {
                      const selected = avatarUrl === url;
                      return (
                        <button
                          key={url}
                          type="button"
                          onClick={() => {
                            setAvatarUrl(url);
                            setInfoSuccess(null);
                          }}
                          disabled={savingInfo}
                          aria-pressed={selected}
                          className={[
                            "relative flex flex-col items-center gap-1.5 rounded-xl border p-2 text-center transition-all",
                            selected
                              ? "border-brand bg-brand-soft/70 ring-2 ring-brand/30"
                              : "border-line bg-surface hover:border-line-strong",
                          ].join(" ")}
                        >
                          {selected && (
                            <span
                              aria-hidden="true"
                              className="absolute right-1.5 top-1.5 flex h-4 w-4 items-center justify-center rounded-full bg-brand text-white"
                            >
                              <Check className="h-2.5 w-2.5" />
                            </span>
                          )}
                          <PresetAvatar
                            presetUrl={url}
                            displayName={groupName || "Nhóm chat"}
                            size="sm"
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

                <div className="flex justify-end">
                  <button
                    type="submit"
                    disabled={savingInfo || groupName.trim().length === 0}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
                  >
                    {savingInfo && (
                      <Loader2
                        className="h-4 w-4 animate-spin"
                        aria-hidden="true"
                      />
                    )}
                    <span>{savingInfo ? "Đang lưu..." : "Lưu thay đổi"}</span>
                  </button>
                </div>
              </form>
            ) : (
              <div className="flex items-center gap-3.5 rounded-xl border border-line bg-surface-muted/40 p-4">
                <PresetAvatar
                  presetUrl={conversation.avatarUrl}
                  displayName={conversation.name}
                  size="lg"
                  shape="rounded"
                  isGroupFallback
                />
                <div className="min-w-0">
                  <p className="truncate text-base font-extrabold text-ink">
                    {conversation.name || "Nhóm chat ViKids"}
                  </p>
                  <p className="text-xs text-ink-muted">
                    Chỉ Chủ nhóm mới có quyền đổi tên hoặc biểu tượng nhóm chat.
                  </p>
                </div>
              </div>
            )}

            {/* Khu vực Rời nhóm chat */}
            <div className="rounded-xl border border-rose-200 bg-rose-50/60 p-4">
              {!confirmLeaveOpen ? (
                <div className="flex flex-col justify-between gap-3 sm:flex-row sm:items-center">
                  <div>
                    <p className="text-sm font-bold text-rose-950">
                      Rời khỏi nhóm chat
                    </p>
                    <p className="text-xs text-rose-900/90">
                      {isOwner
                        ? "Bạn đang là Chủ nhóm. Khi rời nhóm, quyền Chủ nhóm sẽ tự chuyển cho thành viên tham gia sớm nhất."
                        : "Bạn sẽ không còn nhận được tin nhắn mới từ nhóm chat này."}
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setLeaveError(null);
                      setConfirmLeaveOpen(true);
                    }}
                    className="inline-flex min-h-9 shrink-0 items-center justify-center gap-1.5 rounded-xl border border-rose-300 bg-white px-3.5 py-1.5 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100"
                  >
                    <LogOut className="h-4 w-4" aria-hidden="true" />
                    <span>Rời nhóm</span>
                  </button>
                </div>
              ) : (
                <div className="space-y-3">
                  <p className="text-sm font-bold text-rose-950">
                    Xác nhận rời nhóm &ldquo;{conversation.name}&rdquo;?
                  </p>
                  <p className="text-xs leading-relaxed text-rose-900">
                    {isOwner
                      ? "Nếu nhóm vẫn còn thành viên khác, hệ thống sẽ tự động chuyển quyền Chủ nhóm cho thành viên tham gia sớm nhất. Bạn chỉ có thể quay lại nếu được thành viên trong nhóm mời lại."
                      : "Bạn chỉ có thể quay lại nhóm nếu được thành viên khác mời lại."}
                  </p>
                  {leaveError && (
                    <p role="alert" className="text-xs font-semibold text-danger">
                      {leaveError}
                    </p>
                  )}
                  <div className="flex flex-wrap items-center justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => setConfirmLeaveOpen(false)}
                      disabled={leavingGroup}
                      className="inline-flex min-h-9 items-center rounded-xl border border-line-strong bg-white px-3.5 py-1.5 text-xs font-semibold text-ink hover:bg-surface-muted disabled:opacity-50"
                    >
                      Ở lại nhóm
                    </button>
                    <button
                      type="button"
                      onClick={() => void handleConfirmLeaveGroup()}
                      disabled={leavingGroup}
                      className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-danger px-4 py-1.5 text-xs font-semibold text-white hover:bg-red-700 disabled:opacity-60"
                    >
                      {leavingGroup && (
                        <Loader2
                          className="h-3.5 w-3.5 animate-spin"
                          aria-hidden="true"
                        />
                      )}
                      <span>Xác nhận rời nhóm</span>
                    </button>
                  </div>
                </div>
              )}
            </div>
          </div>
        )}

        {/* TAB 2: Danh sách thành viên phân trang + tìm kiếm ?q= Debounce 350ms */}
        {activeTab === "members" && (
          <div className="space-y-3.5">
            <div className="relative">
              <Search
                className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
                aria-hidden="true"
              />
              <input
                type="search"
                value={memberSearch}
                onChange={(e) => setMemberSearch(e.target.value)}
                placeholder="Tìm thành viên theo tên hoặc @username..."
                aria-label="Tìm thành viên trong nhóm chat"
                className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-9 pr-9 text-sm text-ink focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
              />
              {memberSearch.length > 0 && (
                <button
                  type="button"
                  onClick={() => setMemberSearch("")}
                  aria-label="Xóa từ khóa tìm thành viên"
                  className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
                >
                  <X className="h-4 w-4" aria-hidden="true" />
                </button>
              )}
            </div>

            {memberToRemove && (
              <div className="space-y-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5">
                <p className="text-sm font-bold text-rose-950">
                  Gỡ {memberToRemove.user.displayName} (@
                  {memberToRemove.user.username}) khỏi nhóm?
                </p>
                <p className="text-xs text-rose-900">
                  Thành viên bị gỡ sẽ không còn xem được tin nhắn mới của nhóm
                  này nữa.
                </p>
                {removeError && (
                  <p role="alert" className="text-xs font-semibold text-danger">
                    {removeError}
                  </p>
                )}
                <div className="flex justify-end gap-2">
                  <button
                    type="button"
                    onClick={() => {
                      setMemberToRemove(null);
                      setRemoveError(null);
                    }}
                    disabled={removingMember}
                    className="inline-flex min-h-8 items-center rounded-lg border border-line-strong bg-white px-3 py-1 text-xs font-semibold text-ink hover:bg-surface-muted"
                  >
                    Hủy
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleConfirmRemoveMember()}
                    disabled={removingMember}
                    className="inline-flex min-h-8 items-center gap-1 rounded-lg bg-danger px-3 py-1 text-xs font-semibold text-white hover:bg-red-700 disabled:opacity-60"
                  >
                    {removingMember && (
                      <Loader2
                        className="h-3.5 w-3.5 animate-spin"
                        aria-hidden="true"
                      />
                    )}
                    <span>Xác nhận gỡ</span>
                  </button>
                </div>
              </div>
            )}

            {membersLoading ? (
              <div
                role="status"
                aria-label="Đang tải thành viên nhóm"
                className="space-y-2"
              >
                {[0, 1, 2, 3].map((i) => (
                  <div
                    key={i}
                    className="h-14 animate-pulse rounded-xl bg-surface-muted/80"
                  />
                ))}
              </div>
            ) : membersError ? (
              <div
                role="alert"
                className="rounded-xl border border-rose-200 bg-rose-50 p-4 text-center text-sm text-rose-800"
              >
                <p>{membersError}</p>
                <button
                  type="button"
                  onClick={() =>
                    void loadMembers(debouncedMemberQuery, membersPage)
                  }
                  className="mt-2 inline-flex min-h-9 items-center rounded-xl bg-brand px-3.5 py-1.5 text-xs font-semibold text-on-brand"
                >
                  Thử lại
                </button>
              </div>
            ) : !membersData || membersData.items.length === 0 ? (
              <EmptyState
                title="Không tìm thấy thành viên nào"
                description={
                  debouncedMemberQuery
                    ? `Không có thành viên nào khớp với "${debouncedMemberQuery}".`
                    : "Nhóm hiện chưa có thành viên."
                }
                className="py-6"
              />
            ) : (
              <div className="space-y-3">
                <ul className="space-y-2">
                  {membersData.items.map((member) => {
                    const isMe = member.user.id === user?.id;
                    const isMemberOwner = member.role === "OWNER";
                    return (
                      <li
                        key={member.user.id}
                        className="flex items-center justify-between gap-3 rounded-xl border border-line bg-surface p-3"
                      >
                        <div className="flex min-w-0 items-center gap-3">
                          <Link
                            href={`/profile/${encodeURIComponent(member.user.username)}`}
                            onClick={onClose}
                            className="shrink-0 rounded-full"
                          >
                            <PresetAvatar
                              presetUrl={member.user.avatarUrl}
                              displayName={member.user.displayName}
                              username={member.user.username}
                              size="sm"
                            />
                          </Link>
                          <div className="min-w-0">
                            <div className="flex flex-wrap items-center gap-1.5">
                              <Link
                                href={`/profile/${encodeURIComponent(member.user.username)}`}
                                onClick={onClose}
                                className="truncate text-sm font-bold text-ink hover:text-brand hover:underline"
                              >
                                {member.user.displayName}
                                {isMe ? " (Bạn)" : ""}
                              </Link>
                              {isMemberOwner ? (
                                <span className="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2 py-0.5 text-[11px] font-bold text-amber-900">
                                  <Crown
                                    className="h-3 w-3 text-amber-600"
                                    aria-hidden="true"
                                  />
                                  <span>Chủ nhóm</span>
                                </span>
                              ) : (
                                <span className="rounded-full bg-surface-muted px-2 py-0.5 text-[11px] font-semibold text-ink-muted">
                                  Thành viên
                                </span>
                              )}
                            </div>
                            <p className="truncate text-xs text-ink-muted">
                              @{member.user.username} • Tham gia{" "}
                              {formatRelativeTime(member.joinedAt)}
                            </p>
                          </div>
                        </div>

                        {isOwner && !isMe && (
                          <button
                            type="button"
                            onClick={() => {
                              setRemoveError(null);
                              setMemberToRemove(member);
                            }}
                            disabled={removingMember}
                            className="inline-flex min-h-8 shrink-0 items-center gap-1 rounded-lg border border-rose-200 bg-rose-50 px-2.5 py-1 text-xs font-semibold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-50"
                          >
                            <UserMinus className="h-3.5 w-3.5" aria-hidden="true" />
                            <span>Gỡ</span>
                          </button>
                        )}
                      </li>
                    );
                  })}
                </ul>

                <Pagination
                  page={membersData.page}
                  totalPages={membersData.totalPages}
                  totalItems={membersData.totalItems}
                  hasNext={membersData.hasNext}
                  onPageChange={setMembersPage}
                  disabled={membersLoading}
                />
              </div>
            )}
          </div>
        )}

        {/* TAB 3: Mời thêm bạn bè ACCEPTED (tối đa 50 bạn/lượt) */}
        {activeTab === "invite" && (
          <div className="space-y-3.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-xs text-ink-muted">
                Chọn bạn bè đã kết bạn để mời vào nhóm chat (tối đa{" "}
                {MAX_INVITE_PER_REQUEST} bạn mỗi lượt).
              </p>
              <span className="rounded-full bg-brand-soft px-2.5 py-0.5 text-xs font-bold text-blue-900">
                Đã chọn {selectedInviteIds.length}/{MAX_INVITE_PER_REQUEST}
              </span>
            </div>

            {inviteFeedback && (
              <div
                role={inviteFeedback.type === "error" ? "alert" : "status"}
                className={[
                  "flex items-start gap-2 rounded-xl border px-3.5 py-2.5 text-xs font-semibold",
                  inviteFeedback.type === "success"
                    ? "border-emerald-200 bg-emerald-50 text-emerald-900"
                    : "border-rose-200 bg-rose-50 text-rose-800",
                ].join(" ")}
              >
                {inviteFeedback.type === "success" ? (
                  <CheckCircle2
                    className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700"
                    aria-hidden="true"
                  />
                ) : (
                  <AlertCircle
                    className="mt-0.5 h-4 w-4 shrink-0"
                    aria-hidden="true"
                  />
                )}
                <span>{inviteFeedback.message}</span>
              </div>
            )}

            <div className="relative">
              <Search
                className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted"
                aria-hidden="true"
              />
              <input
                type="search"
                value={inviteFilter}
                onChange={(e) => setInviteFilter(e.target.value)}
                placeholder="Lọc nhanh bạn bè để mời..."
                aria-label="Lọc bạn bè chưa trong nhóm"
                className="min-h-10 w-full rounded-xl border border-line-strong bg-surface-muted/40 py-2 pl-9 pr-9 text-sm text-ink focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
              />
              {inviteFilter.length > 0 && (
                <button
                  type="button"
                  onClick={() => setInviteFilter("")}
                  aria-label="Xóa từ khóa lọc"
                  className="absolute right-2 top-1/2 inline-flex h-7 w-7 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
                >
                  <X className="h-4 w-4" aria-hidden="true" />
                </button>
              )}
            </div>

            {friendsLoading && friends.length === 0 ? (
              <div
                role="status"
                aria-label="Đang tải danh sách bạn bè"
                className="space-y-2"
              >
                {[0, 1, 2].map((i) => (
                  <div
                    key={i}
                    className="h-12 animate-pulse rounded-xl bg-surface-muted/80"
                  />
                ))}
              </div>
            ) : friendsError ? (
              <p className="text-xs font-medium text-danger">{friendsError}</p>
            ) : filteredInviteCandidates.length === 0 ? (
              <EmptyState
                title="Không còn bạn bè nào để mời"
                description={
                  inviteFilter
                    ? `Không tìm thấy bạn bè nào chưa vào nhóm khớp với "${inviteFilter}".`
                    : "Tất cả bạn bè của bạn trong danh sách đã có mặt trong nhóm chat này rồi!"
                }
                className="py-6"
              />
            ) : (
              <div className="max-h-56 space-y-1.5 overflow-y-auto rounded-xl border border-line bg-surface-muted/25 p-2">
                {filteredInviteCandidates.map((item) => {
                  const selected = selectedInviteIds.includes(item.user.id);
                  const disabledByCap =
                    !selected &&
                    selectedInviteIds.length >= MAX_INVITE_PER_REQUEST;
                  return (
                    <label
                      key={item.user.id}
                      className={[
                        "flex cursor-pointer items-center gap-3 rounded-xl border px-3 py-2 transition-colors",
                        selected
                          ? "border-brand bg-brand-soft/60"
                          : "border-transparent bg-surface hover:border-line",
                        disabledByCap ? "cursor-not-allowed opacity-50" : "",
                      ].join(" ")}
                    >
                      <input
                        type="checkbox"
                        checked={selected}
                        disabled={inviting || disabledByCap}
                        onChange={() => toggleInviteSelection(item.user.id)}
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
                    </label>
                  );
                })}

                {friendsHasNext && (
                  <div className="pt-1 text-center">
                    <button
                      type="button"
                      onClick={() =>
                        void loadAcceptedFriends(friendsPage + 1, true)
                      }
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

            <div className="flex justify-end">
              <button
                type="button"
                onClick={() => void handleSubmitInvite()}
                disabled={selectedInviteIds.length === 0 || inviting}
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
              >
                {inviting ? (
                  <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
                ) : (
                  <UserPlus className="h-4 w-4" aria-hidden="true" />
                )}
                <span>
                  {inviting
                    ? "Đang gửi lời mời..."
                    : `Mời ${selectedInviteIds.length > 0 ? `${selectedInviteIds.length} ` : ""}bạn vào nhóm`}
                </span>
              </button>
            </div>
          </div>
        )}
      </div>
    </Modal>
  );
}
