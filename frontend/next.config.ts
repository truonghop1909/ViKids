import type { NextConfig } from "next";

const DEFAULT_LOCAL_API_ORIGINS = [
  "http://localhost:8080",
  "http://127.0.0.1:8080",
] as const;

/**
 * Trích danh sách origin Social API (:8080) hợp lệ cho CSP connect-src & img-src.
 * Tuyệt đối không mở cổng AI Service hay lộ token nội bộ ở tầng Client (RULE-S01, RULE-S03, RULE-S04).
 */
function resolveApiOrigins(): string[] {
  const raw = process.env.NEXT_PUBLIC_API_BASE_URL?.trim();
  if (!raw) {
    return [...DEFAULT_LOCAL_API_ORIGINS];
  }

  try {
    const parsed = new URL(raw);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
      return [...DEFAULT_LOCAL_API_ORIGINS];
    }
    const origins = new Set<string>([parsed.origin]);
    const portSuffix = parsed.port ? `:${parsed.port}` : "";

    if (parsed.hostname === "localhost") {
      origins.add(`${parsed.protocol}//127.0.0.1${portSuffix}`);
    } else if (parsed.hostname === "127.0.0.1") {
      origins.add(`${parsed.protocol}//localhost${portSuffix}`);
    }

    return Array.from(origins);
  } catch {
    return [...DEFAULT_LOCAL_API_ORIGINS];
  }
}

function buildContentSecurityPolicy(): string {
  const isDev = process.env.NODE_ENV !== "production";
  const apiOrigins = resolveApiOrigins().join(" ");

  const scriptSrc = isDev
    ? "script-src 'self' 'unsafe-inline' 'unsafe-eval'"
    : "script-src 'self' 'unsafe-inline'";

  // Cho phép WebSocket cục bộ chỉ ở môi trường dev phục vụ Next.js Fast Refresh / HMR
  const connectSrc = isDev
    ? `connect-src 'self' ${apiOrigins} ws: wss:`
    : `connect-src 'self' ${apiOrigins}`;

  return [
    "default-src 'self'",
    scriptSrc,
    "style-src 'self' 'unsafe-inline'",
    `img-src 'self' data: blob: ${apiOrigins}`,
    "font-src 'self' data:",
    connectSrc,
    "object-src 'none'",
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
  ].join("; ");
}

const nextConfig: NextConfig = {
  reactStrictMode: true,
  async headers() {
    const csp = buildContentSecurityPolicy();
    return [
      {
        source: "/(.*)",
        headers: [
          { key: "Content-Security-Policy", value: csp },
          { key: "X-Frame-Options", value: "DENY" },
          { key: "X-Content-Type-Options", value: "nosniff" },
          { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
          {
            key: "Permissions-Policy",
            value: "camera=(), microphone=(), geolocation=()",
          },
        ],
      },
    ];
  },
};

export default nextConfig;
