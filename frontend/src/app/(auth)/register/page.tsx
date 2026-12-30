import type { Metadata } from "next";
import { RegisterForm } from "@/features/auth/RegisterForm";

export const metadata: Metadata = {
  title: "Đăng ký | ViKids Platform",
  description:
    "Tạo tài khoản miễn phí trên mạng xã hội an toàn ViKids cho học sinh Việt Nam.",
};

export default function RegisterPage() {
  return (
    <main className="mx-auto flex min-h-[calc(100vh-8rem)] w-full max-w-6xl items-center justify-center px-4 py-10 sm:px-6">
      <RegisterForm />
    </main>
  );
}
