import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "ViKids Platform — Mạng xã hội an toàn cho trẻ em Việt Nam",
  description: "Mạng xã hội an toàn dành cho trẻ em Việt Nam tích hợp AI kiểm duyệt đa phương thức theo ngữ cảnh và đội ngũ Kiểm duyệt viên 24/7",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="vi">
      <body>{children}</body>
    </html>
  );
}
