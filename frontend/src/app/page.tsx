"use client";

import { FormEvent, useCallback, useEffect, useState } from "react";
import {
  Activity,
  AlertCircle,
  Bot,
  CheckCircle2,
  RefreshCw,
  Send,
  Server,
  ShieldCheck,
  Sparkles,
} from "lucide-react";
import { RoleGuard } from "@/components/layout/RoleGuard";
import {
  StatusBadge,
  VISIBILITY_STATUS_CONFIG,
  VISIBILITY_STATUS_LIST,
} from "@/components/ui/StatusBadge";

// Chuẩn hóa base URL để tránh lặp /api/v1 dù biến môi trường có hoặc không kèm hậu tố
const RAW_API_BASE = (
  process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080"
).replace(/\/+$/, "");

const API_V1_BASE = RAW_API_BASE.endsWith("/api/v1")
  ? RAW_API_BASE
  : `${RAW_API_BASE}/api/v1`;

interface HealthData {
  status: string;
  service: string;
  database: string;
  aiService?: {
    status?: string;
    model_version?: string;
    threshold?: number;
  };
  timestamp?: string;
}

interface ModerationResult {
  schema_version: string;
  request_id: string;
  content_id: string;
  model_version: string;
  threshold: number;
  toxicity_score: number;
  ai_label: "CLEAN" | "TOXIC";
  suggested_action: "APPROVE" | "NEEDS_REVIEW";
  decision_authority: string;
  signals: string[];
  note: string;
  analyzed_at: string;
}

export default function HomePage() {
  const [health, setHealth] = useState<HealthData | null>(null);
  const [healthLoading, setHealthLoading] = useState(false);
  const [healthError, setHealthError] = useState<string | null>(null);
  const [text, setText] = useState("Bài viết này hay quá, cảm ơn bạn đã chia sẻ!");
  const [parentText, setParentText] = useState("");
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState<ModerationResult | null>(null);
  const [error, setError] = useState<string | null>(null);

  const loadHealth = useCallback(async () => {
    setHealthLoading(true);
    setHealthError(null);
    try {
      const res = await fetch(`${API_V1_BASE}/health`, { cache: "no-store" });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data: HealthData = await res.json();
      setHealth(data);
    } catch {
      setHealth(null);
      setHealthError("Chưa kết nối được Spring Boot API (cổng 8080)");
    } finally {
      setHealthLoading(false);
    }
  }, []);

  useEffect(() => {
    loadHealth();
  }, [loadHealth]);

  async function handleSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLoading(true);
    setError(null);
    try {
      const res = await fetch(`${API_V1_BASE}/moderation/preview`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          text,
          parentText: parentText.trim() ? parentText.trim() : null,
        }),
      });
      const data = await res.json();
      if (!res.ok) {
        throw new Error(data.message || `Lỗi HTTP ${res.status}`);
      }
      setResult(data as ModerationResult);
    } catch (err) {
      setResult(null);
      setError(
        err instanceof Error ? err.message : "Không thể gọi API kiểm duyệt"
      );
    } finally {
      setLoading(false);
    }
  }

  const aiReady = health?.aiService?.status === "ready";

  return (
    <RoleGuard allowedRoles={["USER"]} allowGuest>
    <main className="mx-auto w-full max-w-6xl space-y-6 px-4 py-6 sm:px-6 sm:py-8">
      {/* Khối giới thiệu ViKids */}
      <section className="rounded-3xl border border-line bg-gradient-to-br from-surface via-surface to-surface-muted p-6 shadow-card sm:p-8">
        <div className="flex flex-col gap-5 sm:flex-row sm:items-center sm:justify-between">
          <div className="max-w-2xl space-y-2">
            <span className="inline-flex items-center gap-1.5 rounded-full bg-sunny-soft px-3 py-1 text-xs font-bold text-amber-900">
              <Sparkles className="h-3.5 w-3.5 text-amber-600" aria-hidden="true" />
              <span>Nền tảng giao diện ViKids • Tailwind CSS</span>
            </span>
            <h1 className="text-2xl font-extrabold tracking-tight text-ink sm:text-3xl">
              Chào mừng đến với{" "}
              <span className="bg-gradient-to-b from-[#D89B22] via-[#B8770E] to-[#8A5308] bg-clip-text text-transparent">
                ViKids
              </span>{" "}
              Platform
            </h1>
            <p className="text-sm leading-relaxed text-ink-muted sm:text-base">
              Mạng xã hội an toàn dành cho trẻ em và học sinh Việt Nam — kết hợp{" "}
              <span className="font-semibold text-ink">AI nhận diện đa phương thức</span>{" "}
              (Văn bản, Ảnh OCR/Visual Safety, Ngữ cảnh) cùng{" "}
              <span className="font-semibold text-ink">Kiểm duyệt viên người Việt 24/7</span>.
            </p>
          </div>

          <button
            type="button"
            onClick={loadHealth}
            disabled={healthLoading}
            className="inline-flex min-h-11 shrink-0 items-center justify-center gap-2 rounded-xl border border-line-strong bg-surface px-4 py-2.5 text-sm font-semibold text-ink shadow-xs transition-colors duration-200 hover:bg-surface-muted disabled:opacity-60"
          >
            <RefreshCw
              className={`h-4 w-4 text-brand ${healthLoading ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
            <span>{healthLoading ? "Đang kiểm tra..." : "Kiểm tra lại kết nối"}</span>
          </button>
        </div>
      </section>

      {/* Trạng thái kết nối 3 tầng */}
      <section
        aria-label="Trạng thái kết nối 3 tầng hệ thống"
        className="grid grid-cols-1 gap-4 md:grid-cols-3"
      >
        <article className="rounded-2xl border border-line bg-surface p-5 shadow-card transition-shadow duration-200 hover:shadow-card-hover">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2.5">
              <span className="flex h-9 w-9 items-center justify-center rounded-xl bg-brand-soft text-brand">
                <Activity className="h-5 w-5" aria-hidden="true" />
              </span>
              <h2 className="text-base font-bold text-ink">1. Frontend</h2>
            </div>
            <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-800">
              <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
              Sẵn sàng
            </span>
          </div>
          <p className="mt-3 text-sm text-ink-muted">
            Next.js 15 App Router + TypeScript + Tailwind CSS, gọi REST API tới Social Backend.
          </p>
        </article>

        <article className="rounded-2xl border border-line bg-surface p-5 shadow-card transition-shadow duration-200 hover:shadow-card-hover">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2.5">
              <span className="flex h-9 w-9 items-center justify-center rounded-xl bg-brand-soft text-brand">
                <Server className="h-5 w-5" aria-hidden="true" />
              </span>
              <h2 className="text-base font-bold text-ink">2. Social API</h2>
            </div>
            {health ? (
              <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-800">
                <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                Sẵn sàng
              </span>
            ) : (
              <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2.5 py-0.5 text-xs font-semibold text-rose-800">
                <AlertCircle className="h-3.5 w-3.5" aria-hidden="true" />
                Ngoại tuyến
              </span>
            )}
          </div>
          <p className="mt-3 text-sm text-ink-muted">
            {health ? (
              <>
                Spring Boot 3.4.5 • Cơ sở dữ liệu:{" "}
                <strong className="font-semibold text-ink">{health.database}</strong>
              </>
            ) : (
              healthError ?? "Đang kiểm tra kết nối tới cổng 8080..."
            )}
          </p>
        </article>

        <article className="rounded-2xl border border-line bg-surface p-5 shadow-card transition-shadow duration-200 hover:shadow-card-hover">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2.5">
              <span className="flex h-9 w-9 items-center justify-center rounded-xl bg-brand-soft text-brand">
                <Bot className="h-5 w-5" aria-hidden="true" />
              </span>
              <h2 className="text-base font-bold text-ink">3. AI Service</h2>
            </div>
            {aiReady ? (
              <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-800">
                <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                Sẵn sàng
              </span>
            ) : (
              <span className="inline-flex items-center gap-1 rounded-full bg-amber-100 px-2.5 py-0.5 text-xs font-semibold text-amber-800">
                <AlertCircle className="h-3.5 w-3.5" aria-hidden="true" />
                Chưa kết nối
              </span>
            )}
          </div>
          <p className="mt-3 text-sm text-ink-muted">
            {aiReady ? (
              <>
                Model:{" "}
                <strong className="font-semibold text-ink">
                  {health?.aiService?.model_version}
                </strong>{" "}
                (ngưỡng {health?.aiService?.threshold})
              </>
            ) : (
              "Chưa kết nối tới Python FastAPI AI Service ở cổng 8000."
            )}
          </p>
        </article>
      </section>

      {/* Bảng minh họa 6 màu StatusBadge */}
      <section className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <div className="flex flex-col gap-1 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-center gap-2">
            <ShieldCheck className="h-5 w-5 text-brand" aria-hidden="true" />
            <h2 className="text-lg font-bold text-ink">
              Bộ nhãn trạng thái kiểm duyệt chuẩn (StatusBadge — 6 màu)
            </h2>
          </div>
          <span className="text-xs font-medium text-ink-muted">
            Đồng bộ theo docs/04-api-contracts.md
          </span>
        </div>

        <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {VISIBILITY_STATUS_LIST.map((status) => {
            const meta = VISIBILITY_STATUS_CONFIG[status];
            return (
              <div
                key={status}
                className="flex flex-col justify-between gap-2 rounded-xl border border-line bg-surface-muted/40 p-3.5"
              >
                <div className="flex items-center justify-between gap-2">
                  <StatusBadge status={status} size="md" />
                  <code className="rounded bg-surface px-1.5 py-0.5 text-[11px] font-medium text-ink-muted">
                    {status}
                  </code>
                </div>
                <p className="text-xs text-ink-muted">{meta.description}</p>
              </div>
            );
          })}
        </div>
      </section>

      {/* Sandbox kiểm thử luồng AI End-to-End */}
      <section className="rounded-2xl border border-line bg-surface p-5 shadow-card sm:p-6">
        <h2 className="text-lg font-bold text-ink">
          Thử nghiệm luồng kết nối End-to-End (Base Sandbox)
        </h2>
        <p className="mt-1 text-sm text-ink-muted">
          Luồng chạy:{" "}
          <strong className="font-semibold text-ink">Next.js</strong> →{" "}
          <strong className="font-semibold text-ink">
            Spring Boot (/api/v1/moderation/preview)
          </strong>{" "}
          →{" "}
          <strong className="font-semibold text-ink">
            Python AI (/api/v1/moderate)
          </strong>
        </p>

        <form onSubmit={handleSubmit} className="mt-5 space-y-4">
          <div>
            <label
              htmlFor="comment-text"
              className="mb-1.5 block text-sm font-semibold text-ink"
            >
              Nội dung bình luận / bài viết mẫu
            </label>
            <textarea
              id="comment-text"
              rows={3}
              value={text}
              onChange={(e) => setText(e.target.value)}
              required
              className="w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
          </div>

          <div>
            <label
              htmlFor="parent-text"
              className="mb-1.5 block text-sm font-semibold text-ink"
            >
              Bình luận cha / ngữ cảnh (tùy chọn)
            </label>
            <input
              id="parent-text"
              type="text"
              value={parentText}
              onChange={(e) => setParentText(e.target.value)}
              placeholder="Ví dụ: Nội dung bình luận trước đó để phân tích ngữ cảnh..."
              className="w-full rounded-xl border border-line-strong bg-surface px-3.5 py-2.5 text-sm text-ink placeholder:text-ink-muted/70 transition-colors focus:border-brand focus:outline-none focus:ring-2 focus:ring-brand/20"
            />
          </div>

          <button
            type="submit"
            disabled={loading}
            className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-brand px-5 py-2.5 text-sm font-semibold text-on-brand shadow-xs transition-colors duration-200 hover:bg-brand-hover disabled:opacity-60"
          >
            <Send className="h-4 w-4" aria-hidden="true" />
            <span>{loading ? "Đang gửi phân tích..." : "Kiểm thử luồng AI"}</span>
          </button>
        </form>

        {error && (
          <div
            role="alert"
            className="mt-4 rounded-xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-900"
          >
            <div className="flex items-center gap-2 font-semibold text-rose-800">
              <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>Không thể hoàn tất kiểm thử</span>
            </div>
            <p className="mt-1">{error}</p>
          </div>
        )}

        {result && (
          <div className="mt-4 rounded-xl border border-line bg-surface-muted/50 p-4">
            <div className="flex flex-wrap items-center gap-2">
              <StatusBadge
                status={
                  result.ai_label === "TOXIC" ? "PUBLISHED_FLAGGED" : "PUBLISHED"
                }
                size="md"
                labelOverride={`${result.ai_label} — ${result.suggested_action}`}
              />
            </div>

            <dl className="mt-3 grid grid-cols-2 gap-3 text-sm sm:grid-cols-4">
              <div className="rounded-lg bg-surface p-2.5 border border-line">
                <dt className="text-xs text-ink-muted">Điểm toxic</dt>
                <dd className="font-bold text-ink">{result.toxicity_score}</dd>
              </div>
              <div className="rounded-lg bg-surface p-2.5 border border-line">
                <dt className="text-xs text-ink-muted">Ngưỡng</dt>
                <dd className="font-bold text-ink">{result.threshold}</dd>
              </div>
              <div className="rounded-lg bg-surface p-2.5 border border-line">
                <dt className="text-xs text-ink-muted">Model</dt>
                <dd className="font-bold text-ink">{result.model_version}</dd>
              </div>
              <div className="rounded-lg bg-surface p-2.5 border border-line">
                <dt className="text-xs text-ink-muted">Quyền hạn</dt>
                <dd className="font-bold text-ink">{result.decision_authority}</dd>
              </div>
            </dl>

            {result.signals.length > 0 && (
              <p className="mt-3 text-xs text-ink-muted">
                Tín hiệu phát hiện:{" "}
                <span className="font-semibold text-ink">
                  {result.signals.join(", ")}
                </span>
              </p>
            )}
            <p className="mt-1.5 text-xs text-ink-muted">{result.note}</p>
          </div>
        )}
      </section>
    </main>
    </RoleGuard>
  );
}
