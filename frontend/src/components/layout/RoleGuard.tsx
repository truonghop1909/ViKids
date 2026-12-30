"use client";

import { useEffect, type ReactNode } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { ArrowRight, Lock, ShieldAlert } from "lucide-react";
import { useAuth } from "@/hooks/useAuth";
import { formatRoleLabel } from "@/lib/formatters";
import type { Role } from "@/lib/types/auth";

export interface RoleGuardProps {
  /** Danh sách vai trò được phép truy cập (Strict Role Separation — không kế thừa quyền giữa USER / MODERATOR / ADMIN). */
  allowedRoles: readonly Role[];
  /** Cho phép khách chưa đăng nhập truy cập các trang đọc công khai (MODERATOR & ADMIN vẫn tự điều hướng về khu vực riêng). */
  allowGuest?: boolean;
  children: ReactNode;
  fallbackTitle?: string;
}

const DUMMY_ORIGIN = "https://vikids.invalid";
const CONTROL_OR_BACKSLASH_REGEX = /[\u0000-\u001F\u007F\\]/;

/**
 * Chống Open Redirect: chỉ chấp nhận đường dẫn nội bộ cùng origin sau khi chuẩn hóa WHATWG URL
 * và loại bỏ ký tự điều khiển ASCII, dấu gạch chéo ngược, dot-segments bị mã hóa và các tuyến /login, /register.
 */
export function sanitizeNextPath(
  rawPath: string | null | undefined
): string | null {
  if (!rawPath) {
    return null;
  }
  if (CONTROL_OR_BACKSLASH_REGEX.test(rawPath)) {
    return null;
  }

  const trimmed = rawPath.trim();
  if (!trimmed.startsWith("/") || trimmed.startsWith("//")) {
    return null;
  }

  let parsed: URL;
  try {
    parsed = new URL(trimmed, DUMMY_ORIGIN);
  } catch {
    return null;
  }

  if (parsed.origin !== DUMMY_ORIGIN) {
    return null;
  }

  let decodedPathname: string;
  try {
    decodedPathname = decodeURIComponent(parsed.pathname);
  } catch {
    return null;
  }

  if (
    CONTROL_OR_BACKSLASH_REGEX.test(decodedPathname) ||
    decodedPathname.includes("..") ||
    decodedPathname.startsWith("//")
  ) {
    return null;
  }

  const lowerPathname = decodedPathname.toLowerCase();
  if (
    lowerPathname === "/login" ||
    lowerPathname.startsWith("/login/") ||
    lowerPathname === "/register" ||
    lowerPathname.startsWith("/register/")
  ) {
    return null;
  }

  return `${parsed.pathname}${parsed.search}${parsed.hash}`;
}

function buildLoginRedirectUrl(pathname: string): string {
  let candidate = pathname;
  if (typeof window !== "undefined" && window.location.search) {
    candidate = `${pathname}${window.location.search}`;
  }
  const safeNext = sanitizeNextPath(candidate);
  if (!safeNext || safeNext === "/") {
    return "/login";
  }
  return `/login?next=${encodeURIComponent(safeNext)}`;
}

/**
 * Bảo vệ tuyến đường theo nguyên tắc Tách biệt Tuyệt đối 3 vai trò (RULE-S01).
 * Mọi kiểm tra bảo mật thực sự vẫn thực thi fail-closed tại Spring Boot Backend;
 * RoleGuard chỉ ngăn hiển thị giao diện chéo vai trò và điều hướng đúng khu vực làm việc.
 */
export function RoleGuard({
  allowedRoles,
  allowGuest = false,
  children,
  fallbackTitle,
}: RoleGuardProps) {
  const { user, isAuthenticated, isLoading, getDefaultRouteForRole } =
    useAuth();
  const pathname = usePathname();
  const router = useRouter();

  const isRoleAllowed =
    isAuthenticated && user ? allowedRoles.includes(user.role) : false;

  const needsLoginRedirect = !isLoading && !isAuthenticated && !allowGuest;
  const needsRoleRedirect = !isLoading && isAuthenticated && !isRoleAllowed;
  const targetRoleRoute = getDefaultRouteForRole(user?.role);

  useEffect(() => {
    if (needsLoginRedirect) {
      router.replace(buildLoginRedirectUrl(pathname));
      return;
    }

    if (needsRoleRedirect && pathname !== targetRoleRoute) {
      router.replace(targetRoleRoute);
    }
  }, [
    needsLoginRedirect,
    needsRoleRedirect,
    pathname,
    router,
    targetRoleRoute,
  ]);

  if (isLoading) {
    return (
      <div
        role="status"
        aria-live="polite"
        className="mx-auto w-full max-w-4xl px-4 py-10 sm:px-6"
      >
        <div className="space-y-4 rounded-2xl border border-line bg-surface p-6 shadow-card">
          <div className="flex items-center gap-3">
            <div className="h-10 w-10 animate-pulse rounded-xl bg-surface-muted" />
            <div className="space-y-2">
              <div className="h-4 w-48 animate-pulse rounded bg-surface-muted" />
              <div className="h-3 w-72 animate-pulse rounded bg-surface-muted" />
            </div>
          </div>
          <div className="h-24 w-full animate-pulse rounded-xl bg-surface-muted/70" />
          <p className="text-xs font-medium text-ink-muted">
            Đang kiểm tra phiên đăng nhập ViKids...
          </p>
        </div>
      </div>
    );
  }

  if (needsLoginRedirect) {
    return (
      <div className="mx-auto flex w-full max-w-lg flex-col items-center px-4 py-14 text-center sm:px-6">
        <div className="w-full rounded-2xl border border-line bg-surface p-6 shadow-card sm:p-8">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl bg-brand-soft text-brand">
            <Lock className="h-6 w-6" aria-hidden="true" />
          </div>
          <h1 className="mt-4 text-xl font-bold text-ink">
            Bạn cần đăng nhập để tiếp tục
          </h1>
          <p className="mt-2 text-sm text-ink-muted">
            Đang chuyển bạn đến trang đăng nhập ViKids...
          </p>
          <div className="mt-6">
            <Link
              href={buildLoginRedirectUrl(pathname)}
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
            >
              <span>Đi tới trang đăng nhập</span>
              <ArrowRight className="h-4 w-4" aria-hidden="true" />
            </Link>
          </div>
        </div>
      </div>
    );
  }

  if (needsRoleRedirect && user) {
    return (
      <div className="mx-auto flex w-full max-w-lg flex-col items-center px-4 py-14 text-center sm:px-6">
        <div className="w-full rounded-2xl border border-amber-200 bg-surface p-6 shadow-card sm:p-8">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl bg-amber-100 text-amber-800">
            <ShieldAlert className="h-6 w-6" aria-hidden="true" />
          </div>
          <h1 className="mt-4 text-xl font-bold text-ink">
            {fallbackTitle ?? "Khu vực này không thuộc vai trò của bạn"}
          </h1>
          <p className="mt-2 text-sm text-ink-muted">
            Tài khoản{" "}
            <strong className="font-semibold text-ink">@{user.username}</strong>{" "}
            đang đăng nhập với vai trò{" "}
            <strong className="font-semibold text-ink">
              {formatRoleLabel(user.role)}
            </strong>
            . ViKids tách biệt riêng từng khu vực làm việc và đang đưa bạn về
            đúng trang chính của mình.
          </p>
          <div className="mt-6">
            <Link
              href={targetRoleRoute}
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
            >
              <span>Quay về khu vực làm việc của bạn</span>
              <ArrowRight className="h-4 w-4" aria-hidden="true" />
            </Link>
          </div>
        </div>
      </div>
    );
  }

  return <>{children}</>;
}
