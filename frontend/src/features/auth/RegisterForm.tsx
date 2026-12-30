"use client";

import { useEffect, useState, type FormEvent } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import {
  AlertCircle,
  Clock,
  Eye,
  EyeOff,
  ShieldCheck,
  UserPlus,
} from "lucide-react";
import { useAuth } from "@/hooks/useAuth";
import {
  formatWaitDuration,
  getFriendlyErrorMessage,
  isApiError,
} from "@/lib/api-client";

const USERNAME_PATTERN = /^[a-zA-Z0-9_.-]+$/;
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
// Đồng bộ AuthDtos.RESERVED_USERNAMES ở Backend để tránh trùng route /api/v1/users/{username}
const RESERVED_USERNAMES = new Set(["me", "search"]);

interface RegisterFieldErrors {
  displayName?: string;
  username?: string;
  email?: string;
  password?: string;
  confirmPassword?: string;
}

function validateRegisterFields(values: {
  displayName: string;
  username: string;
  email: string;
  password: string;
  confirmPassword: string;
}): RegisterFieldErrors {
  const errors: RegisterFieldErrors = {};

  const trimmedDisplayName = values.displayName.trim();
  if (!trimmedDisplayName) {
    errors.displayName = "Bạn hãy nhập tên hiển thị nhé.";
  } else if (trimmedDisplayName.length > 100) {
    errors.displayName = "Tên hiển thị tối đa 100 ký tự.";
  }

  const trimmedUsername = values.username.trim();
  if (!trimmedUsername) {
    errors.username = "Bạn hãy chọn tên đăng nhập nhé.";
  } else if (trimmedUsername.length < 3 || trimmedUsername.length > 30) {
    errors.username = "Tên đăng nhập cần dài từ 3 đến 30 ký tự.";
  } else if (!USERNAME_PATTERN.test(trimmedUsername)) {
    errors.username =
      "Tên đăng nhập chỉ được dùng chữ cái không dấu, chữ số và ký tự _, ., -.";
  } else if (RESERVED_USERNAMES.has(trimmedUsername.toLowerCase())) {
    errors.username =
      'Tên đăng nhập này thuộc từ khóa hệ thống ("me", "search"), bạn chọn tên khác nhé.';
  }

  const trimmedEmail = values.email.trim();
  if (!trimmedEmail) {
    errors.email = "Bạn hãy nhập địa chỉ email nhé.";
  } else if (trimmedEmail.length > 254 || !EMAIL_PATTERN.test(trimmedEmail)) {
    errors.email = "Địa chỉ email chưa đúng định dạng (ví dụ: ten@example.com).";
  }

  if (!values.password) {
    errors.password = "Bạn hãy tạo mật khẩu nhé.";
  } else if (values.password.length < 8) {
    errors.password = "Mật khẩu cần có ít nhất 8 ký tự để bảo vệ tài khoản.";
  } else if (values.password.length > 100) {
    errors.password = "Mật khẩu tối đa 100 ký tự.";
  }

  if (!values.confirmPassword) {
    errors.confirmPassword = "Bạn hãy nhập lại mật khẩu để xác nhận nhé.";
  } else if (values.confirmPassword !== values.password) {
    errors.confirmPassword = "Mật khẩu xác nhận chưa khớp, bạn kiểm tra lại nhé.";
  }

  return errors;
}

export function RegisterForm() {
  const router = useRouter();
  const {
    user,
    isAuthenticated,
    isLoading,
    register,
    getDefaultRouteForRole,
  } = useAuth();

  const [displayName, setDisplayName] = useState("");
  const [username, setUsername] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [showConfirmPassword, setShowConfirmPassword] = useState(false);

  const [fieldErrors, setFieldErrors] = useState<RegisterFieldErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const [retryCountdown, setRetryCountdown] = useState<number>(0);
  const [submitting, setSubmitting] = useState(false);

  // Nếu đã đăng nhập mà vào /register → tự động đưa về đúng khu vực của vai trò hiện tại
  useEffect(() => {
    if (!isLoading && isAuthenticated && user) {
      router.replace(getDefaultRouteForRole(user.role));
    }
  }, [isLoading, isAuthenticated, user, router, getDefaultRouteForRole]);

  useEffect(() => {
    if (retryCountdown <= 0) {
      return;
    }
    const timer = window.setInterval(() => {
      setRetryCountdown((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [retryCountdown]);

  function clearFieldError(field: keyof RegisterFieldErrors) {
    setFieldErrors((prev) => {
      if (!prev[field]) return prev;
      const next = { ...prev };
      delete next[field];
      return next;
    });
    if (serverError) {
      setServerError(null);
    }
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting || retryCountdown > 0) {
      return;
    }

    const errors = validateRegisterFields({
      displayName,
      username,
      email,
      password,
      confirmPassword,
    });

    if (Object.keys(errors).length > 0) {
      setFieldErrors(errors);
      setServerError(null);
      return;
    }

    setSubmitting(true);
    setFieldErrors({});
    setServerError(null);

    try {
      await register({
        displayName: displayName.trim(),
        username: username.trim(),
        email: email.trim(),
        password,
      });
      router.replace("/");
    } catch (err) {
      if (isApiError(err) && err.status === 429 && err.retryAfterSeconds) {
        setRetryCountdown(err.retryAfterSeconds);
      }
      setServerError(getFriendlyErrorMessage(err));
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

  return (
    <div className="w-full max-w-md rounded-3xl border border-line bg-surface p-6 shadow-card sm:p-8">
      <div className="text-center">
        <span className="inline-flex items-center gap-1.5 rounded-full bg-sunny-soft px-3 py-1 text-xs font-bold text-amber-900">
          <ShieldCheck className="h-3.5 w-3.5 text-amber-700" aria-hidden={true} />
          <span>Tạo tài khoản học sinh ViKids</span>
        </span>
        <h1 className="mt-3 text-2xl font-extrabold tracking-tight text-ink">
          Tham gia ViKids ngay!
        </h1>
        <p className="mt-1.5 text-sm text-ink-muted">
          Đăng ký nhanh chỉ trong 1 phút. Bạn có thể chọn ảnh đại diện và sở
          thích sau khi vào trang cá nhân.
        </p>
      </div>

      <form onSubmit={handleSubmit} noValidate className="mt-6 space-y-4">
        <div>
          <label
            htmlFor="register-display-name"
            className="mb-1.5 block text-sm font-semibold text-ink"
          >
            Tên hiển thị
          </label>
          <input
            id="register-display-name"
            name="displayName"
            type="text"
            autoComplete="name"
            maxLength={100}
            value={displayName}
            onChange={(e) => {
              setDisplayName(e.target.value);
              clearFieldError("displayName");
            }}
            placeholder="Ví dụ: Nguyễn Minh An"
            required
            disabled={submitting}
            aria-invalid={Boolean(fieldErrors.displayName)}
            aria-describedby={
              fieldErrors.displayName ? "register-display-name-error" : undefined
            }
            className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
          />
          {fieldErrors.displayName && (
            <p
              id="register-display-name-error"
              className="mt-1 text-xs font-medium text-rose-700"
            >
              {fieldErrors.displayName}
            </p>
          )}
        </div>

        <div>
          <label
            htmlFor="register-username"
            className="mb-1.5 block text-sm font-semibold text-ink"
          >
            Tên đăng nhập
          </label>
          <input
            id="register-username"
            name="username"
            type="text"
            autoComplete="username"
            maxLength={30}
            value={username}
            onChange={(e) => {
              setUsername(e.target.value);
              clearFieldError("username");
            }}
            placeholder="Ví dụ: minh_an_2014 (3–30 ký tự)"
            required
            disabled={submitting}
            aria-invalid={Boolean(fieldErrors.username)}
            aria-describedby={
              fieldErrors.username
                ? "register-username-error"
                : "register-username-hint"
            }
            className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
          />
          {fieldErrors.username ? (
            <p
              id="register-username-error"
              className="mt-1 text-xs font-medium text-rose-700"
            >
              {fieldErrors.username}
            </p>
          ) : (
            <p id="register-username-hint" className="mt-1 text-xs text-ink-muted">
              Chỉ gồm chữ không dấu, chữ số và ký tự <code>_</code>,{" "}
              <code>.</code>, <code>-</code>.
            </p>
          )}
        </div>

        <div>
          <label
            htmlFor="register-email"
            className="mb-1.5 block text-sm font-semibold text-ink"
          >
            Email
          </label>
          <input
            id="register-email"
            name="email"
            type="email"
            autoComplete="email"
            maxLength={254}
            value={email}
            onChange={(e) => {
              setEmail(e.target.value);
              clearFieldError("email");
            }}
            placeholder="Ví dụ: minhan@vikids.local"
            required
            disabled={submitting}
            aria-invalid={Boolean(fieldErrors.email)}
            aria-describedby={
              fieldErrors.email ? "register-email-error" : undefined
            }
            className="min-h-11 w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
          />
          {fieldErrors.email && (
            <p
              id="register-email-error"
              className="mt-1 text-xs font-medium text-rose-700"
            >
              {fieldErrors.email}
            </p>
          )}
        </div>

        <div>
          <label
            htmlFor="register-password"
            className="mb-1.5 block text-sm font-semibold text-ink"
          >
            Mật khẩu
          </label>
          <div className="relative">
            <input
              id="register-password"
              name="password"
              type={showPassword ? "text" : "password"}
              autoComplete="new-password"
              maxLength={100}
              value={password}
              onChange={(e) => {
                setPassword(e.target.value);
                clearFieldError("password");
              }}
              placeholder="Ít nhất 8 ký tự"
              required
              disabled={submitting}
              aria-invalid={Boolean(fieldErrors.password)}
              aria-describedby={
                fieldErrors.password ? "register-password-error" : undefined
              }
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
          {fieldErrors.password && (
            <p
              id="register-password-error"
              className="mt-1 text-xs font-medium text-rose-700"
            >
              {fieldErrors.password}
            </p>
          )}
        </div>

        <div>
          <label
            htmlFor="register-confirm-password"
            className="mb-1.5 block text-sm font-semibold text-ink"
          >
            Nhập lại mật khẩu
          </label>
          <div className="relative">
            <input
              id="register-confirm-password"
              name="confirmPassword"
              type={showConfirmPassword ? "text" : "password"}
              autoComplete="new-password"
              maxLength={100}
              value={confirmPassword}
              onChange={(e) => {
                setConfirmPassword(e.target.value);
                clearFieldError("confirmPassword");
              }}
              placeholder="Nhập lại mật khẩu vừa tạo"
              required
              disabled={submitting}
              aria-invalid={Boolean(fieldErrors.confirmPassword)}
              aria-describedby={
                fieldErrors.confirmPassword
                  ? "register-confirm-password-error"
                  : undefined
              }
              className="min-h-11 w-full rounded-xl border border-line-strong bg-surface py-2.5 pl-3.5 pr-12 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20 disabled:bg-surface-muted/60"
            />
            <button
              type="button"
              onClick={() => setShowConfirmPassword((prev) => !prev)}
              aria-label={
                showConfirmPassword
                  ? "Ẩn mật khẩu xác nhận"
                  : "Hiện mật khẩu xác nhận"
              }
              aria-pressed={showConfirmPassword}
              className="absolute right-1 top-1/2 flex h-9 w-9 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
            >
              {showConfirmPassword ? (
                <EyeOff className="h-4 w-4" aria-hidden={true} />
              ) : (
                <Eye className="h-4 w-4" aria-hidden={true} />
              )}
            </button>
          </div>
          {fieldErrors.confirmPassword && (
            <p
              id="register-confirm-password-error"
              className="mt-1 text-xs font-medium text-rose-700"
            >
              {fieldErrors.confirmPassword}
            </p>
          )}
        </div>

        {serverError && (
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
                <p className="font-semibold text-rose-900">{serverError}</p>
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
          <UserPlus className="h-4 w-4" aria-hidden={true} />
          <span>
            {submitting
              ? "Đang tạo tài khoản..."
              : retryCountdown > 0
                ? `Chờ ${formatWaitDuration(retryCountdown)}...`
                : "Đăng ký tài khoản"}
          </span>
        </button>
      </form>

      <p className="mt-6 text-center text-sm text-ink-muted">
        Đã có tài khoản ViKids rồi?{" "}
        <Link
          href="/login"
          className="font-bold text-brand underline-offset-4 hover:underline"
        >
          Đăng nhập
        </Link>
      </p>
    </div>
  );
}
