"use client";

import { useContext, useEffect, useRef } from "react";
import {
  SseContext,
  type SseEventHandlers,
} from "@/components/providers/SseProvider";
import type { SseConnectionStatus } from "@/lib/types/events";

export type { SseEventHandlers };

export interface UseSseEventsResult {
  status: SseConnectionStatus;
  lastConnectedAt: string | null;
  lastHeartbeatAt: string | null;
  reconnectAttempt: number;
}

/**
 * Hook đăng ký lắng nghe các sự kiện Realtime SSE từ kết nối dùng chung duy nhất của SseProvider (1 kết nối/tab).
 * Lưu handlers qua ref để thay đổi callback inline không gây đóng/mở lại EventSource.
 */
export function useSseEvents(
  handlers: SseEventHandlers = {}
): UseSseEventsResult {
  const context = useContext(SseContext);
  const handlersRef = useRef<SseEventHandlers>(handlers);
  handlersRef.current = handlers;

  const subscribe = context?.subscribe;

  useEffect(() => {
    if (!subscribe) {
      return;
    }
    return subscribe(handlersRef);
  }, [subscribe]);

  return {
    status: context?.status ?? "idle",
    lastConnectedAt: context?.lastConnectedAt ?? null,
    lastHeartbeatAt: context?.lastHeartbeatAt ?? null,
    reconnectAttempt: context?.reconnectAttempt ?? 0,
  };
}
