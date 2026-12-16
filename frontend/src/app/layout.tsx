import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "ShieldVI Platform — Base Project",
  description: "Hệ thống mạng xã hội tích hợp AI phát hiện nội dung độc hại và bắt nạt trực tuyến tiếng Việt",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="vi">
      <body>{children}</body>
    </html>
  );
}
