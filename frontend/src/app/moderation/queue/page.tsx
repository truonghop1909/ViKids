"use client";

import { ClipboardCheck, Clock, ShieldCheck } from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { useAuth } from "@/hooks/useAuth";

function ModerationQueueContent() {
  const { user } = useAuth();

  return (
    <main className="mx-auto w-full max-w-5xl space-y-6 px-4 py-8 sm:px-6">
      <section className="rounded-2xl border border-line bg-surface p-6 shadow-card sm:p-8">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="space-y-2">
            <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-200 bg-emerald-50 px-3 py-1 text-xs font-bold text-emerald-900">
              <ShieldCheck className="h-3.5 w-3.5 text-emerald-700" aria-hidden={true} />
              <span>Khu vực độc quyền Kiểm duyệt viên 24/7</span>
            </span>
            <h1 className="text-2xl font-extrabold tracking-tight text-ink">
              Hàng chờ Kiểm duyệt 24/7
            </h1>
            <p className="text-sm text-ink-muted">
              Xin chào{" "}
              <strong className="font-semibold text-ink">
                {user?.displayName ?? user?.username}
              </strong>
              . Bạn đang ở khu vực làm việc riêng biệt dành cho vai trò{" "}
              <code className="rounded bg-surface-muted px-1.5 py-0.5 text-xs font-semibold text-ink">
                MODERATOR
              </code>
              .
            </p>
          </div>
        </div>

        <div className="mt-6 rounded-xl border border-blue-200 bg-brand-soft/40 p-4 text-sm text-blue-950">
          <div className="flex items-center gap-2 font-bold text-blue-900">
            <Clock className="h-4 w-4 shrink-0" aria-hidden={true} />
            <span>Trang đích khởi tạo sẵn cho luồng đăng nhập Chặng 2</span>
          </div>
          <p className="mt-1.5 leading-relaxed">
            Bàn làm việc đầy đủ (công tắc ca trực <code>ON_DUTY</code>/
            <code>OFF_DUTY</code>, hàng chờ ưu tiên theo{" "}
            <code>priority_score DESC</code>, nhận mục tiếp theo, thẩm định đa
            tín hiệu AI &amp; kháng nghị) sẽ được hoàn thiện chi tiết ở{" "}
            <strong>Chặng 5</strong>.
          </p>
        </div>

        <div className="mt-6 grid grid-cols-1 gap-4 sm:grid-cols-3">
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <ClipboardCheck className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Hàng chờ ưu tiên</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Sắp xếp tự động theo mức độ rủi ro, số báo cáo và độ lan tỏa.
            </p>
          </div>
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <ShieldCheck className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Tách biệt vai trò</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Chỉ tài khoản MODERATOR mới được truy cập khu vực kiểm duyệt này.
            </p>
          </div>
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <Clock className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Trực ca 24/7</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Tự động nhả khóa duyệt khi tắt ca trực hoặc đăng xuất.
            </p>
          </div>
        </div>
      </section>
    </main>
  );
}

export default function ModerationQueuePage() {
  return (
    <RoleGuard allowedRoles={["MODERATOR"]}>
      <ModerationQueueContent />
    </RoleGuard>
  );
}
