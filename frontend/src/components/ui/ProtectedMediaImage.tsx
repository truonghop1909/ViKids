"use client";

import { useEffect, useState } from "react";
import { ImageOff } from "lucide-react";
import { useAuth } from "@/hooks/useAuth";
import { getStoredAccessToken, resolveApiMediaUrl } from "@/lib/api-client";

export interface ProtectedMediaImageProps {
  /** Đường dẫn ảnh từ PostMediaDto.url (/api/v1/media/{id}) hoặc preset/blob URL. */
  src: string;
  alt: string;
  /**
   * Bật true với ảnh cần gửi Authorization: Bearer (bài nhóm PRIVATE, ảnh chat, ảnh mới upload chưa gắn bài)
   * vì thẻ <img> không thể tự đính kèm Bearer header (RULE-S02).
   */
  requiresAuth?: boolean;
  className?: string;
  imgClassName?: string;
  /** Giữ tỷ lệ khung cố định để tránh nhảy layout (Content Jumping) khi ảnh tải hoặc lỗi. */
  aspectClassName?: string;
  fallbackText?: string;
  onClick?: () => void;
  loading?: "lazy" | "eager";
}

type LoadState = "loading" | "ready" | "unavailable";

function isDirectLocalSource(url: string): boolean {
  return (
    url.startsWith("/presets/") ||
    url.startsWith("blob:") ||
    url.startsWith("data:")
  );
}

/**
 * Hiển thị ảnh từ endpoint bảo vệ GET /api/v1/media/{id}.
 * Tự fetch kèm Authorization: Bearer khi requiresAuth = true, quản lý vòng đời URL.createObjectURL / revokeObjectURL
 * và xử lý gọn trạng thái 403/404 mà không vỡ bố cục.
 */
export function ProtectedMediaImage({
  src,
  alt,
  requiresAuth = false,
  className = "",
  imgClassName = "",
  aspectClassName = "aspect-[4/3]",
  fallbackText = "Ảnh hiện không khả dụng",
  onClick,
  loading = "lazy",
}: ProtectedMediaImageProps) {
  const { token } = useAuth();
  const resolvedUrl = resolveApiMediaUrl(src);
  const directLocal = isDirectLocalSource(src);
  const shouldFetchWithAuth = Boolean(requiresAuth && resolvedUrl && !directLocal);

  const [displayUrl, setDisplayUrl] = useState<string | null>(
    shouldFetchWithAuth ? null : resolvedUrl
  );
  const [loadState, setLoadState] = useState<LoadState>(
    !resolvedUrl ? "unavailable" : shouldFetchWithAuth ? "loading" : "ready"
  );

  useEffect(() => {
    if (!resolvedUrl) {
      setDisplayUrl(null);
      setLoadState("unavailable");
      return;
    }

    if (!shouldFetchWithAuth) {
      setDisplayUrl(resolvedUrl);
      setLoadState("ready");
      return;
    }

    const controller = new AbortController();
    let cancelled = false;
    let activeObjectUrl: string | null = null;

    setDisplayUrl(null);
    setLoadState("loading");

    const bearerToken = token ?? getStoredAccessToken();
    const headers = new Headers();
    if (bearerToken) {
      headers.set("Authorization", `Bearer ${bearerToken}`);
    }

    (async () => {
      try {
        // Dùng cache: "no-cache" để trình duyệt luôn xác thực ETag theo Cache-Control: private, must-revalidate (RULE-S05)
        const response = await fetch(resolvedUrl, {
          method: "GET",
          headers,
          signal: controller.signal,
          cache: "no-cache",
        });

        if (!response.ok) {
          if (!cancelled) {
            setDisplayUrl(null);
            setLoadState("unavailable");
          }
          return;
        }

        const blob = await response.blob();
        if (cancelled) {
          return;
        }

        const objectUrl = URL.createObjectURL(blob);
        activeObjectUrl = objectUrl;
        setDisplayUrl(objectUrl);
        setLoadState("ready");
      } catch (err) {
        if (
          cancelled ||
          (err instanceof DOMException && err.name === "AbortError")
        ) {
          return;
        }
        setDisplayUrl(null);
        setLoadState("unavailable");
      }
    })();

    return () => {
      cancelled = true;
      controller.abort();
      if (activeObjectUrl) {
        URL.revokeObjectURL(activeObjectUrl);
      }
    };
  }, [resolvedUrl, shouldFetchWithAuth, token]);

  const containerClasses = [
    "relative w-full overflow-hidden rounded-xl border border-line bg-surface-muted",
    aspectClassName,
    className,
  ]
    .filter(Boolean)
    .join(" ");

  if (loadState === "loading") {
    return (
      <div
        role="status"
        aria-label="Đang tải ảnh"
        className={containerClasses}
      >
        <div className="h-full w-full animate-pulse bg-surface-muted" />
      </div>
    );
  }

  if (loadState === "unavailable" || !displayUrl) {
    return (
      <div
        role="img"
        aria-label={fallbackText}
        className={`${containerClasses} flex flex-col items-center justify-center gap-1.5 px-3 text-center text-ink-muted`}
      >
        <ImageOff className="h-6 w-6 shrink-0 text-ink-muted/70" aria-hidden="true" />
        <span className="text-xs font-medium">{fallbackText}</span>
      </div>
    );
  }

  const imageElement = (
    // eslint-disable-next-line @next/next/no-img-element
    <img
      src={displayUrl}
      alt={alt}
      loading={loading}
      onError={() => {
        setDisplayUrl(null);
        setLoadState("unavailable");
      }}
      className={[
        "h-full w-full object-cover transition-transform duration-200",
        onClick ? "group-hover:scale-[1.02]" : "",
        imgClassName,
      ]
        .filter(Boolean)
        .join(" ")}
    />
  );

  if (onClick) {
    return (
      <button
        type="button"
        onClick={onClick}
        aria-label={`Xem lớn ảnh: ${alt}`}
        className={`${containerClasses} group block text-left focus-visible:outline-2 focus-visible:outline-offset-2`}
      >
        {imageElement}
      </button>
    );
  }

  return <div className={containerClasses}>{imageElement}</div>;
}
