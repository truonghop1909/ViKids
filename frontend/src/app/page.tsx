"use client";

import { ShieldCheck } from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { FeedList } from "@/features/feed/FeedList";

export default function HomePage() {
  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
      <main className="mx-auto w-full max-w-3xl space-y-5 px-4 py-6 sm:px-6 sm:py-8">
        {/* Tiêu đề trang bảng tin gọn gàng */}
        <header className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h1 className="text-2xl font-extrabold tracking-tight text-ink sm:text-3xl">
              Bảng tin ViKids
            </h1>
            <p className="mt-0.5 text-sm text-ink-muted">
              Khám phá câu chuyện hay, kết nối bạn bè trong môi trường an toàn.
            </p>
          </div>
          <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-200 bg-emerald-50 px-3 py-1 text-xs font-semibold text-emerald-800">
            <ShieldCheck className="h-3.5 w-3.5 text-emerald-600" aria-hidden="true" />
            <span>Bảo vệ AI + Kiểm duyệt 24/7</span>
          </span>
        </header>

        <FeedList />
      </main>
    </RoleGuard>
  );
}
