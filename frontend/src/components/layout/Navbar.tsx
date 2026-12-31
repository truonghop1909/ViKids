"use client";

import { useCallback, useEffect, useRef, useState, type ComponentType } from "react";
import Image from "next/image";
import Link from "next/link";
import { usePathname } from "next/navigation";
import {
  Activity,
  ClipboardCheck,
  FileSearch,
  Home,
  KeyRound,
  LogIn,
  LogOut,
  Menu,
  MessageCircle,
  Scale,
  Shield,
  ShieldCheck,
  UserCircle2,
  UserPlus,
  Users,
  UsersRound,
  X,
} from "lucide-react";
import { PresetAvatar } from "@/components/ui/PresetVisual";
import { useAuth } from "@/hooks/useAuth";
import { useSseEvents } from "@/hooks/useSseEvents";
import { chatApi } from "@/lib/endpoints";
import {
  getActiveChatConversationId,
  subscribeUnreadMessages,
  sumConversationUnreadCounts,
} from "@/lib/unread-messages";

interface NavItem {
  href: string;
  label: string;
  icon: ComponentType<{ className?: string; "aria-hidden"?: boolean }>;
  badgeCount?: number;
}

export interface NavbarProps {
  /** Ghi đè số tin nhắn chưa đọc nếu cần (mặc định Navbar tự đồng bộ nhẹ cho vai trò USER). */
  unreadMessagesCount?: number;
}

const UNREAD_FOCUS_REFRESH_COOLDOWN_MS = 30_000;

function isRouteActive(pathname: string, href: string): boolean {
  if (href === "/") {
    return pathname === "/";
  }
  return pathname === href || pathname.startsWith(`${href}/`);
}

/**
 * Thanh điều hướng chính của ViKids (Strict Role Separation — RULE-S01):
 * - Guest & USER chỉ thấy khu vực Mạng xã hội.
 * - MODERATOR chỉ thấy khu vực Kiểm duyệt 24/7.
 * - ADMIN chỉ thấy khu vực Quản trị hệ thống.
 */
export function Navbar({ unreadMessagesCount }: NavbarProps) {
  const { user, isAuthenticated, isLoading, logout, getDefaultRouteForRole } =
    useAuth();
  const pathname = usePathname();

  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [loggingOut, setLoggingOut] = useState(false);
  const [syncedUnreadCount, setSyncedUnreadCount] = useState(0);

  const lastUnreadFetchAtRef = useRef<number>(0);
  const unreadFetchInFlightRef = useRef<boolean>(false);
  const seenUnreadMessageIdsRef = useRef<Set<string>>(new Set());

  // Đóng menu mobile khi chuyển tuyến đường
  useEffect(() => {
    setMobileMenuOpen(false);
  }, [pathname]);

  const role = isAuthenticated && user ? user.role : null;
  const isSocialUser = !isLoading && role === "USER";
  const isSocialUserRef = useRef<boolean>(isSocialUser);
  isSocialUserRef.current = isSocialUser;
  const brandHref = getDefaultRouteForRole(role);

  const fetchUnreadCountForSocialUser = useCallback(async () => {
    if (!isSocialUserRef.current || unreadFetchInFlightRef.current) {
      return;
    }
    unreadFetchInFlightRef.current = true;
    try {
      const res = await chatApi.listConversations({ page: 1, size: 50 });
      if (!isSocialUserRef.current) {
        return;
      }
      lastUnreadFetchAtRef.current = Date.now();
      setSyncedUnreadCount(sumConversationUnreadCounts(res.items));
    } catch {
      // Không làm gián đoạn điều hướng nếu tải badge chưa đọc gặp lỗi mạng thoáng qua
    } finally {
      unreadFetchInFlightRef.current = false;
    }
  }, []);

  // Chỉ tải và đồng bộ badge chưa đọc cho vai trò USER đang đăng nhập (tuyệt đối không gọi cho Guest/MODERATOR/ADMIN — RULE-S01)
  useEffect(() => {
    if (typeof unreadMessagesCount === "number") {
      return;
    }
    if (!isSocialUser) {
      setSyncedUnreadCount(0);
      lastUnreadFetchAtRef.current = 0;
      seenUnreadMessageIdsRef.current.clear();
      return;
    }

    void fetchUnreadCountForSocialUser();

    const unsubscribe = subscribeUnreadMessages((detail) => {
      if (detail.type === "set") {
        lastUnreadFetchAtRef.current = Date.now();
        setSyncedUnreadCount(Math.max(0, detail.count));
      } else if (detail.type === "delta") {
        setSyncedUnreadCount((prev) => Math.max(0, prev + detail.delta));
      } else if (detail.type === "refresh") {
        void fetchUnreadCountForSocialUser();
      }
    });

    const handleVisibilityChange = () => {
      if (document.visibilityState !== "visible") return;
      if (
        Date.now() - lastUnreadFetchAtRef.current >=
        UNREAD_FOCUS_REFRESH_COOLDOWN_MS
      ) {
        void fetchUnreadCountForSocialUser();
      }
    };

    document.addEventListener("visibilitychange", handleVisibilityChange);
    return () => {
      unsubscribe();
      document.removeEventListener("visibilitychange", handleVisibilityChange);
    };
  }, [isSocialUser, unreadMessagesCount, fetchUnreadCountForSocialUser]);

  // Tăng badge unreadCount trên Navbar tức thì khi nhận SSE dm.message_received ngoài phòng chat đang mở (P3-07)
  useSseEvents({
    onDmMessageReceived: (event) => {
      if (typeof unreadMessagesCount === "number" || !isSocialUser || !user) {
        return;
      }
      if (event.sender.id === user.id) {
        return;
      }
      if (seenUnreadMessageIdsRef.current.has(event.id)) {
        return;
      }
      seenUnreadMessageIdsRef.current.add(event.id);
      if (seenUnreadMessageIdsRef.current.size > 200) {
        const oldest = seenUnreadMessageIdsRef.current.values().next().value;
        if (oldest) {
          seenUnreadMessageIdsRef.current.delete(oldest);
        }
      }
      if (getActiveChatConversationId() === event.conversationId) {
        return;
      }
      setSyncedUnreadCount((prev) => prev + 1);
    },
  });

  const effectiveUnreadCount =
    typeof unreadMessagesCount === "number"
      ? unreadMessagesCount
      : syncedUnreadCount;

  let navItems: NavItem[] = [];
  if (!isLoading) {
    if (!role) {
      navItems = [
        { href: "/", label: "Bảng tin", icon: Home },
        { href: "/groups", label: "Nhóm cộng đồng", icon: UsersRound },
      ];
    } else if (role === "USER") {
      navItems = [
        { href: "/", label: "Bảng tin", icon: Home },
        { href: "/groups", label: "Nhóm", icon: UsersRound },
        { href: "/friends", label: "Bạn bè", icon: Users },
        {
          href: "/messages",
          label: "Tin nhắn",
          icon: MessageCircle,
          badgeCount: effectiveUnreadCount,
        },
        {
          href: "/me/moderation",
          label: "Kiểm duyệt của tôi",
          icon: ShieldCheck,
        },
      ];
    } else if (role === "MODERATOR") {
      navItems = [
        {
          href: "/moderation/queue",
          label: "Hàng chờ",
          icon: ClipboardCheck,
        },
        {
          href: "/moderation/appeals",
          label: "Kháng nghị",
          icon: Scale,
        },
        {
          href: "/moderation/audit-logs",
          label: "Lịch sử kiểm duyệt",
          icon: FileSearch,
        },
      ];
    } else if (role === "ADMIN") {
      navItems = [
        { href: "/admin/users", label: "Tài khoản", icon: Users },
        { href: "/admin/roles", label: "Phân quyền", icon: KeyRound },
        { href: "/admin/groups", label: "Nhóm", icon: UsersRound },
        { href: "/admin/system", label: "Hệ thống", icon: Activity },
      ];
    }
  }

  const brandSubtitle =
    role === "MODERATOR"
      ? "Bàn làm việc Kiểm duyệt 24/7"
      : role === "ADMIN"
        ? "Bảng điều khiển Quản trị hệ thống"
        : "Mạng xã hội an toàn cho học sinh Việt Nam";

  async function handleLogout() {
    if (loggingOut) return;
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      setLoggingOut(false);
    }
  }

  return (
    <header className="sticky top-0 z-40 border-b border-line bg-surface/95 backdrop-blur-md">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-3 px-4 sm:px-6">
        {/* Logo & tên thương hiệu */}
        <Link
          href={brandHref}
          className="group flex shrink-0 items-center gap-2.5 rounded-xl py-1 pr-2 transition-opacity hover:opacity-90"
        >
          <Image
            src="/logo-vikids-icon.png"
            alt="Logo ViKids"
            width={40}
            height={40}
            priority
            className="h-10 w-10 shrink-0 object-contain drop-shadow-xs transition-transform duration-200 group-hover:scale-105"
          />
          <div className="leading-tight">
            <span className="block bg-gradient-to-b from-[#D89B22] via-[#B8770E] to-[#8A5308] bg-clip-text font-display text-xl font-extrabold tracking-tight text-transparent">
              ViKids
            </span>
            <span className="hidden text-xs font-medium text-ink-muted xl:block">
              {brandSubtitle}
            </span>
          </div>
        </Link>

        {/* Điều hướng chính trên Desktop */}
        <nav
          aria-label="Điều hướng chính"
          className="hidden items-center gap-1 lg:flex"
        >
          {isLoading ? (
            <div className="flex items-center gap-2" aria-hidden="true">
              <span className="h-9 w-24 animate-pulse rounded-xl bg-surface-muted" />
              <span className="h-9 w-24 animate-pulse rounded-xl bg-surface-muted" />
            </div>
          ) : (
            navItems.map((item) => {
              const Icon = item.icon;
              const active = isRouteActive(pathname, item.href);
              const badgeCount = item.badgeCount ?? 0;

              return (
                <Link
                  key={item.href}
                  href={item.href}
                  aria-current={active ? "page" : undefined}
                  className={[
                    "inline-flex min-h-10 items-center gap-2 whitespace-nowrap rounded-xl px-3 py-2 text-sm font-semibold transition-colors",
                    active
                      ? "bg-brand-soft text-blue-900 ring-1 ring-inset ring-blue-200"
                      : "text-ink-muted hover:bg-surface-muted hover:text-ink",
                  ].join(" ")}
                >
                  <Icon
                    className={`h-4 w-4 shrink-0 ${active ? "text-brand" : ""}`}
                    aria-hidden={true}
                  />
                  <span>{item.label}</span>
                  {badgeCount > 0 && (
                    <span
                      aria-label={`${badgeCount} tin nhắn chưa đọc`}
                      className="inline-flex min-w-5 items-center justify-center rounded-full bg-danger px-1.5 py-0.5 text-[11px] font-bold leading-none text-white"
                    >
                      {badgeCount > 99 ? "99+" : badgeCount}
                    </span>
                  )}
                </Link>
              );
            })
          )}
        </nav>

        {/* Cụm hành động tài khoản bên phải (Desktop) */}
        <div className="hidden items-center gap-2.5 lg:flex">
          {isLoading ? (
            <span
              aria-hidden="true"
              className="h-10 w-36 animate-pulse rounded-xl bg-surface-muted"
            />
          ) : !isAuthenticated || !user ? (
            <>
              <Link
                href="/login"
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3.5 py-2 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
              >
                <LogIn className="h-4 w-4 text-brand" aria-hidden={true} />
                <span>Đăng nhập</span>
              </Link>
              <Link
                href="/register"
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-brand px-3.5 py-2 text-sm font-semibold text-on-brand shadow-xs transition-colors hover:bg-brand-hover"
              >
                <UserPlus className="h-4 w-4" aria-hidden={true} />
                <span>Đăng ký</span>
              </Link>
            </>
          ) : (
            <>
              {role === "USER" && (
                <Link
                  href={`/profile/${encodeURIComponent(user.username)}`}
                  className={[
                    "inline-flex min-h-10 items-center gap-2 rounded-xl border px-3 py-1.5 text-sm font-semibold transition-colors",
                    isRouteActive(pathname, `/profile/${user.username}`)
                      ? "border-blue-200 bg-brand-soft text-blue-900"
                      : "border-line bg-surface-muted/60 text-ink hover:bg-surface-muted",
                  ].join(" ")}
                >
                  <PresetAvatar
                    presetUrl={user.avatarUrl}
                    displayName={user.displayName}
                    username={user.username}
                    size="xs"
                  />
                  <span className="max-w-32 truncate">{user.displayName}</span>
                </Link>
              )}

              {role === "MODERATOR" && (
                <div className="inline-flex items-center gap-2 rounded-full border border-emerald-200 bg-emerald-50 px-3 py-1.5 text-xs font-bold text-emerald-900">
                  <ShieldCheck
                    className="h-4 w-4 text-emerald-700"
                    aria-hidden={true}
                  />
                  <span>Kiểm duyệt viên</span>
                  <span className="text-emerald-700/70">•</span>
                  <span className="max-w-28 truncate font-semibold text-emerald-950">
                    {user.displayName}
                  </span>
                </div>
              )}

              {role === "ADMIN" && (
                <div className="inline-flex items-center gap-2 rounded-full border border-amber-200 bg-amber-50 px-3 py-1.5 text-xs font-bold text-amber-900">
                  <Shield
                    className="h-4 w-4 text-amber-700"
                    aria-hidden={true}
                  />
                  <span>Quản trị viên</span>
                  <span className="text-amber-700/70">•</span>
                  <span className="max-w-28 truncate font-semibold text-amber-950">
                    {user.displayName}
                  </span>
                </div>
              )}

              <button
                type="button"
                onClick={handleLogout}
                disabled={loggingOut}
                className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-line-strong bg-surface px-3 py-2 text-sm font-semibold text-ink transition-colors hover:border-rose-200 hover:bg-rose-50 hover:text-rose-800 disabled:opacity-60"
              >
                <LogOut className="h-4 w-4" aria-hidden={true} />
                <span>{loggingOut ? "Đang thoát..." : "Đăng xuất"}</span>
              </button>
            </>
          )}
        </div>

        {/* Nút mở menu trên thiết bị nhỏ */}
        <button
          type="button"
          onClick={() => setMobileMenuOpen((prev) => !prev)}
          aria-expanded={mobileMenuOpen}
          aria-controls="vikids-mobile-nav"
          aria-label={mobileMenuOpen ? "Đóng menu điều hướng" : "Mở menu điều hướng"}
          className="inline-flex h-11 w-11 items-center justify-center rounded-xl border border-line-strong bg-surface text-ink transition-colors hover:bg-surface-muted lg:hidden"
        >
          {mobileMenuOpen ? (
            <X className="h-5 w-5" aria-hidden={true} />
          ) : (
            <Menu className="h-5 w-5" aria-hidden={true} />
          )}
        </button>
      </div>

      {/* Menu thả xuống cho Mobile / Tablet */}
      {mobileMenuOpen && (
        <div
          id="vikids-mobile-nav"
          className="border-t border-line bg-surface px-4 pb-4 pt-3 shadow-sm lg:hidden"
        >
          {!isLoading && isAuthenticated && user && (
            <div className="mb-3 flex items-center justify-between gap-2 rounded-xl border border-line bg-surface-muted/60 px-3 py-2.5">
              <div className="min-w-0">
                <p className="truncate text-sm font-bold text-ink">
                  {user.displayName}
                </p>
                <p className="truncate text-xs text-ink-muted">
                  @{user.username}
                </p>
              </div>
              {role === "MODERATOR" && (
                <span className="shrink-0 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-1 text-xs font-bold text-emerald-900">
                  Kiểm duyệt viên
                </span>
              )}
              {role === "ADMIN" && (
                <span className="shrink-0 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-1 text-xs font-bold text-amber-900">
                  Quản trị viên
                </span>
              )}
            </div>
          )}

          <nav aria-label="Điều hướng di động" className="space-y-1">
            {navItems.map((item) => {
              const Icon = item.icon;
              const active = isRouteActive(pathname, item.href);
              const badgeCount = item.badgeCount ?? 0;

              return (
                <Link
                  key={item.href}
                  href={item.href}
                  aria-current={active ? "page" : undefined}
                  className={[
                    "flex min-h-11 items-center justify-between rounded-xl px-3.5 py-2.5 text-sm font-semibold transition-colors",
                    active
                      ? "bg-brand-soft text-blue-900 ring-1 ring-inset ring-blue-200"
                      : "text-ink-muted hover:bg-surface-muted hover:text-ink",
                  ].join(" ")}
                >
                  <span className="inline-flex items-center gap-2.5">
                    <Icon
                      className={`h-4 w-4 shrink-0 ${active ? "text-brand" : ""}`}
                      aria-hidden={true}
                    />
                    <span>{item.label}</span>
                  </span>
                  {badgeCount > 0 && (
                    <span
                      aria-label={`${badgeCount} tin nhắn chưa đọc`}
                      className="inline-flex min-w-5 items-center justify-center rounded-full bg-danger px-1.5 py-0.5 text-[11px] font-bold leading-none text-white"
                    >
                      {badgeCount > 99 ? "99+" : badgeCount}
                    </span>
                  )}
                </Link>
              );
            })}

            {!isLoading && role === "USER" && user && (
              <Link
                href={`/profile/${encodeURIComponent(user.username)}`}
                aria-current={
                  isRouteActive(pathname, `/profile/${user.username}`)
                    ? "page"
                    : undefined
                }
                className="flex min-h-11 items-center gap-2.5 rounded-xl px-3.5 py-2.5 text-sm font-semibold text-ink-muted transition-colors hover:bg-surface-muted hover:text-ink"
              >
                <UserCircle2 className="h-4 w-4 shrink-0" aria-hidden={true} />
                <span>Hồ sơ cá nhân</span>
              </Link>
            )}
          </nav>

          <div className="mt-3 border-t border-line pt-3">
            {!isLoading && (!isAuthenticated || !user) ? (
              <div className="grid grid-cols-2 gap-2.5">
                <Link
                  href="/login"
                  className="inline-flex min-h-11 items-center justify-center gap-1.5 rounded-xl border border-line-strong bg-surface px-4 py-2.5 text-sm font-semibold text-ink transition-colors hover:bg-surface-muted"
                >
                  <LogIn className="h-4 w-4 text-brand" aria-hidden={true} />
                  <span>Đăng nhập</span>
                </Link>
                <Link
                  href="/register"
                  className="inline-flex min-h-11 items-center justify-center gap-1.5 rounded-xl bg-brand px-4 py-2.5 text-sm font-semibold text-on-brand transition-colors hover:bg-brand-hover"
                >
                  <UserPlus className="h-4 w-4" aria-hidden={true} />
                  <span>Đăng ký</span>
                </Link>
              </div>
            ) : !isLoading ? (
              <button
                type="button"
                onClick={handleLogout}
                disabled={loggingOut}
                className="flex min-h-11 w-full items-center justify-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-2.5 text-sm font-semibold text-rose-800 transition-colors hover:bg-rose-100 disabled:opacity-60"
              >
                <LogOut className="h-4 w-4" aria-hidden={true} />
                <span>{loggingOut ? "Đang thoát..." : "Đăng xuất"}</span>
              </button>
            ) : null}
          </div>
        </div>
      )}
    </header>
  );
}
