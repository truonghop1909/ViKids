import Image from "next/image";
import Link from "next/link";
import { Sparkles } from "lucide-react";

/**
 * Khung thanh điều hướng nền ViKids (P2-01).
 * Tích hợp trạng thái đăng nhập, menu theo vai trò và badge tin nhắn chưa đọc sẽ nối ở P2-11 / P2-13.
 */
export function Navbar() {
  return (
    <header className="sticky top-0 z-40 border-b border-line bg-surface/90 backdrop-blur-md">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-4 px-4 sm:px-6">
        <Link
          href="/"
          className="group flex items-center gap-2.5 rounded-xl py-1 pr-2 transition-opacity hover:opacity-90"
        >
          <Image
            src="/logo-vikids-icon.png"
            alt="Logo ViKids"
            width={42}
            height={42}
            priority
            className="h-10 w-10 shrink-0 object-contain drop-shadow-xs transition-transform duration-200 group-hover:scale-105"
          />
          <div className="leading-tight">
            {/* Đồng bộ sắc vàng ánh kim với icon chữ V của logo ViKids */}
            <span className="block bg-gradient-to-b from-[#D89B22] via-[#B8770E] to-[#8A5308] bg-clip-text font-display text-xl font-extrabold tracking-tight text-transparent">
              ViKids
            </span>
            <span className="hidden text-xs font-medium text-ink-muted sm:block">
              Mạng xã hội an toàn cho học sinh Việt Nam
            </span>
          </div>
        </Link>

        <div className="flex items-center gap-2.5">
          <span className="inline-flex items-center gap-1.5 rounded-full border border-blue-200 bg-brand-soft/70 px-3 py-1 text-xs font-semibold text-blue-800">
            <Sparkles className="h-3.5 w-3.5 text-brand" aria-hidden="true" />
            <span>AI + Kiểm duyệt viên 24/7</span>
          </span>
        </div>
      </div>
    </header>
  );
}
