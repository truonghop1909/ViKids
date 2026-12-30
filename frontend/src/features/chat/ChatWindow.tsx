"use client";

import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ChangeEvent,
  type KeyboardEvent,
} from "react";
import Link from "next/link";
import {
  AlertCircle,
  ArrowLeft,
  Ban,
  Check,
  CheckCheck,
  EyeOff,
  Flag,
  ImagePlus,
  Loader2,
  RefreshCw,
  RotateCcw,
  SendHorizontal,
  Settings,
  ShieldAlert,
  Trash2,
  Users,
  X,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { ProtectedMediaImage } from "@/components/ui/ProtectedMediaImage";
import { useAuth } from "@/hooks/useAuth";
import { generateUuidV4, getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi, mediaApi } from "@/lib/endpoints";
import { formatDateTime, formatRelativeTime } from "@/lib/formatters";
import {
  ALLOWED_IMAGE_ACCEPT,
  compressImageIfNeeded,
  formatFileSize,
  ImageValidationError,
} from "@/lib/image-compression";
import type {
  ChatMediaDto,
  ConversationResponse,
  DirectMessageResponse,
} from "@/lib/types/social";
import { getConversationDisplayInfo } from "./ConversationList";
import { GroupChatSettingsModal } from "./GroupChatSettingsModal";

const MESSAGES_PAGE_SIZE = 30;
const MAX_MESSAGE_BODY_LENGTH = 2000;
const BLOCKED_MESSAGE_PLACEHOLDER = "Tin nhắn từ người bạn đã chặn";

interface OptimisticMessageItem {
  localId: string;
  conversationId: string;
  idempotencyKey: string;
  body: string | null;
  localFile: File | null;
  localPreviewUrl: string | null;
  uploadedMediaId: string | null;
  deliveryStatus: "sending" | "failed";
  errorMessage: string | null;
  createdAt: string;
}

interface PendingComposerImage {
  file: File;
  previewUrl: string;
  compressed: boolean;
  finalBytes: number;
}

export interface ChatWindowProps {
  conversation: ConversationResponse;
  onBackMobile?: () => void;
  onConversationMarkedRead?: (conversationId: string) => void;
  onMessageSent?: (message: DirectMessageResponse) => void;
  onConversationUpdated?: (updated: ConversationResponse) => void;
  onLeftGroup?: (conversationId: string) => void;
}

function ChatHistorySkeleton() {
  return (
    <div
      role="status"
      aria-label="Đang tải lịch sử tin nhắn"
      className="space-y-4 p-4"
    >
      <div className="flex items-end gap-2.5">
        <div className="h-8 w-8 shrink-0 animate-pulse rounded-full bg-surface-muted" />
        <div className="h-14 w-56 animate-pulse rounded-2xl rounded-bl-sm bg-surface-muted" />
      </div>
      <div className="flex justify-end">
        <div className="h-12 w-48 animate-pulse rounded-2xl rounded-br-sm bg-brand-soft/80" />
      </div>
      <div className="flex items-end gap-2.5">
        <div className="h-8 w-8 shrink-0 animate-pulse rounded-full bg-surface-muted" />
        <div className="h-20 w-64 animate-pulse rounded-2xl rounded-bl-sm bg-surface-muted" />
      </div>
      <div className="flex justify-end">
        <div className="h-16 w-52 animate-pulse rounded-2xl rounded-br-sm bg-brand-soft/80" />
      </div>
    </div>
  );
}

/**
 * Cửa sổ trò chuyện 1–1 (DIRECT) & Nhóm chat (GROUP):
 * - Tải lịch sử phân trang, tự đánh dấu đã đọc khi mở phòng có unreadCount > 0.
 * - Optimistic UI gửi văn bản/ảnh nén <= 5MB giữ nguyên Idempotency-Key & uploadedMediaId khi thử lại (RULE-S06).
 * - Bảo vệ quyền riêng tư & an toàn: ProtectedMediaImage(requiresAuth=true), khung mờ cứng HELD_FOR_REVIEW không nút nhấn xem,
 *   thẻ HIDDEN + lối vào /me/moderation, và placeholder tin nhắn từ người đã chặn trong nhóm chat (RULE-A05, RULE-S02, RULE-S07).
 */
export function ChatWindow({
  conversation,
  onBackMobile,
  onConversationMarkedRead,
  onMessageSent,
  onConversationUpdated,
  onLeftGroup,
}: ChatWindowProps) {
  const { user } = useAuth();
  const displayInfo = useMemo(
    () => getConversationDisplayInfo(conversation, user?.id),
    [conversation, user?.id]
  );

  // Lịch sử tin nhắn từ server (lưu theo thứ tự thời gian cũ -> mới)
  const [messages, setMessages] = useState<DirectMessageResponse[]>([]);
  const [messagesPage, setMessagesPage] = useState(1);
  const [hasOlderMessages, setHasOlderMessages] = useState(false);
  const [loadingInitial, setLoadingInitial] = useState(true);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const [historyError, setHistoryError] = useState<string | null>(null);

  // Danh sách tin nhắn lạc quan (Optimistic UI) theo phòng chat
  const [optimisticItems, setOptimisticItems] = useState<
    OptimisticMessageItem[]
  >([]);
  const [lastConfirmedMessageId, setLastConfirmedMessageId] = useState<
    string | null
  >(null);

  // Trạng thái khung soạn thảo
  const [draftBody, setDraftBody] = useState("");
  const [pendingImage, setPendingImage] =
    useState<PendingComposerImage | null>(null);
  const [compressingImage, setCompressingImage] = useState(false);
  const [composerError, setComposerError] = useState<string | null>(null);

  // Modals: cài đặt nhóm chat, lightbox phóng to ảnh, hook báo cáo tin nhắn Chặng 5
  const [groupSettingsOpen, setGroupSettingsOpen] = useState(false);
  const [lightboxMedia, setLightboxMedia] = useState<{
    media: ChatMediaDto;
    senderName: string;
  } | null>(null);
  const [reportTargetMessage, setReportTargetMessage] =
    useState<DirectMessageResponse | null>(null);

  const scrollContainerRef = useRef<HTMLDivElement | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const isMountedRef = useRef<boolean>(true);
  const activeConversationIdRef = useRef<string>(conversation.id);
  activeConversationIdRef.current = conversation.id;

  const pendingImageRef = useRef<PendingComposerImage | null>(null);
  const inFlightLocalIdsRef = useRef<Set<string>>(new Set());
  const managedObjectUrlsRef = useRef<Set<string>>(new Set());
  const markReadInFlightRef = useRef<string | null>(null);

  const revokeObjectUrlSafe = useCallback((url: string | null | undefined) => {
    if (!url) return;
    if (managedObjectUrlsRef.current.has(url)) {
      URL.revokeObjectURL(url);
      managedObjectUrlsRef.current.delete(url);
    }
  }, []);

  // Tách side-effect thu hồi ObjectURL ra ngoài state updater để thuần khiết dưới React Strict Mode
  const updatePendingImage = useCallback(
    (next: PendingComposerImage | null, revokePrevious: boolean) => {
      const prev = pendingImageRef.current;
      if (revokePrevious && prev && prev.previewUrl !== next?.previewUrl) {
        revokeObjectUrlSafe(prev.previewUrl);
      }
      pendingImageRef.current = next;
      setPendingImage(next);
    },
    [revokeObjectUrlSafe]
  );

  // Theo dõi vòng đời mount & dọn toàn bộ blob URL khi unmount để tránh rò rỉ bộ nhớ trình duyệt
  useEffect(() => {
    isMountedRef.current = true;
    const urls = managedObjectUrlsRef.current;
    return () => {
      isMountedRef.current = false;
      pendingImageRef.current = null;
      urls.forEach((url) => URL.revokeObjectURL(url));
      urls.clear();
    };
  }, []);

  const scrollToBottom = useCallback((behavior: ScrollBehavior = "auto") => {
    const el = scrollContainerRef.current;
    if (!el) return;
    el.scrollTo({ top: el.scrollHeight, behavior });
  }, []);

  const loadInitialMessages = useCallback(async () => {
    const targetConvId = conversation.id;
    setLoadingInitial(true);
    setHistoryError(null);
    setMessages([]);
    setMessagesPage(1);
    setHasOlderMessages(false);
    setLastConfirmedMessageId(null);

    try {
      const res = await chatApi.listMessages(targetConvId, {
        page: 1,
        size: MESSAGES_PAGE_SIZE,
      });
      if (activeConversationIdRef.current !== targetConvId) {
        return;
      }
      // Backend trả ORDER BY created_at DESC -> đảo ngược để hiển thị cũ ở trên, mới ở dưới
      const chronological = [...res.items].reverse();
      setMessages(chronological);
      setMessagesPage(res.page);
      setHasOlderMessages(res.hasNext);
      window.requestAnimationFrame(() => scrollToBottom("auto"));
    } catch (err) {
      if (activeConversationIdRef.current !== targetConvId) {
        return;
      }
      setHistoryError(
        getFriendlyErrorMessage(
          err,
          "Không thể tải lịch sử tin nhắn lúc này. Bạn thử lại nhé."
        )
      );
    } finally {
      if (activeConversationIdRef.current === targetConvId) {
        setLoadingInitial(false);
      }
    }
  }, [conversation.id, scrollToBottom]);

  // Tải lại lịch sử và dọn khung soạn khi chuyển sang phòng chat khác
  useEffect(() => {
    setDraftBody("");
    setComposerError(null);
    setCompressingImage(false);
    updatePendingImage(null, true);
    setGroupSettingsOpen(false);
    void loadInitialMessages();
  }, [conversation.id, loadInitialMessages, updatePendingImage]);

  // Tự động đánh dấu đã đọc khi mở phòng chat có unreadCount > 0
  useEffect(() => {
    if (conversation.unreadCount <= 0) {
      return;
    }
    const targetConvId = conversation.id;
    if (markReadInFlightRef.current === targetConvId) {
      return;
    }
    markReadInFlightRef.current = targetConvId;

    let cancelled = false;
    (async () => {
      try {
        await chatApi.markConversationRead(targetConvId);
        if (!cancelled) {
          onConversationMarkedRead?.(targetConvId);
        }
      } catch {
        // Không làm gián đoạn trải nghiệm đọc tin nhắn nếu markRead gặp lỗi mạng tạm thời
      } finally {
        if (markReadInFlightRef.current === targetConvId) {
          markReadInFlightRef.current = null;
        }
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [conversation.id, conversation.unreadCount, onConversationMarkedRead]);

  async function handleLoadOlderMessages() {
    if (loadingOlder || !hasOlderMessages) return;
    const targetConvId = conversation.id;
    const nextPage = messagesPage + 1;
    const container = scrollContainerRef.current;
    const prevScrollHeight = container?.scrollHeight ?? 0;
    const prevScrollTop = container?.scrollTop ?? 0;

    setLoadingOlder(true);
    try {
      const res = await chatApi.listMessages(targetConvId, {
        page: nextPage,
        size: MESSAGES_PAGE_SIZE,
      });
      if (activeConversationIdRef.current !== targetConvId) {
        return;
      }
      const olderChronological = [...res.items].reverse();
      setMessages((prev) => {
        const existingIds = new Set(prev.map((m) => m.id));
        const uniqueOlder = olderChronological.filter(
          (m) => !existingIds.has(m.id)
        );
        return [...uniqueOlder, ...prev];
      });
      setMessagesPage(res.page);
      setHasOlderMessages(res.hasNext);

      // Giữ nguyên vị trí cuộn đang đọc sau khi chèn tin cũ lên đầu danh sách
      window.requestAnimationFrame(() => {
        const el = scrollContainerRef.current;
        if (!el) return;
        const heightDelta = el.scrollHeight - prevScrollHeight;
        el.scrollTop = prevScrollTop + Math.max(0, heightDelta);
      });
    } catch (err) {
      setComposerError(
        getFriendlyErrorMessage(err, "Không thể tải thêm tin nhắn cũ hơn.")
      );
    } finally {
      if (activeConversationIdRef.current === targetConvId) {
        setLoadingOlder(false);
      }
    }
  }

  async function handleSelectImageFile(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    // Reset input value để người dùng có thể chọn lại cùng 1 tệp nếu muốn
    event.target.value = "";
    if (!file) return;

    const targetConvId = conversation.id;
    setCompressingImage(true);
    setComposerError(null);
    try {
      const result = await compressImageIfNeeded(file);
      // Khóa race condition: nếu component đã unmount hoặc người dùng đã chuyển phòng chat thì bỏ qua, không tạo ObjectURL
      if (
        !isMountedRef.current ||
        activeConversationIdRef.current !== targetConvId
      ) {
        return;
      }

      const previewUrl = URL.createObjectURL(result.file);
      managedObjectUrlsRef.current.add(previewUrl);

      updatePendingImage(
        {
          file: result.file,
          previewUrl,
          compressed: result.compressed,
          finalBytes: result.finalBytes,
        },
        true
      );
    } catch (err) {
      if (
        !isMountedRef.current ||
        activeConversationIdRef.current !== targetConvId
      ) {
        return;
      }
      if (err instanceof ImageValidationError) {
        setComposerError(err.message);
      } else {
        setComposerError(
          getFriendlyErrorMessage(
            err,
            "Không thể xử lý ảnh này. Bạn hãy chọn ảnh JPG, PNG hoặc WebP nhẹ hơn nhé."
          )
        );
      }
    } finally {
      if (
        isMountedRef.current &&
        activeConversationIdRef.current === targetConvId
      ) {
        setCompressingImage(false);
      }
    }
  }

  function handleClearPendingImage() {
    updatePendingImage(null, true);
  }

  const deliverOptimisticMessage = useCallback(
    async (item: OptimisticMessageItem) => {
      if (inFlightLocalIdsRef.current.has(item.localId)) {
        return;
      }
      inFlightLocalIdsRef.current.add(item.localId);

      // Giữ nguyên uploadedMediaId nếu đã upload thành công ở lần thử trước để tránh upload trùng ảnh
      let mediaIdToSend = item.uploadedMediaId;

      try {
        if (item.localFile && !mediaIdToSend) {
          const uploaded = await mediaApi.uploadImage(item.localFile);
          mediaIdToSend = uploaded.id;
          setOptimisticItems((prev) =>
            prev.map((entry) =>
              entry.localId === item.localId
                ? { ...entry, uploadedMediaId: uploaded.id }
                : entry
            )
          );
        }

        // Gửi kèm đúng item.idempotencyKey gốc để Backend replay không tạo trùng khi người dùng chạm thử lại (RULE-S06)
        const serverMessage = await chatApi.sendMessage(
          item.conversationId,
          {
            body: item.body,
            mediaId: mediaIdToSend,
          },
          item.idempotencyKey
        );

        revokeObjectUrlSafe(item.localPreviewUrl);
        setOptimisticItems((prev) =>
          prev.filter((entry) => entry.localId !== item.localId)
        );

        if (activeConversationIdRef.current === item.conversationId) {
          setMessages((prev) => {
            if (prev.some((m) => m.id === serverMessage.id)) {
              return prev;
            }
            return [...prev, serverMessage];
          });
          setLastConfirmedMessageId(serverMessage.id);
          window.requestAnimationFrame(() => scrollToBottom("smooth"));
        }

        onMessageSent?.(serverMessage);
      } catch (err) {
        const friendly = getFriendlyErrorMessage(
          err,
          "Không gửi được tin nhắn. Chạm để thử lại."
        );
        setOptimisticItems((prev) =>
          prev.map((entry) =>
            entry.localId === item.localId
              ? {
                  ...entry,
                  uploadedMediaId: mediaIdToSend,
                  deliveryStatus: "failed",
                  errorMessage: friendly,
                }
              : entry
          )
        );
      } finally {
        inFlightLocalIdsRef.current.delete(item.localId);
      }
    },
    [onMessageSent, revokeObjectUrlSafe, scrollToBottom]
  );

  function handleSendCurrentDraft() {
    if (compressingImage) return;

    const trimmed = draftBody.trim();
    const hasText = trimmed.length > 0;
    const hasImage = pendingImage !== null;

    if (!hasText && !hasImage) {
      return;
    }
    if (draftBody.length > MAX_MESSAGE_BODY_LENGTH) {
      setComposerError(
        `Tin nhắn không được vượt quá ${MAX_MESSAGE_BODY_LENGTH.toLocaleString("vi-VN")} ký tự.`
      );
      return;
    }

    const idempotencyKey = generateUuidV4();
    const newItem: OptimisticMessageItem = {
      localId: `opt-${idempotencyKey}`,
      conversationId: conversation.id,
      idempotencyKey,
      body: hasText ? draftBody : null,
      localFile: pendingImage?.file ?? null,
      localPreviewUrl: pendingImage?.previewUrl ?? null,
      uploadedMediaId: null,
      deliveryStatus: "sending",
      errorMessage: null,
      createdAt: new Date().toISOString(),
    };

    // Chuyển quyền quản lý previewUrl sang bản ghi optimistic và xóa khung nhập liệu ngay
    setDraftBody("");
    updatePendingImage(null, false);
    setComposerError(null);
    setOptimisticItems((prev) => [...prev, newItem]);
    window.requestAnimationFrame(() => scrollToBottom("smooth"));

    void deliverOptimisticMessage(newItem);
  }

  function handleRetryOptimistic(item: OptimisticMessageItem) {
    const retrying: OptimisticMessageItem = {
      ...item,
      deliveryStatus: "sending",
      errorMessage: null,
    };
    setOptimisticItems((prev) =>
      prev.map((entry) => (entry.localId === item.localId ? retrying : entry))
    );
    void deliverOptimisticMessage(retrying);
  }

  function handleDiscardFailedOptimistic(item: OptimisticMessageItem) {
    revokeObjectUrlSafe(item.localPreviewUrl);
    setOptimisticItems((prev) =>
      prev.filter((entry) => entry.localId !== item.localId)
    );
  }

  function handleTextareaKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      handleSendCurrentDraft();
    }
  }

  const activeOptimisticItems = useMemo(
    () =>
      optimisticItems.filter((item) => item.conversationId === conversation.id),
    [optimisticItems, conversation.id]
  );

  const isDraftOverLimit = draftBody.length > MAX_MESSAGE_BODY_LENGTH;
  const canSend =
    !compressingImage &&
    !isDraftOverLimit &&
    (draftBody.trim().length > 0 || pendingImage !== null);

  return (
    <section
      aria-label={`Cuộc trò chuyện ${displayInfo.title}`}
      className="flex h-full min-h-0 flex-col overflow-hidden rounded-2xl border border-line bg-surface shadow-card"
    >
      {/* Header phòng chat */}
      <header className="flex items-center justify-between gap-3 border-b border-line bg-surface px-4 py-3">
        <div className="flex min-w-0 items-center gap-3">
          {onBackMobile && (
            <button
              type="button"
              onClick={onBackMobile}
              aria-label="Quay lại danh sách hội thoại"
              className="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-line bg-surface text-ink hover:bg-surface-muted lg:hidden"
            >
              <ArrowLeft className="h-4 w-4" aria-hidden="true" />
            </button>
          )}

          {displayInfo.directPeer ? (
            <Link
              href={`/profile/${encodeURIComponent(displayInfo.directPeer.username)}`}
              className="flex min-w-0 items-center gap-3 rounded-xl transition-opacity hover:opacity-85"
            >
              <PresetAvatar
                presetUrl={displayInfo.avatarUrl}
                displayName={displayInfo.title}
                username={displayInfo.directPeer.username}
                size="md"
              />
              <div className="min-w-0">
                <h2 className="truncate text-base font-extrabold text-ink">
                  {displayInfo.title}
                </h2>
                {displayInfo.subtitle && (
                  <p className="truncate text-xs text-ink-muted">
                    {displayInfo.subtitle} • Xem trang cá nhân
                  </p>
                )}
              </div>
            </Link>
          ) : (
            <div className="flex min-w-0 items-center gap-3">
              <PresetAvatar
                presetUrl={displayInfo.avatarUrl}
                displayName={displayInfo.title}
                size="md"
                shape="rounded"
                isGroupFallback
              />
              <div className="min-w-0">
                <h2 className="truncate text-base font-extrabold text-ink">
                  {displayInfo.title}
                </h2>
                <p className="inline-flex items-center gap-1 text-xs font-medium text-ink-muted">
                  <Users className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>{displayInfo.subtitle}</span>
                </p>
              </div>
            </div>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          <button
            type="button"
            onClick={() => void loadInitialMessages()}
            disabled={loadingInitial}
            aria-label="Làm mới tin nhắn"
            title="Làm mới tin nhắn"
            className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-line bg-surface text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink disabled:opacity-50"
          >
            <RefreshCw
              className={`h-4 w-4 ${loadingInitial ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
          </button>

          {conversation.type === "GROUP" && (
            <button
              type="button"
              onClick={() => setGroupSettingsOpen(true)}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-1.5 text-xs font-semibold text-ink transition-colors hover:bg-surface-muted"
            >
              <Settings className="h-4 w-4 text-brand" aria-hidden="true" />
              <span className="hidden sm:inline">Cài đặt nhóm</span>
            </button>
          )}
        </div>
      </header>

      {/* Vùng hiển thị tin nhắn */}
      <div
        ref={scrollContainerRef}
        className="flex-1 overflow-y-auto bg-background/40 px-3 py-4 sm:px-5"
      >
        {loadingInitial ? (
          <ChatHistorySkeleton />
        ) : historyError ? (
          <div
            role="alert"
            className="mx-auto my-8 flex max-w-sm flex-col items-center gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-5 py-6 text-center"
          >
            <AlertCircle className="h-7 w-7 text-danger" aria-hidden="true" />
            <p className="text-sm font-semibold text-rose-900">
              {historyError}
            </p>
            <button
              type="button"
              onClick={() => void loadInitialMessages()}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-brand px-4 py-1.5 text-xs font-semibold text-on-brand hover:bg-brand-hover"
            >
              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Thử lại</span>
            </button>
          </div>
        ) : (
          <div className="space-y-3">
            {/* Nút tải tin nhắn cũ hơn */}
            {hasOlderMessages && (
              <div className="flex justify-center pb-2">
                <button
                  type="button"
                  onClick={() => void handleLoadOlderMessages()}
                  disabled={loadingOlder}
                  className="inline-flex min-h-9 items-center gap-1.5 rounded-full border border-line-strong bg-surface px-4 py-1.5 text-xs font-semibold text-ink shadow-xs transition-colors hover:bg-surface-muted disabled:opacity-60"
                >
                  {loadingOlder && (
                    <Loader2
                      className="h-3.5 w-3.5 animate-spin"
                      aria-hidden="true"
                    />
                  )}
                  <span>
                    {loadingOlder ? "Đang tải..." : "Tải tin nhắn cũ hơn"}
                  </span>
                </button>
              </div>
            )}

            {messages.length === 0 && activeOptimisticItems.length === 0 && (
              <div className="mx-auto my-10 max-w-sm rounded-2xl border border-dashed border-line bg-surface px-5 py-6 text-center">
                <p className="text-sm font-bold text-ink">
                  Hãy bắt đầu cuộc trò chuyện!
                </p>
                <p className="mt-1 text-xs text-ink-muted">
                  Gửi lời chào hoặc chia sẻ bức tranh học tập thân thiện cùng
                  bạn bè trên ViKids nhé.
                </p>
              </div>
            )}

            {/* Danh sách tin nhắn đã xác nhận từ server */}
            {messages.map((message, index) => {
              const isMine = Boolean(user && message.senderId === user.id);
              const senderName =
                message.sender?.displayName ||
                message.sender?.username ||
                "Thành viên";
              const isBlockedPlaceholder =
                !isMine &&
                message.media === null &&
                message.body === BLOCKED_MESSAGE_PLACEHOLDER;
              const isHeldForReview =
                message.visibilityStatus === "HELD_FOR_REVIEW";
              const isHidden = message.visibilityStatus === "HIDDEN";
              const isPendingModeration =
                message.visibilityStatus === "PENDING_MODERATION";
              const isDeletedByAuthor =
                message.visibilityStatus === "DELETED_BY_AUTHOR";
              const isLastServerMessage =
                index === messages.length - 1 &&
                activeOptimisticItems.length === 0;
              const showSentStatus =
                isMine &&
                (message.id === lastConfirmedMessageId || isLastServerMessage);

              // Tin nhắn từ người đã chặn trong nhóm chat (RULE-S07)
              if (isBlockedPlaceholder) {
                return (
                  <div
                    key={message.id}
                    className="flex items-start justify-start gap-2.5"
                  >
                    {conversation.type === "GROUP" && (
                      <span
                        aria-hidden="true"
                        className="mt-1 flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-surface-muted text-ink-muted"
                      >
                        <Ban className="h-4 w-4" />
                      </span>
                    )}
                    <div className="max-w-[82%] sm:max-w-[70%]">
                      <div className="inline-flex items-center gap-2 rounded-2xl border border-dashed border-line-strong bg-surface-muted/80 px-3.5 py-2.5 text-xs font-medium italic text-ink-muted">
                        <Ban className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                        <span>{BLOCKED_MESSAGE_PLACEHOLDER}</span>
                      </div>
                      <p className="mt-1 text-[11px] text-ink-muted">
                        <time
                          dateTime={message.createdAt}
                          title={formatDateTime(message.createdAt)}
                        >
                          {formatRelativeTime(message.createdAt)}
                        </time>
                      </p>
                    </div>
                  </div>
                );
              }

              return (
                <div
                  key={message.id}
                  className={`flex items-end gap-2 ${
                    isMine ? "justify-end" : "justify-start"
                  }`}
                >
                  {/* Avatar người gửi bên trái trong nhóm chat */}
                  {!isMine && conversation.type === "GROUP" && (
                    <Link
                      href={
                        message.sender?.username
                          ? `/profile/${encodeURIComponent(message.sender.username)}`
                          : "#"
                      }
                      className="mb-5 shrink-0 rounded-full"
                    >
                      <PresetAvatar
                        presetUrl={message.sender?.avatarUrl}
                        displayName={senderName}
                        username={message.sender?.username}
                        size="sm"
                      />
                    </Link>
                  )}

                  <div
                    className={`flex max-w-[84%] flex-col sm:max-w-[72%] ${
                      isMine ? "items-end" : "items-start"
                    }`}
                  >
                    {/* Tên người gửi phía trên tin nhắn trong GROUP */}
                    {!isMine && conversation.type === "GROUP" && (
                      <span className="mb-1 px-1 text-xs font-bold text-ink-muted">
                        {senderName}
                      </span>
                    )}

                    <div className="group flex items-center gap-1.5">
                      {/* Thẻ tin nhắn theo trạng thái kiểm duyệt */}
                      {isHeldForReview ? (
                        // RULE-A05 & RULE-S07: khung mờ cứng chờ kiểm duyệt ưu tiên — tuyệt đối KHÔNG có nút "Nhấn để xem"
                        <div className="rounded-2xl border border-orange-200 bg-orange-50/90 px-3.5 py-3 text-left text-orange-950 shadow-xs">
                          <div className="flex items-start gap-2.5">
                            <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-orange-100 text-orange-700">
                              <ShieldAlert
                                className="h-4 w-4"
                                aria-hidden="true"
                              />
                            </span>
                            <div className="space-y-1">
                              <p className="text-xs font-bold sm:text-sm">
                                Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra
                              </p>
                              <p className="text-[11px] leading-relaxed text-orange-900/90">
                                Nội dung được làm mờ cứng để bảo vệ an toàn cho
                                đến khi kiểm duyệt viên người Việt xác nhận.
                              </p>
                              {isMine && (
                                <Link
                                  href="/me/moderation"
                                  className="inline-flex items-center gap-1 pt-0.5 text-[11px] font-bold text-orange-900 underline hover:text-orange-700"
                                >
                                  Theo dõi tại Kiểm duyệt của tôi
                                </Link>
                              )}
                            </div>
                          </div>
                        </div>
                      ) : isHidden ? (
                        <div className="rounded-2xl border border-rose-200 bg-rose-50/90 px-3.5 py-3 text-left text-rose-950 shadow-xs">
                          <div className="flex items-start gap-2.5">
                            <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-rose-100 text-rose-700">
                              <EyeOff className="h-4 w-4" aria-hidden="true" />
                            </span>
                            <div className="space-y-1">
                              <p className="text-xs font-bold sm:text-sm">
                                Tin nhắn đã bị ẩn do vi phạm tiêu chuẩn an toàn
                              </p>
                              {message.canAppeal && (
                                <div className="pt-1">
                                  <Link
                                    href="/me/moderation"
                                    className="inline-flex items-center gap-1 rounded-lg border border-rose-300 bg-white px-2.5 py-1 text-[11px] font-bold text-rose-900 transition-colors hover:bg-rose-100"
                                  >
                                    Gửi kháng nghị tại Kiểm duyệt của tôi
                                  </Link>
                                </div>
                              )}
                            </div>
                          </div>
                        </div>
                      ) : isPendingModeration ? (
                        <div className="inline-flex items-center gap-2 rounded-2xl border border-amber-200 bg-amber-50/90 px-3.5 py-2.5 text-xs font-medium text-amber-950 shadow-xs">
                          <ShieldAlert
                            className="h-3.5 w-3.5 shrink-0 text-amber-700"
                            aria-hidden="true"
                          />
                          <span>Tin nhắn đang chờ kiểm duyệt an toàn.</span>
                        </div>
                      ) : isDeletedByAuthor ? (
                        <div className="inline-flex items-center gap-2 rounded-2xl border border-dashed border-line-strong bg-surface-muted/80 px-3.5 py-2.5 text-xs font-medium italic text-ink-muted">
                          <Trash2
                            className="h-3.5 w-3.5 shrink-0"
                            aria-hidden="true"
                          />
                          <span>Tin nhắn đã bị người gửi gỡ bỏ.</span>
                        </div>
                      ) : (
                        <div
                          className={[
                            "overflow-hidden rounded-2xl px-3.5 py-2.5 shadow-xs",
                            isMine
                              ? "rounded-br-sm bg-brand text-on-brand"
                              : "rounded-bl-sm border border-line bg-surface text-ink",
                          ].join(" ")}
                        >
                          {/* Ảnh chat tải kèm Authorization: Bearer (RULE-S02) */}
                          {message.media && (
                            <div
                              className={`w-56 max-w-full sm:w-64 ${
                                message.body ? "mb-2" : ""
                              }`}
                            >
                              <ProtectedMediaImage
                                src={message.media.url}
                                alt={`Ảnh gửi bởi ${senderName}`}
                                requiresAuth={true}
                                aspectClassName="aspect-[4/3]"
                                fallbackText="Ảnh không khả dụng hoặc đang kiểm duyệt"
                                onClick={() =>
                                  setLightboxMedia({
                                    media: message.media!,
                                    senderName,
                                  })
                                }
                                className="border-white/20"
                              />
                            </div>
                          )}

                          {message.body && (
                            <p className="whitespace-pre-wrap break-words text-sm leading-relaxed">
                              {message.body}
                            </p>
                          )}
                        </div>
                      )}

                      {/* Nút nhỏ Báo cáo tin nhắn cho tin của người khác (hook Chặng 5 ReportModal) */}
                      {!isMine && !isDeletedByAuthor && (
                        <button
                          type="button"
                          onClick={() => setReportTargetMessage(message)}
                          aria-label="Báo cáo tin nhắn này"
                          title="Báo cáo tin nhắn"
                          className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-ink-muted/70 opacity-75 transition-all hover:bg-amber-50 hover:text-amber-700 hover:opacity-100 focus:opacity-100"
                        >
                          <Flag className="h-3.5 w-3.5" aria-hidden="true" />
                        </button>
                      )}
                    </div>

                    {/* Thời gian & trạng thái Đã gửi */}
                    <div className="mt-1 flex items-center gap-1.5 px-1 text-[11px] text-ink-muted">
                      <time
                        dateTime={message.createdAt}
                        title={formatDateTime(message.createdAt)}
                      >
                        {formatRelativeTime(message.createdAt)}
                      </time>
                      {showSentStatus && (
                        <span className="inline-flex items-center gap-0.5 font-semibold text-brand">
                          <CheckCheck className="h-3 w-3" aria-hidden="true" />
                          <span>Đã gửi</span>
                        </span>
                      )}
                    </div>
                  </div>
                </div>
              );
            })}

            {/* Danh sách tin nhắn Optimistic UI (Đang gửi -> Lỗi, chạm để thử lại) */}
            {activeOptimisticItems.map((item) => {
              const isFailed = item.deliveryStatus === "failed";
              return (
                <div
                  key={item.localId}
                  className="flex flex-col items-end gap-1"
                >
                  <div
                    className={[
                      "max-w-[84%] overflow-hidden rounded-2xl rounded-br-sm px-3.5 py-2.5 shadow-xs sm:max-w-[72%]",
                      isFailed
                        ? "border border-rose-300 bg-rose-50 text-rose-950"
                        : "bg-brand/80 text-on-brand",
                    ].join(" ")}
                  >
                    {item.localPreviewUrl && (
                      <div
                        className={`relative w-56 max-w-full overflow-hidden rounded-xl border border-white/25 sm:w-64 ${
                          item.body ? "mb-2" : ""
                        }`}
                      >
                        {/* eslint-disable-next-line @next/next/no-img-element */}
                        <img
                          src={item.localPreviewUrl}
                          alt="Ảnh đang gửi"
                          className={`aspect-[4/3] w-full object-cover ${
                            isFailed ? "opacity-80" : "opacity-90"
                          }`}
                        />
                        {!isFailed && (
                          <span className="absolute inset-0 flex items-center justify-center bg-slate-900/25">
                            <Loader2
                              className="h-6 w-6 animate-spin text-white"
                              aria-hidden="true"
                            />
                          </span>
                        )}
                      </div>
                    )}

                    {item.body && (
                      <p className="whitespace-pre-wrap break-words text-sm leading-relaxed">
                        {item.body}
                      </p>
                    )}
                  </div>

                  {/* Nhãn trạng thái gửi / Nút Chạm để thử lại giữ nguyên Idempotency-Key */}
                  {isFailed ? (
                    <div className="flex max-w-[84%] flex-wrap items-center justify-end gap-2 px-1 text-xs sm:max-w-[72%]">
                      <span className="text-right font-medium text-danger">
                        {item.errorMessage ?? "Lỗi gửi tin nhắn"}
                      </span>
                      <button
                        type="button"
                        onClick={() => handleRetryOptimistic(item)}
                        className="inline-flex min-h-7 items-center gap-1 rounded-lg border border-rose-300 bg-white px-2.5 py-1 text-xs font-bold text-rose-800 transition-colors hover:bg-rose-100"
                      >
                        <RotateCcw className="h-3 w-3" aria-hidden="true" />
                        <span>Chạm để thử lại</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => handleDiscardFailedOptimistic(item)}
                        aria-label="Xóa tin nhắn gửi lỗi"
                        title="Xóa tin nhắn lỗi"
                        className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-danger"
                      >
                        <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                      </button>
                    </div>
                  ) : (
                    <span
                      role="status"
                      className="inline-flex items-center gap-1 px-1 text-[11px] font-semibold text-ink-muted"
                    >
                      <Loader2
                        className="h-3 w-3 animate-spin text-brand"
                        aria-hidden="true"
                      />
                      <span>Đang gửi...</span>
                    </span>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Khung soạn & gửi tin nhắn */}
      <div className="border-t border-line bg-surface p-3 sm:p-4">
        {composerError && (
          <div
            role="alert"
            className="mb-2.5 flex items-start justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800"
          >
            <span className="flex items-start gap-1.5">
              <AlertCircle
                className="mt-0.5 h-3.5 w-3.5 shrink-0"
                aria-hidden="true"
              />
              <span>{composerError}</span>
            </span>
            <button
              type="button"
              onClick={() => setComposerError(null)}
              aria-label="Đóng thông báo lỗi"
              className="shrink-0 rounded p-0.5 hover:bg-rose-100"
            >
              <X className="h-3.5 w-3.5" aria-hidden="true" />
            </button>
          </div>
        )}

        {/* Xem trước ảnh đính kèm trước khi gửi */}
        {pendingImage && (
          <div className="mb-2.5 flex items-center gap-3 rounded-xl border border-line bg-surface-muted/50 p-2">
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img
              src={pendingImage.previewUrl}
              alt="Xem trước ảnh sắp gửi"
              className="h-14 w-14 shrink-0 rounded-lg border border-line object-cover"
            />
            <div className="min-w-0 flex-1">
              <p className="truncate text-xs font-bold text-ink">
                {pendingImage.file.name}
              </p>
              <p className="text-[11px] text-ink-muted">
                {formatFileSize(pendingImage.finalBytes)}
                {pendingImage.compressed
                  ? " • Đã tự động nén tối ưu dưới 5MB"
                  : " • Đạt chuẩn an toàn"}
              </p>
            </div>
            <button
              type="button"
              onClick={handleClearPendingImage}
              aria-label="Gỡ ảnh đính kèm"
              className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-rose-50 hover:text-danger"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          </div>
        )}

        <div className="flex items-end gap-2">
          <input
            ref={fileInputRef}
            type="file"
            accept={ALLOWED_IMAGE_ACCEPT}
            onChange={handleSelectImageFile}
            className="hidden"
          />
          <button
            type="button"
            onClick={() => fileInputRef.current?.click()}
            disabled={compressingImage}
            aria-label="Chọn hoặc chụp ảnh để gửi"
            title="Gửi ảnh (JPG, PNG, WebP — tự nén dưới 5MB)"
            className="inline-flex h-11 w-11 shrink-0 items-center justify-center rounded-xl border border-line-strong bg-surface text-brand transition-colors hover:bg-brand-soft disabled:opacity-50"
          >
            {compressingImage ? (
              <Loader2 className="h-5 w-5 animate-spin" aria-hidden="true" />
            ) : (
              <ImagePlus className="h-5 w-5" aria-hidden="true" />
            )}
          </button>

          <div className="relative min-w-0 flex-1">
            <textarea
              rows={1}
              value={draftBody}
              onChange={(e) => {
                setDraftBody(e.target.value);
                if (composerError) setComposerError(null);
              }}
              onKeyDown={handleTextareaKeyDown}
              placeholder="Nhập tin nhắn... (Enter để gửi, Shift+Enter xuống dòng)"
              aria-label="Nội dung tin nhắn"
              className="max-h-32 min-h-11 w-full resize-none rounded-xl border border-line-strong bg-surface-muted/40 px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/80 focus:border-brand focus:bg-surface focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
          </div>

          <button
            type="button"
            onClick={handleSendCurrentDraft}
            disabled={!canSend}
            aria-label="Gửi tin nhắn"
            className="inline-flex h-11 shrink-0 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-50"
          >
            <SendHorizontal className="h-4 w-4" aria-hidden="true" />
            <span className="hidden sm:inline">Gửi</span>
          </button>
        </div>

        <div className="mt-1.5 flex items-center justify-between px-1 text-[11px] text-ink-muted">
          <span>
            Ảnh chat được tự động bảo vệ an toàn &amp; xóa siêu dữ liệu vị trí
            EXIF/GPS.
          </span>
          {draftBody.length > 0 && (
            <span
              className={`shrink-0 font-semibold tabular-nums ${
                isDraftOverLimit ? "text-danger" : ""
              }`}
            >
              {draftBody.length.toLocaleString("vi-VN")}/
              {MAX_MESSAGE_BODY_LENGTH.toLocaleString("vi-VN")}
            </span>
          )}
        </div>
      </div>

      {/* Modal cài đặt Nhóm chat */}
      {conversation.type === "GROUP" && (
        <GroupChatSettingsModal
          open={groupSettingsOpen}
          onClose={() => setGroupSettingsOpen(false)}
          conversation={conversation}
          onConversationUpdated={(updated) => onConversationUpdated?.(updated)}
          onLeftGroup={(convId) => onLeftGroup?.(convId)}
        />
      )}

      {/* Modal Lightbox phóng to ảnh chat (requiresAuth = true) */}
      <Modal
        open={lightboxMedia !== null}
        onClose={() => setLightboxMedia(null)}
        title={
          lightboxMedia ? `Ảnh từ ${lightboxMedia.senderName}` : "Xem ảnh"
        }
        maxWidthClassName="max-w-3xl"
      >
        {lightboxMedia && (
          <ProtectedMediaImage
            src={lightboxMedia.media.url}
            alt={`Ảnh phóng to từ ${lightboxMedia.senderName}`}
            requiresAuth={true}
            aspectClassName="aspect-[16/10]"
            imgClassName="object-contain bg-slate-950/90"
            loading="eager"
          />
        )}
      </Modal>

      {/* Điểm nối sạch cho ReportModal (entityType = "DIRECT_MESSAGE") ở Chặng 5 (P5-05) */}
      <Modal
        open={reportTargetMessage !== null}
        onClose={() => setReportTargetMessage(null)}
        title="Báo cáo tin nhắn vi phạm"
        description="Gửi báo cáo an toàn đến đội ngũ Kiểm duyệt viên người Việt 24/7."
        footer={
          <button
            type="button"
            onClick={() => setReportTargetMessage(null)}
            className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            <Check className="h-4 w-4" aria-hidden="true" />
            <span>Đã hiểu</span>
          </button>
        }
      >
        <div className="space-y-2.5 text-sm text-ink-muted">
          <p>
            Tính năng gửi báo cáo tin nhắn (
            <code className="rounded bg-surface-muted px-1.5 py-0.5 text-xs">
              DIRECT_MESSAGE
            </code>
            ) kèm ngữ cảnh hội thoại tới Kiểm duyệt viên 24/7 sẽ được nối hoàn
            chỉnh vào{" "}
            <strong className="font-semibold text-ink">ReportModal</strong> ở
            Chặng 5.
          </p>
          <p>
            Trong lúc này, nếu người gửi làm phiền bạn, bạn có thể vào trang cá
            nhân của họ để <strong className="text-ink">Chặn</strong> ngay lập
            tức.
          </p>
        </div>
      </Modal>
    </section>
  );
}
