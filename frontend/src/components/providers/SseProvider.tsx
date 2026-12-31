"use client";

import {
  createContext,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useAuth } from "@/hooks/useAuth";
import { isApiError } from "@/lib/api-client";
import { eventsApi } from "@/lib/endpoints";
import type {
  ConnectedSseEvent,
  DmMessageReceivedEvent,
  HeartbeatSseEvent,
  ModerationUpdatedEvent,
  QueueItemAssignedEvent,
  QueueItemUpdatedEvent,
  SseConnectionStatus,
} from "@/lib/types/events";

export interface SseEventHandlers {
  onConnected?: (event: ConnectedSseEvent) => void;
  onHeartbeat?: (event: HeartbeatSseEvent) => void;
  onModerationUpdated?: (event: ModerationUpdatedEvent) => void;
  onDmMessageReceived?: (event: DmMessageReceivedEvent) => void;
  onQueueItemUpdated?: (event: QueueItemUpdatedEvent) => void;
  onQueueItemAssigned?: (event: QueueItemAssignedEvent) => void;
}

export interface SseContextValue {
  status: SseConnectionStatus;
  lastConnectedAt: string | null;
  lastHeartbeatAt: string | null;
  reconnectAttempt: number;
  subscribe: (handlersRef: { current: SseEventHandlers }) => () => void;
}

export const SseContext = createContext<SseContextValue | null>(null);

const BASE_BACKOFF_MS = 1_000;
const MAX_BACKOFF_MS = 30_000;
const MAX_RETRY_AFTER_MS = 5 * 60_000; // Trần an toàn 5 phút cho Retry-After từ Backend
const MAX_EXPONENT = 5; // 1s -> 2s -> 4s -> 8s -> 16s -> 30s (capped)

function computeBackoffDelayMs(attempt: number, minDelayMs = 0): number {
  const safeAttempt = Math.max(0, Math.min(attempt, MAX_EXPONENT));
  const exponential = Math.min(
    MAX_BACKOFF_MS,
    BASE_BACKOFF_MS * Math.pow(2, safeAttempt)
  );
  // Jitter nhẹ ±15% để tránh thundering herd khi nhiều tab/client cùng nối lại sau restart
  const jitterFactor = 0.85 + Math.random() * 0.3;
  const jittered = Math.round(exponential * jitterFactor);
  return Math.max(minDelayMs, Math.min(MAX_BACKOFF_MS, jittered));
}

function parseJsonPayload<T>(raw: string): T | null {
  if (!raw || typeof raw !== "string") {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(raw);
    if (parsed && typeof parsed === "object") {
      return parsed as T;
    }
    return null;
  } catch {
    return null;
  }
}

/**
 * Quản lý duy nhất 1 kết nối SSE (EventSource) trên mỗi tab trình duyệt (RULE-S04):
 * - Chỉ kết nối khi có accessToken hợp lệ và user.status === "ACTIVE".
 * - Xin one-time ticket qua POST /api/v1/events/ticket rồi mở GET /api/v1/events/stream?ticket=... (tuyệt đối không gắn JWT trên URL).
 * - Tự đóng EventSource cũ ngay khi lỗi và nối lại bằng Exponential Backoff (1s..30s + jitter) với ticket MỚI mỗi lần.
 * - Dừng reconnect & dọn sạch tài nguyên ngay khi logout, đổi phiên, bị 401/403 hoặc unmount.
 */
export function SseProvider({ children }: { children: ReactNode }) {
  const { token, user, isAuthenticated, isLoading } = useAuth();

  const [status, setStatus] = useState<SseConnectionStatus>("idle");
  const [lastConnectedAt, setLastConnectedAt] = useState<string | null>(null);
  const [lastHeartbeatAt, setLastHeartbeatAt] = useState<string | null>(null);
  const [reconnectAttempt, setReconnectAttempt] = useState<number>(0);

  const subscribersRef = useRef<Set<{ current: SseEventHandlers }>>(new Set());
  const eventSourceRef = useRef<EventSource | null>(null);
  const reconnectTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const ticketAbortRef = useRef<AbortController | null>(null);
  const sessionGenRef = useRef<number>(0);
  const attemptRef = useRef<number>(0);

  const subscribe = useCallback(
    (handlersRef: { current: SseEventHandlers }): (() => void) => {
      subscribersRef.current.add(handlersRef);
      return () => {
        subscribersRef.current.delete(handlersRef);
      };
    },
    []
  );

  const dispatchToSubscribers = useCallback(
    <K extends keyof SseEventHandlers>(
      handlerKey: K,
      payload: Parameters<NonNullable<SseEventHandlers[K]>>[0]
    ) => {
      subscribersRef.current.forEach((subRef) => {
        const fn = subRef.current[handlerKey];
        if (typeof fn === "function") {
          try {
            (fn as (arg: typeof payload) => void)(payload);
          } catch {
            // Cô lập lỗi từng subscriber để không làm gián đoạn luồng SSE chung
          }
        }
      });
    },
    []
  );

  const canConnect =
    !isLoading &&
    isAuthenticated &&
    Boolean(token) &&
    user !== null &&
    user.status === "ACTIVE";

  const activeUserId = user?.id ?? null;
  const activeUserRole = user?.role ?? null;
  const activeUserStatus = user?.status ?? null;

  useEffect(() => {
    const gen = ++sessionGenRef.current;
    let disposed = false;

    function clearPendingTimer() {
      if (reconnectTimerRef.current !== null) {
        clearTimeout(reconnectTimerRef.current);
        reconnectTimerRef.current = null;
      }
    }

    function closeActiveSource() {
      if (eventSourceRef.current) {
        eventSourceRef.current.close();
        eventSourceRef.current = null;
      }
    }

    function abortPendingTicket() {
      if (ticketAbortRef.current) {
        ticketAbortRef.current.abort();
        ticketAbortRef.current = null;
      }
    }

    function cleanupConnection() {
      clearPendingTimer();
      abortPendingTicket();
      closeActiveSource();
    }

    if (!canConnect || !token || typeof EventSource === "undefined") {
      cleanupConnection();
      attemptRef.current = 0;
      setReconnectAttempt(0);
      setLastConnectedAt(null);
      setLastHeartbeatAt(null);
      setStatus("idle");
      return () => {
        disposed = true;
        cleanupConnection();
      };
    }

    const activeToken = token;

    function isStillCurrent(): boolean {
      return !disposed && sessionGenRef.current === gen;
    }

    function scheduleReconnect(minDelayMs = 0) {
      if (!isStillCurrent()) {
        return;
      }
      clearPendingTimer();
      const attempt = attemptRef.current;
      attemptRef.current = attempt + 1;
      setReconnectAttempt(attempt + 1);
      setStatus("reconnecting");

      const delayMs = computeBackoffDelayMs(attempt, minDelayMs);
      reconnectTimerRef.current = setTimeout(() => {
        reconnectTimerRef.current = null;
        if (isStillCurrent()) {
          void openStreamWithFreshTicket();
        }
      }, delayMs);
    }

    async function openStreamWithFreshTicket() {
      if (!isStillCurrent()) {
        return;
      }

      clearPendingTimer();
      abortPendingTicket();
      closeActiveSource();

      setStatus(attemptRef.current > 0 ? "reconnecting" : "connecting");

      const abortController = new AbortController();
      ticketAbortRef.current = abortController;

      let ticket: string;
      try {
        const res = await eventsApi.issueTicket({
          signal: abortController.signal,
          token: activeToken,
        });
        if (!isStillCurrent()) {
          return;
        }
        ticket = res.ticket;
      } catch (err) {
        if (
          !isStillCurrent() ||
          (err instanceof DOMException && err.name === "AbortError")
        ) {
          return;
        }

        if (isApiError(err)) {
          // Bị 401/403 (JWT thu hồi, hết hạn, đổi vai trò hoặc SUSPENDED) -> dừng reconnect ngay lập tức
          if (err.status === 401 || err.status === 403) {
            cleanupConnection();
            setStatus("disconnected");
            return;
          }
          // Bị 429 (vượt giới hạn kết nối/rate limit) -> tôn trọng Retry-After từ Backend (trần an toàn 5 phút)
          if (err.status === 429) {
            const retryMs =
              err.retryAfterSeconds !== null && err.retryAfterSeconds > 0
                ? Math.min(MAX_RETRY_AFTER_MS, err.retryAfterSeconds * 1000)
                : MAX_BACKOFF_MS;
            scheduleReconnect(retryMs);
            return;
          }
        }

        scheduleReconnect();
        return;
      } finally {
        if (ticketAbortRef.current === abortController) {
          ticketAbortRef.current = null;
        }
      }

      if (!isStillCurrent()) {
        return;
      }

      const streamUrl = eventsApi.getStreamUrl(ticket);
      const source = new EventSource(streamUrl);
      eventSourceRef.current = source;

      source.onopen = () => {
        if (!isStillCurrent() || eventSourceRef.current !== source) {
          source.close();
          return;
        }
        attemptRef.current = 0;
        setReconnectAttempt(0);
        setStatus("connected");
      };

      source.addEventListener("connected", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<ConnectedSseEvent>(messageEvent.data);
        attemptRef.current = 0;
        setReconnectAttempt(0);
        setStatus("connected");
        const connectedAt = payload?.connectedAt ?? new Date().toISOString();
        setLastConnectedAt(connectedAt);
        dispatchToSubscribers("onConnected", { connectedAt });
      });

      source.addEventListener("heartbeat", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<HeartbeatSseEvent>(messageEvent.data);
        const timestamp = payload?.timestamp ?? new Date().toISOString();
        setLastHeartbeatAt(timestamp);
        dispatchToSubscribers("onHeartbeat", { timestamp });
      });

      source.addEventListener("moderation.updated", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<ModerationUpdatedEvent>(
          messageEvent.data
        );
        if (payload && payload.entityId && payload.entityType) {
          dispatchToSubscribers("onModerationUpdated", payload);
        }
      });

      source.addEventListener("dm.message_received", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<DmMessageReceivedEvent>(
          messageEvent.data
        );
        if (payload && payload.id && payload.conversationId) {
          dispatchToSubscribers("onDmMessageReceived", payload);
        }
      });

      source.addEventListener("queue.item_updated", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<QueueItemUpdatedEvent>(
          messageEvent.data
        );
        if (payload && payload.entityType) {
          dispatchToSubscribers("onQueueItemUpdated", payload);
        }
      });

      source.addEventListener("queue.item_assigned", (rawEvent: Event) => {
        if (!isStillCurrent() || eventSourceRef.current !== source) return;
        const messageEvent = rawEvent as MessageEvent<string>;
        const payload = parseJsonPayload<QueueItemAssignedEvent>(
          messageEvent.data
        );
        if (payload && payload.entityId && payload.entityType) {
          dispatchToSubscribers("onQueueItemAssigned", payload);
        }
      });

      source.onerror = () => {
        // Bắt buộc đóng EventSource ngay để trình duyệt KHÔNG tự reconnect bằng one-time ticket đã tiêu thụ (sẽ bị 401)
        if (eventSourceRef.current === source) {
          source.close();
          eventSourceRef.current = null;
        } else {
          source.close();
          return;
        }

        if (!isStillCurrent()) {
          return;
        }

        scheduleReconnect();
      };
    }

    const handleOnline = () => {
      if (!isStillCurrent()) return;
      if (eventSourceRef.current === null && reconnectTimerRef.current !== null) {
        clearPendingTimer();
        attemptRef.current = 0;
        setReconnectAttempt(0);
        reconnectTimerRef.current = setTimeout(() => {
          reconnectTimerRef.current = null;
          if (isStillCurrent()) {
            void openStreamWithFreshTicket();
          }
        }, 300);
      }
    };

    window.addEventListener("online", handleOnline);
    void openStreamWithFreshTicket();

    return () => {
      disposed = true;
      window.removeEventListener("online", handleOnline);
      cleanupConnection();
    };
  }, [
    canConnect,
    token,
    activeUserId,
    activeUserRole,
    activeUserStatus,
    dispatchToSubscribers,
  ]);

  const value = useMemo<SseContextValue>(
    () => ({
      status,
      lastConnectedAt,
      lastHeartbeatAt,
      reconnectAttempt,
      subscribe,
    }),
    [status, lastConnectedAt, lastHeartbeatAt, reconnectAttempt, subscribe]
  );

  return <SseContext.Provider value={value}>{children}</SseContext.Provider>;
}
