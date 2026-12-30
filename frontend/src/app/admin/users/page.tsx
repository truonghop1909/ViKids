"use client";

import { Clock, KeyRound, Shield, Users } from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { useAuth } from "@/hooks/useAuth";

function AdminUsersContent() {
  const { user } = useAuth();

  return (
    <main className="mx-auto w-full max-w-5xl space-y-6 px-4 py-8 sm:px-6">
      <section className="rounded-2xl border border-line bg-surface p-6 shadow-card sm:p-8">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="space-y-2">
            <span className="inline-flex items-center gap-1.5 rounded-full border border-amber-200 bg-amber-50 px-3 py-1 text-xs font-bold text-amber-900">
              <Shield className="h-3.5 w-3.5 text-amber-700" aria-hidden={true} />
              <span>Khu vực độc quyền Quản trị hệ thống</span>
            </span>
            <h1 className="text-2xl font-extrabold tracking-tight text-ink">
              Quản trị Tài khoản &amp; Phân quyền
            </h1>
            <p className="text-sm text-ink-muted">
              Xin chào{" "}
              <strong className="font-semibold text-ink">
                {user?.displayName ?? user?.username}
              </strong>
              . Bạn đang ở không gian quản trị riêng biệt dành cho vai trò{" "}
              <code className="rounded bg-surface-muted px-1.5 py-0.5 text-xs font-semibold text-ink">
                ADMIN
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
            Bảng điều khiển Quản trị đầy đủ (quản lý tài khoản, tạo trực tiếp
            tài khoản <code>MODERATOR</code>, ma trận phân quyền RBAC, quản lý
            nhóm cộng đồng, giám sát hệ thống &amp; cấu hình chính sách) sẽ được
            hoàn thiện chi tiết ở <strong>Chặng 5</strong>.
          </p>
        </div>

        <div className="mt-6 grid grid-cols-1 gap-4 sm:grid-cols-3">
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <Users className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Quản lý tài khoản</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Tạo tài khoản Kiểm duyệt viên, khóa/mở tài khoản và tắt cưỡng bức
              ca trực.
            </p>
          </div>
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <KeyRound className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Ma trận quyền RBAC</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Quản trị cụm vai trò — quyền hạn không kế thừa, evict cache tức
              thì.
            </p>
          </div>
          <div className="rounded-xl border border-line bg-surface-muted/40 p-4">
            <div className="flex items-center gap-2 text-sm font-bold text-ink">
              <Shield className="h-4 w-4 text-brand" aria-hidden={true} />
              <span>Tách biệt nhiệm vụ</span>
            </div>
            <p className="mt-1 text-xs text-ink-muted">
              Quản trị viên không trực ca và không tham gia duyệt nội dung thay
              Kiểm duyệt viên.
            </p>
          </div>
        </div>
      </section>
    </main>
  );
}

export default function AdminUsersPage() {
  return (
    <RoleGuard allowedRoles={["ADMIN"]}>
      <AdminUsersContent />
    </RoleGuard>
  );
}
