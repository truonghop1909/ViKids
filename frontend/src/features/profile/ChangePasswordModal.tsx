"use client";

import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import {
  AlertCircle,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  Loader2,
} from "lucide-react";
import { Modal } from "@/components/ui/Modal";
import { useAuth } from "@/hooks/useAuth";
import { getFriendlyErrorMessage } from "@/lib/api-client";
import { authApi } from "@/lib/endpoints";

export interface ChangePasswordModalProps {
  open: boolean;
  onClose: () => void;
}

const MIN_PASSWORD_LENGTH = 8;
const MAX_PASSWORD_LENGTH = 100;

/**
 * Hộp thoại đổi mật khẩu (PATCH /api/v1/auth/password).
 * Theo RULE-S04, Backend thu hồi JWT cũ ngay khi đổi mật khẩu thành công, nên UI thông báo rõ và tự logout về /login.
 */
export function ChangePasswordModal({ open, onClose }: ChangePasswordModalProps) {
  const { logout } = useAuth();

  const currentId = useId();
  const nextId = useId();
  const confirmId = useId();
  const formId = useId();

  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");

  const [showCurrent, setShowCurrent] = useState(false);
  const [showNext, setShowNext] = useState(false);
  const [showConfirm, setShowConfirm] = useState(false);

  const [submitting, setSubmitting] = useState(false);
  const [succeeded, setSucceeded] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  const logoutTimerRef = useRef<number | null>(null);

  useEffect(() => {
    if (!open) {
      if (logoutTimerRef.current !== null) {
        window.clearTimeout(logoutTimerRef.current);
        logoutTimerRef.current = null;
      }
      return;
    }
    setCurrentPassword("");
    setNewPassword("");
    setConfirmPassword("");
    setShowCurrent(false);
    setShowNext(false);
    setShowConfirm(false);
    setSubmitting(false);
    setSucceeded(false);
    setErrorMessage(null);
  }, [open]);

  useEffect(() => {
    return () => {
      if (logoutTimerRef.current !== null) {
        window.clearTimeout(logoutTimerRef.current);
      }
    };
  }, []);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting || succeeded) return;

    if (!currentPassword) {
      setErrorMessage("Vui lòng nhập mật khẩu hiện tại.");
      return;
    }
    if (newPassword.length < MIN_PASSWORD_LENGTH) {
      setErrorMessage(
        `Mật khẩu mới cần có ít nhất ${MIN_PASSWORD_LENGTH} ký tự.`
      );
      return;
    }
    if (newPassword.length > MAX_PASSWORD_LENGTH) {
      setErrorMessage(
        `Mật khẩu mới không được vượt quá ${MAX_PASSWORD_LENGTH} ký tự.`
      );
      return;
    }
    if (newPassword === currentPassword) {
      setErrorMessage("Mật khẩu mới phải khác mật khẩu hiện tại nhé.");
      return;
    }
    if (newPassword !== confirmPassword) {
      setErrorMessage("Mật khẩu xác nhận chưa khớp với mật khẩu mới.");
      return;
    }

    setSubmitting(true);
    setErrorMessage(null);
    try {
      await authApi.changePassword({
        currentPassword,
        newPassword,
      });
      setSucceeded(true);
      logoutTimerRef.current = window.setTimeout(() => {
        void logout();
      }, 1500);
    } catch (err) {
      setErrorMessage(
        getFriendlyErrorMessage(
          err,
          "Không thể đổi mật khẩu lúc này. Bạn kiểm tra lại mật khẩu hiện tại nhé."
        )
      );
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal
      open={open}
      onClose={() => {
        if (!submitting && !succeeded) onClose();
      }}
      title="Đổi mật khẩu tài khoản"
      description="Sau khi đổi mật khẩu, bạn sẽ được đăng xuất để đăng nhập lại an toàn."
      footer={
        succeeded ? (
          <button
            type="button"
            onClick={() => {
              if (logoutTimerRef.current !== null) {
                window.clearTimeout(logoutTimerRef.current);
              }
              void logout();
            }}
            className="inline-flex min-h-10 items-center justify-center rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand hover:bg-brand-hover"
          >
            Đăng nhập lại ngay
          </button>
        ) : (
          <>
            <button
              type="button"
              onClick={onClose}
              disabled={submitting}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-line-strong bg-surface px-4 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted disabled:opacity-50"
            >
              Hủy
            </button>
            <button
              type="submit"
              form={formId}
              disabled={submitting}
              className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl bg-brand px-5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover disabled:opacity-60"
            >
              {submitting ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
              ) : (
                <KeyRound className="h-4 w-4" aria-hidden="true" />
              )}
              <span>{submitting ? "Đang cập nhật..." : "Cập nhật mật khẩu"}</span>
            </button>
          </>
        )
      }
    >
      {succeeded ? (
        <div
          role="status"
          aria-live="polite"
          className="flex items-start gap-3 rounded-xl border border-emerald-200 bg-emerald-50 p-4 text-emerald-900"
        >
          <CheckCircle2
            className="mt-0.5 h-5 w-5 shrink-0 text-emerald-700"
            aria-hidden="true"
          />
          <div className="space-y-1 text-sm">
            <p className="font-bold">Đổi mật khẩu thành công!</p>
            <p className="text-emerald-800">
              Để bảo vệ tài khoản của bạn, phiên đăng nhập cũ đã được đóng. Hệ
              thống đang chuyển bạn sang trang đăng nhập...
            </p>
          </div>
        </div>
      ) : (
        <form id={formId} onSubmit={handleSubmit} className="space-y-4">
          {errorMessage && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm font-medium text-rose-800"
            >
              <AlertCircle
                className="mt-0.5 h-4 w-4 shrink-0"
                aria-hidden="true"
              />
              <span>{errorMessage}</span>
            </div>
          )}

          {/* Mật khẩu hiện tại */}
          <div>
            <label
              htmlFor={currentId}
              className="mb-1.5 block text-sm font-bold text-ink"
            >
              Mật khẩu hiện tại
            </label>
            <div className="relative">
              <input
                id={currentId}
                type={showCurrent ? "text" : "password"}
                autoComplete="current-password"
                value={currentPassword}
                onChange={(e) => {
                  setCurrentPassword(e.target.value);
                  setErrorMessage(null);
                }}
                disabled={submitting}
                required
                className="min-h-11 w-full rounded-xl border border-line-strong bg-surface py-2 pl-3.5 pr-11 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
              />
              <button
                type="button"
                onClick={() => setShowCurrent((prev) => !prev)}
                aria-label={showCurrent ? "Ẩn mật khẩu hiện tại" : "Hiện mật khẩu hiện tại"}
                className="absolute right-2 top-1/2 inline-flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
              >
                {showCurrent ? (
                  <EyeOff className="h-4 w-4" aria-hidden="true" />
                ) : (
                  <Eye className="h-4 w-4" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>

          {/* Mật khẩu mới */}
          <div>
            <label
              htmlFor={nextId}
              className="mb-1.5 block text-sm font-bold text-ink"
            >
              Mật khẩu mới
            </label>
            <div className="relative">
              <input
                id={nextId}
                type={showNext ? "text" : "password"}
                autoComplete="new-password"
                value={newPassword}
                onChange={(e) => {
                  setNewPassword(e.target.value);
                  setErrorMessage(null);
                }}
                disabled={submitting}
                required
                minLength={MIN_PASSWORD_LENGTH}
                maxLength={MAX_PASSWORD_LENGTH}
                placeholder="Ít nhất 8 ký tự"
                className="min-h-11 w-full rounded-xl border border-line-strong bg-surface py-2 pl-3.5 pr-11 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
              />
              <button
                type="button"
                onClick={() => setShowNext((prev) => !prev)}
                aria-label={showNext ? "Ẩn mật khẩu mới" : "Hiện mật khẩu mới"}
                className="absolute right-2 top-1/2 inline-flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
              >
                {showNext ? (
                  <EyeOff className="h-4 w-4" aria-hidden="true" />
                ) : (
                  <Eye className="h-4 w-4" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>

          {/* Nhập lại mật khẩu mới */}
          <div>
            <label
              htmlFor={confirmId}
              className="mb-1.5 block text-sm font-bold text-ink"
            >
              Nhập lại mật khẩu mới
            </label>
            <div className="relative">
              <input
                id={confirmId}
                type={showConfirm ? "text" : "password"}
                autoComplete="new-password"
                value={confirmPassword}
                onChange={(e) => {
                  setConfirmPassword(e.target.value);
                  setErrorMessage(null);
                }}
                disabled={submitting}
                required
                minLength={MIN_PASSWORD_LENGTH}
                maxLength={MAX_PASSWORD_LENGTH}
                placeholder="Nhập lại giống mật khẩu mới"
                className="min-h-11 w-full rounded-xl border border-line-strong bg-surface py-2 pl-3.5 pr-11 text-sm text-ink focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
              />
              <button
                type="button"
                onClick={() => setShowConfirm((prev) => !prev)}
                aria-label={
                  showConfirm
                    ? "Ẩn mật khẩu xác nhận"
                    : "Hiện mật khẩu xác nhận"
                }
                className="absolute right-2 top-1/2 inline-flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-lg text-ink-muted hover:bg-surface-muted hover:text-ink"
              >
                {showConfirm ? (
                  <EyeOff className="h-4 w-4" aria-hidden="true" />
                ) : (
                  <Eye className="h-4 w-4" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>
        </form>
      )}
    </Modal>
  );
}
