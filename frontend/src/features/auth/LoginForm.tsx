"use client";

import { useEffect, useRef, useState, type FormEvent } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import {
  AlertCircle,
  Clock,
  Eye,
  EyeOff,
  Info,
  LogIn,
  ShieldCheck,
  Sparkles,
} from "lucide-react";
import { sanitizeNextPath } from "@/components/layout/RoleGuard";
import { useAuth } from "@/hooks/useAuth";
import { formatWaitDuration, getFriendlyErrorMessage, isApiError } from "@/lib/api-client";
import type { Role } from "@/lib/types/auth";

interface DevSeedAccount {
  label: string;
  roleBadge: string;
  username: string;
  password: string;
}

const DEV_SEED_ACCOUNTS: readonly DevSeedAccount[] = [
  { label: "Học sinh 1", roleBadge: "USER", username: "user1", password: "User1234!" },
  { label: "Học sinh 2", roleBadge: "USER", username: "user2", password: "User1234!" },
  { label: "Kiểm duyệt 1", roleBadge: "MODERATOR", username: "mod1", password: "Mod12345!" },
  { label: "Kiểm duyệt 2", roleBadge: "MODERATOR", username: "mod2", password: "Mod12345!" },
  { label: "Quản trị viên", roleBadge: "ADMIN", username: "admin", password: "Admin123!" },
];

const DUMMY_ORIGIN = "https://vikids.invalid";

/**
 * Kiểm tra đường dẫn next có khớp khu vực làm việc của vai trò vừa đăng nhập hay không (RULE-S01).
 * Parse bằng WHATWG URL, decode và lowercase pathname để chặn bypass qua #hash, dot-segments (..) hoặc percent-encoding (%61dmin).
 */
function isPathAllowedForRole(safePath: string, role: Role): boolean {
  let normalizedPath: string;
  try {
    const parsed = new URL(safePath, DUMMY_ORIGIN);
    if (parsed.origin !== DUMMY_ORIGIN) {
      return false;
    }
    normalizedPath = decodeURIComponent(parsed.pathname).toLowerCase();
  } catch {
    return false;
  }

  const isModerationPath =
    normalizedPath === "/moderation" ||
    normalizedPath.startsWith("/moderation/");
  const isAdminPath =
    normalizedPath === "/admin" || normalizedPath.startsWith("/admin/");

  if (role === "MODERATOR") {
    return isModerationPath;
  }
  if (role === "ADMIN") {
    return isAdminPath;
  }
  return !isModerationPath && !isAdminPath;
}

function resolvePostLoginRoute(
  role: Role,
  rawNext: string | null,
  getDefaultRoute: (r: Role) => string
): string {
  const safeNext = sanitizeNextPath(rawNext);
  if (safeNext && isPathAllowedForRole(safeNext, role)) {
    return safeNext;
  }
  return getDefaultRoute(role);
}

export function LoginForm() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const {
    user,
    isAuthenticated,
    isLoading,
    login,
    getDefaultRouteForRole,
  } = useAuth();

  const [usernameOrEmail, setUsernameOrEmail] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [retryCountdown, setRetryCountdown] = useState<number>(0);

  const rawNext = searchParams.get("next");
  const reason = searchParams.get("reason");
  const redirectingAfterLoginRef = useRef<boolean>(false);

  // Nếu đã đăng nhập mà mở /login → tự động đưa về đúng đích theo vai trò (giữ nguyên next hợp lệ)
  useEffect(() => {
    if (
      !isLoading &&
      isAuthenticated &&
      user &&
      !redirectingAfterLoginRef.current
    ) {
      const destination = resolvePostLoginRoute(
        user.role,
        rawNext,
        getDefaultRouteForRole
      );
      router.replace(destination);
    }
  }, [
    isLoading,
    isAuthenticated,
    user,
    rawNext,
    router,
    getDefaultRouteForRole,
  ]);

  // Đếm ngược thời gian chờ khi nhận 429 TOO_MANY_REQUESTS + Retry-After
  useEffect(() => {
    if (retryCountdown <= 0) {
      return;
    }
    const timer = window.setInterval(() => {
      setRetryCountdown((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [retryCountdown]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting || retryCountdown > 0) {
      return;
    }

    const trimmedIdentifier = usernameOrEmail.trim();
    if (!trimmedIdentifier) {
      setErrorMessage("Bạn hãy nhập tên đăng nhập hoặc email nhé.");
      return;
    }
    if (!password) {
      setErrorMessage("Bạn hãy nhập mật khẩu nhé.");
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);
    redirectingAfterLoginRef.current = true;

    try {
      const me = await login({
        usernameOrEmail: trimmedIdentifier,
        password,
      });
      const destination = resolvePostLoginRoute(
        me.role,
        rawNext,
        getDefaultRouteForRole
      );
      router.replace(destination);
    } catch (err) {
      redirectingAfterLoginRef.current = false;
      if (isApiError(err) && err.status === 429 && err.retryAfterSeconds) {
        setRetryCountdown(err.retryAfterSeconds);
      }
      setErrorMessage(getFriendlyErrorMessage(err));
    } finally {
      setSubmitting(false);
    }
  }

  if (isLoading || (isAuthenticated && user)) {
    return (
      <div
        role="status"
        aria-live="polite"
        className="w-full max-w-md rounded-3xl border border-line bg-surface p-6 text-center shadow-card sm:p-8"
      >
        <div className="mx-auto h-11 w-11 animate-pulse rounded-2xl bg-brand-soft" />
        <p className="mt-4 text-sm font-semibold text-ink">
          {isAuthenticated && user
            ? "Bạn đã đăng nhập, đang chuyển về khu vực làm việc..."
            : "Đang kiểm tra phiên đăng nhập..."}
        </p>
      </div>
    );
  }

  const isDev = process.env.NODE_ENV === "development";

  return (
    <div className="w-full max-w-md space-y-5">
      <div className="rounded-3xl border border-line bg-surface p-6 shadow-card sm:p-8">
        <div className="text-center">
          <span className="inline-flex items-center gap-1.5 rounded-full bg-brand-soft px-3 py-1 text-xs font-bold text-blue-900">
            <ShieldCheck className="h-3.5 w-3.5 text-brand" aria-hidden={true} />
            <span>Mạng xã hội an toàn ViKids</span>
          </span>
          <h1 className="mt-3 text-2xl font-extrabold tracking-tight text-ink">
            Chào mừng bạn trở lại!
          </h1>
          <p className="mt-1.5 text-sm text-ink-muted">
            Đăng nhập để kết nối bạn bè, khám phá nhóm vui và học hỏi an toàn.
          </p>
        </div>

        {reason === "session_expired" && !errorMessage && (
          <div
            role="status"
            className="mt-5 flex items-start gap-2.5 rounded-xl border border-amber-200 bg-amber-50 p-3.5 text-sm text-amber-950"
          >
            <Info
              className="mt-0.5 h-4 w-4 shrink-0 text-amber-700"
              aria-hidden={true}
            />
            <p>
              Phiên đăng nhập trước đã hết hạn hoặc tài khoản vừa đổi trạng
              thái. Bạn vui lòng đăng nhập lại nhé.
            </p>
          </div>
        )}

        <form onSubmit={handleSubmit} noValidate className="mt-6 space-y-4">
          <div>
            <label
              htmlFor="login-username-or-email"
              className="mb-1.5 block text-sm font-semibold text-ink"
            >
              Tên đăng nhập hoặc email
            </label>
            <input
              id="login-username-or-email"
              name="usernameOrEmail"
              type="text"
              autoComplete="username"
              value={usernameOrEmail}
              onChange={(e) => {
                setUsernameOrEmail(e.target.value);
                if (errorMessage) setErrorMessage(null);
              }}
              placeholder="Ví dụ: user1 hoặc user1@vikids.local"
              required
              disabled={submitting}
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
            />
          </div>

          <div>
            <label
              htmlFor="login-password"
              className="mb-1.5 block text-sm font-semibold text-ink"
            >
              Mật khẩu
            </label>
            <div className="relative">
              <input
                id="login-password"
                name="password"
                type={showPassword ? "text" : "password"}
                autoComplete="current-password"
                value={password}
                onChange={(e) => {
                  setPassword(e.target.value);
                  if (errorMessage) setErrorMessage(null);
                }}
                placeholder="Nhập mật khẩu của bạn"
                required
                disabled={submitting}
                className="min-h-11 w-full rounded-xl border border-line-strong bg-surface py-2.5 pl-3.5 pr-12 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
              />
              <button
                type="button"
                onClick={() => setShowPassword((prev) => !prev)}
                aria-label={showPassword ? "Ẩn mật khẩu" : "Hiện mật khẩu"}
                aria-pressed={showPassword}
                className="absolute right-1 top-1/2 flex h-9 w-9 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
              >
                {showPassword ? (
                  <EyeOff className="h-4 w-4" aria-hidden={true} />
                ) : (
                  <Eye className="h-4 w-4" aria-hidden={true} />
                )}
              </button>
            </div>
          </div>

          {errorMessage && (
            <div
              role="alert"
              className="rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900"
            >
              <div className="flex items-start gap-2">
                <AlertCircle
                  className="mt-0.5 h-4 w-4 shrink-0 text-rose-700"
                  aria-hidden={true}
                />
                <div className="space-y-1">
                  <p className="font-semibold text-rose-900">{errorMessage}</p>
                  {retryCountdown > 0 && (
                    <p className="inline-flex items-center gap-1.5 text-xs font-medium text-rose-800">
                      <Clock className="h-3.5 w-3.5" aria-hidden={true} />
                      <span>
                        Có thể thử lại sau{" "}
                        <strong>{formatWaitDuration(retryCountdown)}</strong>
                      </span>
                    </p>
                  )}
                </div>
              </div>
            </div>
          )}

          <button
            type="submit"
            disabled={submitting || retryCountdown > 0}
            className="inline-flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-bold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
          >
            <LogIn className="h-4 w-4" aria-hidden={true} />
            <span>
              {submitting
                ? "Đang đăng nhập..."
                : retryCountdown > 0
                  ? `Chờ ${formatWaitDuration(retryCountdown)}...`
                  : "Đăng nhập"}
            </span>
          </button>
        </form>

        <p className="mt-6 text-center text-sm text-ink-muted">
          Chưa có tài khoản ViKids?{" "}
          <Link
            href="/register"
            className="font-bold text-brand underline-offset-4 hover:underline"
          >
            Đăng ký ngay
          </Link>
        </p>
      </div>

      {/* Hộp điền nhanh 5 tài khoản mẫu — chỉ hiển thị ở môi trường development local */}
      {isDev && (
        <aside
          aria-label="Tài khoản demo môi trường phát triển"
          className="rounded-2xl border border-dashed border-blue-300 bg-surface-muted/70 p-4"
        >
          <div className="flex items-center gap-1.5 text-xs font-bold text-blue-900">
            <Sparkles className="h-3.5 w-3.5 text-brand" aria-hidden={true} />
            <span>Gợi ý nhanh tài khoản kiểm thử (chỉ hiện ở local dev)</span>
          </div>
          <div className="mt-2.5 grid grid-cols-1 gap-2 sm:grid-cols-2">
            {DEV_SEED_ACCOUNTS.map((account) => (
              <button
                key={account.username}
                type="button"
                onClick={() => {
                  setUsernameOrEmail(account.username);
                  setPassword(account.password);
                  setErrorMessage(null);
                }}
                className="flex items-center justify-between rounded-xl border border-line bg-surface px-3 py-2 text-left text-xs transition-colors hover:border-brand hover:bg-brand-soft/40"
              >
                <span className="font-semibold text-ink">
                  {account.label}{" "}
                  <span className="font-normal text-ink-muted">
                    ({account.username})
                  </span>
                </span>
                <span className="rounded bg-surface-muted px-1.5 py-0.5 text-[10px] font-bold text-ink-muted">
                  {account.roleBadge}
                </span>
              </button>
            ))}
          </div>
        </aside>
      )}
    </div>
  );
}
