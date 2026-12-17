"use client";

import { FormEvent, useCallback, useEffect, useState } from "react";

const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";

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
  const [healthError, setHealthError] = useState<string | null>(null);
  const [text, setText] = useState("Bài viết này hay quá, cảm ơn bạn đã chia sẻ!");
  const [parentText, setParentText] = useState("");
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState<ModerationResult | null>(null);
  const [error, setError] = useState<string | null>(null);

  const loadHealth = useCallback(async () => {
    setHealthError(null);
    try {
      const res = await fetch(`${API_BASE}/api/v1/health`, { cache: "no-store" });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data: HealthData = await res.json();
      setHealth(data);
    } catch {
      setHealth(null);
      setHealthError("Chưa kết nối được Spring Boot API (cổng 8080)");
    }
  }, []);

  useEffect(() => {
    loadHealth();
  }, [loadHealth]);

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setLoading(true);
    setError(null);
    try {
      const res = await fetch(`${API_BASE}/api/v1/moderation/preview`, {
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
      setResult(data);
    } catch (err) {
      setResult(null);
      setError(err instanceof Error ? err.message : "Không thể gọi API kiểm duyệt");
    } finally {
      setLoading(false);
    }
  }

  const aiReady = health?.aiService?.status === "ready";

  return (
    <main className="container">
      <div className="header">
        <div>
          <h1>ViKids Platform</h1>
          <p className="subtitle">
            Mạng xã hội an toàn dành cho trẻ em Việt Nam — Next.js + Java Spring Boot + Python FastAPI AI + PostgreSQL
          </p>
        </div>
        <button type="button" className="btn btn-secondary" onClick={loadHealth}>
          Kiểm tra lại kết nối
        </button>
      </div>

      <section className="grid">
        <div className="card">
          <h3>1. Frontend (Next.js)</h3>
          <span className="badge badge-ok">Ready</span>
          <p className="note">App Router + TypeScript, gọi REST API tới Social Backend.</p>
        </div>

        <div className="card">
          <h3>2. Social API (Spring Boot)</h3>
          {health ? (
            <>
              <span className="badge badge-ok">Ready</span>
              <p className="note">Database: <strong>{health.database}</strong></p>
            </>
          ) : (
            <>
              <span className="badge badge-err">Offline</span>
              <p className="note">{healthError ?? "Đang kiểm tra..."}</p>
            </>
          )}
        </div>

        <div className="card">
          <h3>3. AI Service (FastAPI)</h3>
          {aiReady ? (
            <>
              <span className="badge badge-ok">Ready</span>
              <p className="note">
                Model: <strong>{health?.aiService?.model_version}</strong> (ngưỡng {health?.aiService?.threshold})
              </p>
            </>
          ) : (
            <>
              <span className="badge badge-warn">Unreachable</span>
              <p className="note">Chưa kết nối tới Python AI Service ở cổng 8000.</p>
            </>
          )}
        </div>
      </section>

      <section className="card">
        <h2>Thử nghiệm luồng kết nối End-to-End (Base Sandbox)</h2>
        <p className="subtitle" style={{ marginBottom: 16 }}>
          Luồng chạy: <strong>Next.js</strong> → <strong>Spring Boot (/api/v1/moderation/preview)</strong> →{" "}
          <strong>Python AI (/api/v1/moderate)</strong>
        </p>

        <form onSubmit={handleSubmit}>
          <label className="label" htmlFor="comment-text">
            Nội dung bình luận / bài viết mẫu
          </label>
          <textarea
            id="comment-text"
            className="textarea"
            value={text}
            onChange={(e) => setText(e.target.value)}
            required
          />

          <label className="label" htmlFor="parent-text">
            Bình luận cha / ngữ cảnh (tùy chọn)
          </label>
          <input
            id="parent-text"
            className="input"
            value={parentText}
            onChange={(e) => setParentText(e.target.value)}
            placeholder="Ví dụ: Nội dung bình luận trước đó để phân tích ngữ cảnh ở giai đoạn sau..."
          />

          <button type="submit" className="btn" disabled={loading}>
            {loading ? "Đang gửi phân tích..." : "Kiểm thử luồng AI"}
          </button>
        </form>

        {error && (
          <div className="result-box" style={{ borderColor: "#fca5a5" }}>
            <span className="badge badge-err">Lỗi</span>
            <p style={{ margin: "8px 0 0" }}>{error}</p>
          </div>
        )}

        {result && (
          <div className="result-box">
            <div>
              <span className={`badge ${result.ai_label === "TOXIC" ? "badge-warn" : "badge-ok"}`}>
                {result.ai_label} — {result.suggested_action}
              </span>
            </div>
            <div className="meta-row">
              <span>Điểm toxic: <strong>{result.toxicity_score}</strong></span>
              <span>Ngưỡng: <strong>{result.threshold}</strong></span>
              <span>Model: <strong>{result.model_version}</strong></span>
              <span>Quyền hạn: <strong>{result.decision_authority}</strong></span>
            </div>
            {result.signals.length > 0 && (
              <p className="note">Tín hiệu phát hiện: {result.signals.join(", ")}</p>
            )}
            <p className="note">{result.note}</p>
          </div>
        )}
      </section>
    </main>
  );
}
