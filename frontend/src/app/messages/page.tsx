"use client";

import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { MessageCircle } from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { EmptyState } from "@/components/ui/EmptyState";
import { ChatWindow } from "@/features/chat/ChatWindow";
import { ConversationList } from "@/features/chat/ConversationList";
import { CreateGroupChatModal } from "@/features/chat/CreateGroupChatModal";
import { useAuth } from "@/hooks/useAuth";
import { useSseEvents } from "@/hooks/useSseEvents";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { chatApi } from "@/lib/endpoints";
import type { PageResponse } from "@/lib/types/auth";
import type {
  ConversationResponse,
  DirectMessageResponse,
} from "@/lib/types/social";
import {
  emitUnreadMessagesCount,
  emitUnreadMessagesDelta,
  setActiveChatConversationId,
  sumConversationUnreadCounts,
} from "@/lib/unread-messages";

const CONVERSATIONS_PAGE_SIZE = 20;

function MessagesWorkspace() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const { user } = useAuth();
  const queryConversationId = searchParams.get("conversationId");

  const [page, setPage] = useState(1);
  const [conversationsPage, setConversationsPage] =
    useState<PageResponse<ConversationResponse> | null>(null);
  const [loadingList, setLoadingList] = useState(true);
  const [listError, setListError] = useState<string | null>(null);

  const [selectedConversationId, setSelectedConversationId] = useState<
    string | null
  >(queryConversationId);
  // Trên mobile: ẩn danh sách khi đang mở phòng chat, bấm Quay lại để về danh sách
  const [mobileShowChat, setMobileShowChat] = useState<boolean>(
    Boolean(queryConversationId)
  );
  const [isDesktopViewport, setIsDesktopViewport] = useState<boolean>(true);
  const [createGroupOpen, setCreateGroupOpen] = useState(false);

  const seenSseMessageIdsRef = useRef<Set<string>>(new Set());

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") {
      return;
    }
    const mq = window.matchMedia("(min-width: 1024px)");
    const syncViewport = () => setIsDesktopViewport(mq.matches);
    syncViewport();
    mq.addEventListener("change", syncViewport);
    return () => {
      mq.removeEventListener("change", syncViewport);
    };
  }, []);

  const loadConversations = useCallback(
    async (pageNum: number, options: { silent?: boolean } = {}) => {
      if (!options.silent) {
        setLoadingList(true);
        setListError(null);
      }
      try {
        const res = await chatApi.listConversations({
          page: pageNum,
          size: CONVERSATIONS_PAGE_SIZE,
        });
        setConversationsPage(res);
        if (pageNum === 1) {
          emitUnreadMessagesCount(sumConversationUnreadCounts(res.items));
        }
      } catch (err) {
        if (!options.silent) {
          setListError(
            getFriendlyErrorMessage(
              err,
              "Không thể tải danh sách cuộc trò chuyện lúc này."
            )
          );
        }
      } finally {
        if (!options.silent) {
          setLoadingList(false);
        }
      }
    },
    []
  );

  useEffect(() => {
    void loadConversations(page);
  }, [page, loadConversations]);

  // Đồng bộ lựa chọn hội thoại từ ?conversationId= trên URL
  useEffect(() => {
    if (queryConversationId) {
      setSelectedConversationId(queryConversationId);
      setMobileShowChat(true);
    }
  }, [queryConversationId]);

  const conversations = useMemo(
    () => conversationsPage?.items ?? [],
    [conversationsPage]
  );
  const conversationsRef = useRef<ConversationResponse[]>(conversations);
  conversationsRef.current = conversations;

  // Nếu chưa chọn phòng nào trên Desktop mà danh sách đã tải xong -> tự chọn phòng đầu tiên cho mượt
  useEffect(() => {
    if (!selectedConversationId && conversations.length > 0) {
      setSelectedConversationId(conversations[0].id);
    }
  }, [selectedConversationId, conversations]);

  const selectedConversation = useMemo(
    () =>
      conversations.find((c) => c.id === selectedConversationId) ?? null,
    [conversations, selectedConversationId]
  );

  // Không giữ mobileShowChat = true nếu danh sách đã tải xong mà không tìm thấy hội thoại (tránh kẹt màn hình Mobile khi deep-link ?conversationId= ở trang sau)
  useEffect(() => {
    if (!loadingList && mobileShowChat && selectedConversation === null) {
      setMobileShowChat(false);
    }
  }, [loadingList, mobileShowChat, selectedConversation]);

  const showMobileChatPane = mobileShowChat && selectedConversation !== null;
  const activelyViewedConversationId =
    selectedConversation && (isDesktopViewport || showMobileChatPane)
      ? selectedConversation.id
      : null;
  const activelyViewedConversationIdRef = useRef<string | null>(
    activelyViewedConversationId
  );
  activelyViewedConversationIdRef.current = activelyViewedConversationId;

  // Đồng bộ phòng chat đang hiển thị thực tế để Navbar không cộng nhầm unreadCount của chính phòng đang mở
  useEffect(() => {
    setActiveChatConversationId(activelyViewedConversationId);
    return () => {
      setActiveChatConversationId(null);
    };
  }, [activelyViewedConversationId]);

  // Đồng bộ realtime danh sách hội thoại (lastMessagePreview, sắp xếp mới nhất, unreadCount & moderation.updated) (P3-07)
  useSseEvents({
    onDmMessageReceived: (event) => {
      if (seenSseMessageIdsRef.current.has(event.id)) {
        return;
      }
      seenSseMessageIdsRef.current.add(event.id);
      if (seenSseMessageIdsRef.current.size > 200) {
        const oldest = seenSseMessageIdsRef.current.values().next().value;
        if (oldest) {
          seenSseMessageIdsRef.current.delete(oldest);
        }
      }

      const isCurrentlyViewing =
        activelyViewedConversationIdRef.current === event.conversationId;
      const isFromOther = Boolean(user?.id && event.sender.id !== user.id);
      const existsInCurrentList = conversationsRef.current.some(
        (item) => item.id === event.conversationId
      );

      if (!existsInCurrentList) {
        // Phòng chat mới chưa có trên trang 1 -> tải nền trang 1 để hiển thị ngay
        if (page === 1) {
          void loadConversations(1, { silent: true });
        }
        return;
      }

      setConversationsPage((prev) => {
        if (!prev) return prev;
        const target = prev.items.find(
          (item) => item.id === event.conversationId
        );
        if (!target) return prev;

        const updatedConv: ConversationResponse = {
          ...target,
          unreadCount:
            !isCurrentlyViewing && isFromOther
              ? target.unreadCount + 1
              : target.unreadCount,
          lastMessageAt: event.createdAt,
          lastMessagePreview: {
            id: event.id,
            senderId: event.sender.id,
            sender: event.sender,
            body: event.body,
            hasMedia: event.media !== null,
            visibilityStatus: event.visibilityStatus,
            createdAt: event.createdAt,
          },
        };
        const rest = prev.items.filter(
          (item) => item.id !== event.conversationId
        );
        return {
          ...prev,
          items: [updatedConv, ...rest],
        };
      });
    },
    onModerationUpdated: (event) => {
      if (event.entityType !== "DIRECT_MESSAGE" || !event.conversationId) {
        return;
      }
      setConversationsPage((prev) => {
        if (!prev) return prev;
        let changed = false;
        const nextItems = prev.items.map((conv) => {
          if (
            conv.id !== event.conversationId ||
            !conv.lastMessagePreview ||
            conv.lastMessagePreview.id !== event.entityId
          ) {
            return conv;
          }
          changed = true;
          return {
            ...conv,
            lastMessagePreview: {
              ...conv.lastMessagePreview,
              visibilityStatus: event.visibilityStatus,
            },
          };
        });
        return changed ? { ...prev, items: nextItems } : prev;
      });
    },
  });

  const handleSelectConversation = useCallback(
    (conversation: ConversationResponse) => {
      setSelectedConversationId(conversation.id);
      setMobileShowChat(true);
      router.replace(
        `/messages?conversationId=${encodeURIComponent(conversation.id)}`,
        { scroll: false }
      );
    },
    [router]
  );

  const handleConversationCreated = useCallback(
    (created: ConversationResponse) => {
      setConversationsPage((prev) => {
        if (!prev) {
          return {
            items: [created],
            page: 1,
            size: CONVERSATIONS_PAGE_SIZE,
            totalItems: 1,
            totalPages: 1,
            hasNext: false,
          };
        }
        const exists = prev.items.some((item) => item.id === created.id);
        const nextItems = exists
          ? [created, ...prev.items.filter((item) => item.id !== created.id)]
          : [created, ...prev.items];
        return {
          ...prev,
          items: nextItems,
          totalItems: exists ? prev.totalItems : prev.totalItems + 1,
        };
      });
      handleSelectConversation(created);
    },
    [handleSelectConversation]
  );

  const handleConversationMarkedRead = useCallback((conversationId: string) => {
    const current = conversationsRef.current.find(
      (item) => item.id === conversationId
    );
    const clearedUnread = current?.unreadCount ?? 0;

    setConversationsPage((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        items: prev.items.map((item) =>
          item.id === conversationId ? { ...item, unreadCount: 0 } : item
        ),
      };
    });

    if (clearedUnread > 0) {
      emitUnreadMessagesDelta(-clearedUnread);
    }
  }, []);

  const handleMessageSent = useCallback((sent: DirectMessageResponse) => {
    setConversationsPage((prev) => {
      if (!prev) return prev;
      const target = prev.items.find((item) => item.id === sent.conversationId);
      if (!target) return prev;

      const updatedConv: ConversationResponse = {
        ...target,
        lastMessageAt: sent.createdAt,
        lastMessagePreview: {
          id: sent.id,
          senderId: sent.senderId,
          sender: sent.sender,
          body: sent.body,
          hasMedia: sent.media !== null,
          visibilityStatus: sent.visibilityStatus,
          createdAt: sent.createdAt,
        },
      };
      const rest = prev.items.filter((item) => item.id !== sent.conversationId);
      return {
        ...prev,
        items: [updatedConv, ...rest],
      };
    });
  }, []);

  const handleConversationUpdated = useCallback(
    (updated: ConversationResponse) => {
      setConversationsPage((prev) => {
        if (!prev) return prev;
        return {
          ...prev,
          items: prev.items.map((item) =>
            item.id === updated.id ? updated : item
          ),
        };
      });
    },
    []
  );

  const handleLeftGroup = useCallback(
    (conversationId: string) => {
      const currentItems = conversationsRef.current;
      const removed = currentItems.find((item) => item.id === conversationId);
      const removedUnread = removed?.unreadCount ?? 0;
      const remainingFirstId =
        currentItems.find((item) => item.id !== conversationId)?.id ?? null;

      setConversationsPage((prev) => {
        if (!prev) return prev;
        const nextItems = prev.items.filter(
          (item) => item.id !== conversationId
        );
        return {
          ...prev,
          items: nextItems,
          totalItems: Math.max(0, prev.totalItems - 1),
        };
      });

      if (removedUnread > 0) {
        emitUnreadMessagesDelta(-removedUnread);
      }

      setSelectedConversationId(remainingFirstId);
      setMobileShowChat(false);
      router.replace(
        remainingFirstId
          ? `/messages?conversationId=${encodeURIComponent(remainingFirstId)}`
          : "/messages",
        { scroll: false }
      );
    },
    [router]
  );

  return (
    <main className="mx-auto w-full max-w-6xl px-3 py-4 sm:px-6 sm:py-6">
      <div className="grid h-[calc(100vh-9.5rem)] min-h-[32rem] grid-cols-1 gap-4 lg:grid-cols-12">
        {/* Cột trái: Danh sách hội thoại */}
        <div
          className={`min-h-0 lg:col-span-4 lg:block ${
            showMobileChatPane ? "hidden" : "block"
          }`}
        >
          <ConversationList
            conversations={conversations}
            selectedConversationId={selectedConversationId}
            loading={loadingList}
            error={listError}
            page={conversationsPage?.page ?? page}
            totalPages={conversationsPage?.totalPages ?? 1}
            totalItems={conversationsPage?.totalItems ?? 0}
            hasNext={conversationsPage?.hasNext ?? false}
            onSelectConversation={handleSelectConversation}
            onPageChange={setPage}
            onRetry={() => void loadConversations(page)}
            onOpenCreateGroup={() => setCreateGroupOpen(true)}
            onConversationCreated={handleConversationCreated}
          />
        </div>

        {/* Cột phải: Cửa sổ chat */}
        <div
          className={`min-h-0 lg:col-span-8 lg:block ${
            showMobileChatPane ? "block" : "hidden"
          }`}
        >
          {selectedConversation ? (
            <ChatWindow
              conversation={selectedConversation}
              isChatVisible={
                activelyViewedConversationId === selectedConversation.id
              }
              onBackMobile={() => setMobileShowChat(false)}
              onConversationMarkedRead={handleConversationMarkedRead}
              onMessageSent={handleMessageSent}
              onConversationUpdated={handleConversationUpdated}
              onLeftGroup={handleLeftGroup}
            />
          ) : (
            <div className="flex h-full items-center justify-center rounded-2xl border border-line bg-surface p-6 shadow-card">
              <EmptyState
                title="Chọn một cuộc trò chuyện"
                description="Chọn bạn bè hoặc nhóm chat bên trái để xem lịch sử tin nhắn, hoặc tạo nhóm chat mới."
                icon={<MessageCircle className="h-6 w-6" />}
                action={
                  <button
                    type="button"
                    onClick={() => setMobileShowChat(false)}
                    className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-4 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover lg:hidden"
                  >
                    Xem danh sách hội thoại
                  </button>
                }
                className="border-none"
              />
            </div>
          )}
        </div>
      </div>

      <CreateGroupChatModal
        open={createGroupOpen}
        onClose={() => setCreateGroupOpen(false)}
        onCreated={handleConversationCreated}
      />
    </main>
  );
}

export default function MessagesPage() {
  return (
    <RoleGuard allowedRoles={["USER"]}>
      <Suspense
        fallback={
          <main className="mx-auto w-full max-w-6xl px-4 py-6 sm:px-6">
            <div
              role="status"
              aria-label="Đang tải trang tin nhắn"
              className="h-[32rem] animate-pulse rounded-2xl border border-line bg-surface shadow-card"
            />
          </main>
        }
      >
        <MessagesWorkspace />
      </Suspense>
    </RoleGuard>
  );
}
