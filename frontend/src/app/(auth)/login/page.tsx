import { Suspense } from "react";
import type { Metadata } from "next";
import { LoginForm } from "@/features/auth/LoginForm";

export const metadata: Metadata = {
  title: "Đăng nhập | ViKids Platform",
  description:
    "Đăng nhập vào mạng xã hội an toàn ViKids dành cho học sinh Việt Nam.",
};

function LoginFormFallback() {
  return (
    <div
      role="status"
      aria-live="polite"
      className="w-full max-w-md space-y-4 rounded-3xl border border-line bg-surface p-6 shadow-card sm:p-8"
    >
      <div className="mx-auto h-6 w-40 animate-pulse rounded-full bg-surface-muted" />
      <div className="h-11 w-full animate-pulse rounded-xl bg-surface-muted" />
      <div className="h-11 w-full animate-pulse rounded-xl bg-surface-muted" />
      <div className="h-11 w-full animate-pulse rounded-xl bg-brand-soft" />
    </div>
  );
}

export default function LoginPage() {
  return (
    <main className="mx-auto flex min-h-[calc(100vh-8rem)] w-full max-w-6xl items-center justify-center px-4 py-10 sm:px-6">
      <Suspense fallback={<LoginFormFallback />}>
        <LoginForm />
      </Suspense>
    </main>
  );
}
