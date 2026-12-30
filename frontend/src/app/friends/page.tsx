"use client";

import { Users } from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import { FriendList } from "@/features/friends/FriendList";

export default function FriendsPage() {
  return (
    <RoleGuard allowedRoles={["USER"]}>
      <main className="mx-auto w-full max-w-4xl px-4 py-6 sm:px-6 sm:py-8">
        <header className="mb-6 flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-center gap-3">
            <span className="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-brand-soft text-brand">
              <Users className="h-6 w-6" aria-hidden="true" />
            </span>
            <div>
              <h1 className="text-2xl font-extrabold text-ink">
                Bạn bè &amp; Kết nối an toàn
              </h1>
              <p className="text-sm text-ink-muted">
                Tìm kiếm bạn học, quản lý lời mời kết bạn và danh sách chặn trên
                ViKids.
              </p>
            </div>
          </div>
        </header>

        <FriendList />
      </main>
    </RoleGuard>
  );
}
