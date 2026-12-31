import type { Metadata, Viewport } from "next";
import type { ReactNode } from "react";
import { Navbar } from "@/components/layout/Navbar";
import { AuthProvider } from "@/components/providers/AuthProvider";
import { SseProvider } from "@/components/providers/SseProvider";
import "./globals.css";

export const metadata: Metadata = {
  title: "ViKids Platform — Mạng xã hội an toàn cho trẻ em Việt Nam",
  description:
    "Mạng xã hội an toàn dành cho trẻ em Việt Nam tích hợp AI kiểm duyệt đa phương thức theo ngữ cảnh và đội ngũ Kiểm duyệt viên 24/7.",
};

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  themeColor: "#2563eb",
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="vi">
      <body className="flex min-h-screen flex-col bg-background text-ink antialiased">
        <AuthProvider>
          <SseProvider>
            <Navbar />
            <div className="flex-1">{children}</div>
            <footer className="border-t border-line bg-surface/80 py-5">
              <div className="mx-auto flex max-w-6xl flex-col items-center justify-between gap-2 px-4 text-center text-xs text-ink-muted sm:flex-row sm:px-6 sm:text-left">
                <p className="font-semibold text-ink">
                  ViKids Platform — Không gian mạng xã hội an toàn cho trẻ em Việt Nam
                </p>
                <p>
                  Bảo vệ chủ động bằng AI 3 trọng tâm &amp; Kiểm duyệt viên người Việt 24/7
                </p>
              </div>
            </footer>
          </SseProvider>
        </AuthProvider>
      </body>
    </html>
  );
}
