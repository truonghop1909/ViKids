"use client";

import { useCallback, useRef } from "react";
import { generateUuidV4 } from "@/lib/api-client";

export interface UseIdempotencyKeyReturn {
  /** Lấy UUID v4 hiện tại (tự sinh nếu chưa có); giữ nguyên giữa các lần retry cùng 1 thao tác. */
  getKey: () => string;
  /** Xóa khóa hiện tại sau khi gửi thành công hoặc khi người dùng thay đổi nội dung gửi mới. */
  resetKey: () => void;
  /** Sinh ngay một UUID v4 mới và trả về. */
  rotateKey: () => string;
}

/**
 * Giữ nguyên Idempotency-Key (UUID v4) trong suốt chu kỳ retry của cùng một hành động tạo bài,
 * bình luận hoặc gửi tin nhắn để Backend trả Idempotency-Replayed thay vì tạo trùng bản ghi (RULE-S06).
 */
export function useIdempotencyKey(): UseIdempotencyKeyReturn {
  const keyRef = useRef<string | null>(null);

  const getKey = useCallback((): string => {
    if (!keyRef.current) {
      keyRef.current = generateUuidV4();
    }
    return keyRef.current;
  }, []);

  const resetKey = useCallback((): void => {
    keyRef.current = null;
  }, []);

  const rotateKey = useCallback((): string => {
    const nextKey = generateUuidV4();
    keyRef.current = nextKey;
    return nextKey;
  }, []);

  return { getKey, resetKey, rotateKey };
}
