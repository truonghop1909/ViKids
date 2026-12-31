/**
 * Cơ chế đồng bộ nhẹ số tin nhắn chưa đọc giữa trang /messages và Navbar (chỉ dành cho vai trò USER).
 * Dùng CustomEvent trình duyệt để tránh tạo vòng lặp polling thừa; Chặng 3 sẽ bắn cùng event này khi nhận SSE dm.message_received.
 */

export const UNREAD_MESSAGES_EVENT = "vikids:unread-updated";

let activeChatConversationId: string | null = null;

/**
 * Ghi nhận phòng chat đang thực sự hiển thị trước mắt người dùng (desktop hoặc mobile chat pane đang mở)
 * để Navbar không cộng nhầm unreadCount khi nhận SSE dm.message_received của chính phòng đang xem.
 */
export function setActiveChatConversationId(
  conversationId: string | null
): void {
  activeChatConversationId = conversationId;
}

export function getActiveChatConversationId(): string | null {
  return activeChatConversationId;
}

export type UnreadMessagesEventDetail =
  | { type: "set"; count: number }
  | { type: "delta"; delta: number }
  | { type: "refresh" };

export function emitUnreadMessagesCount(count: number): void {
  if (typeof window === "undefined") return;
  const safeCount = Math.max(0, Math.floor(count));
  window.dispatchEvent(
    new CustomEvent<UnreadMessagesEventDetail>(UNREAD_MESSAGES_EVENT, {
      detail: { type: "set", count: safeCount },
    })
  );
}

export function emitUnreadMessagesDelta(delta: number): void {
  if (typeof window === "undefined" || delta === 0) return;
  window.dispatchEvent(
    new CustomEvent<UnreadMessagesEventDetail>(UNREAD_MESSAGES_EVENT, {
      detail: { type: "delta", delta: Math.trunc(delta) },
    })
  );
}

export function emitUnreadMessagesRefresh(): void {
  if (typeof window === "undefined") return;
  window.dispatchEvent(
    new CustomEvent<UnreadMessagesEventDetail>(UNREAD_MESSAGES_EVENT, {
      detail: { type: "refresh" },
    })
  );
}

export function subscribeUnreadMessages(
  listener: (detail: UnreadMessagesEventDetail) => void
): () => void {
  if (typeof window === "undefined") {
    return () => {};
  }

  const handler = (event: Event) => {
    const customEvent = event as CustomEvent<UnreadMessagesEventDetail>;
    if (customEvent.detail) {
      listener(customEvent.detail);
    }
  };

  window.addEventListener(UNREAD_MESSAGES_EVENT, handler);
  return () => {
    window.removeEventListener(UNREAD_MESSAGES_EVENT, handler);
  };
}

export function sumConversationUnreadCounts(
  items: ReadonlyArray<{ unreadCount: number }>
): number {
  return items.reduce(
    (sum, item) => sum + Math.max(0, Number(item.unreadCount) || 0),
    0
  );
}
