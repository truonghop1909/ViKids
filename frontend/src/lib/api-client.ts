import type { ApiErrorBody } from "@/lib/types/auth";

export const AUTH_TOKEN_STORAGE_KEY = "vikids.auth.token";

const DEFAULT_API_BASE = "http://localhost:8080";

/**
 * Chuẩn hóa NEXT_PUBLIC_API_BASE_URL bất kể có hay không có hậu tố /api/v1.
 * Frontend chỉ giao tiếp Social API (Spring Boot), tuyệt đối không gọi trực tiếp AI Service hay chứa token nội bộ (RULE-S01, RULE-S03).
 */
function normalizeApiBase(rawBase: string | undefined): {
  apiOrigin: string;
  apiV1Base: string;
} {
  const cleaned = (rawBase?.trim() || DEFAULT_API_BASE).replace(/\/+$/, "");
  if (cleaned.endsWith("/api/v1")) {
    return {
      apiOrigin: cleaned.slice(0, -"/api/v1".length),
      apiV1Base: cleaned,
    };
  }
  return {
    apiOrigin: cleaned,
    apiV1Base: `${cleaned}/api/v1`,
  };
}

const normalizedConfig = normalizeApiBase(process.env.NEXT_PUBLIC_API_BASE_URL);

export const API_ORIGIN: string = normalizedConfig.apiOrigin;
export const API_V1_BASE: string = normalizedConfig.apiV1Base;

export type QueryParamValue =
  | string
  | number
  | boolean
  | null
  | undefined;

export interface ApiRequestOptions {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  query?: Record<string, QueryParamValue>;
  body?: unknown;
  idempotencyKey?: string;
  token?: string | null;
  skipAuth?: boolean;
  headers?: Record<string, string>;
  signal?: AbortSignal;
  cache?: RequestCache;
}

export interface ApiResponseWithMeta<T> {
  data: T;
  status: number;
  requestId: string;
  idempotencyReplayed: boolean;
}

export type UnauthorizedHandler = (error: ApiError, path: string) => void;

let unauthorizedHandler: UnauthorizedHandler | null = null;

/**
 * Đăng ký callback tự dọn phiên đăng nhập khi nhận 401 UNAUTHORIZED (JWT hết hạn, bị thu hồi hoặc tài khoản SUSPENDED).
 */
export function registerUnauthorizedHandler(
  handler: UnauthorizedHandler | null
): () => void {
  unauthorizedHandler = handler;
  return () => {
    if (unauthorizedHandler === handler) {
      unauthorizedHandler = null;
    }
  };
}

export function getStoredAccessToken(): string | null {
  if (typeof window === "undefined") {
    return null;
  }
  try {
    return window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function setStoredAccessToken(token: string | null): void {
  if (typeof window === "undefined") {
    return;
  }
  try {
    if (token) {
      window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, token);
    } else {
      window.localStorage.removeItem(AUTH_TOKEN_STORAGE_KEY);
    }
  } catch {
    // Bỏ qua nếu trình duyệt chặn storage trong chế độ riêng tư nghiêm ngặt
  }
}

export function generateUuidV4(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }

  if (
    typeof crypto !== "undefined" &&
    typeof crypto.getRandomValues === "function"
  ) {
    const bytes = new Uint8Array(16);
    crypto.getRandomValues(bytes);
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0"));
    return [
      hex.slice(0, 4).join(""),
      hex.slice(4, 6).join(""),
      hex.slice(6, 8).join(""),
      hex.slice(8, 10).join(""),
      hex.slice(10, 16).join(""),
    ].join("-");
  }

  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (char) => {
    const rand = Math.floor(Math.random() * 16);
    const value = char === "x" ? rand : (rand & 0x3) | 0x8;
    return value.toString(16);
  });
}

/**
 * Chuyển đường dẫn media tương đối (/api/v1/media/{id}) thành URL tuyệt đối trỏ về Social API.
 * Giữ nguyên các đường dẫn preset tĩnh (/presets/...), blob: hoặc data:.
 */
export function resolveApiMediaUrl(
  url: string | null | undefined
): string | null {
  if (!url) {
    return null;
  }
  if (
    url.startsWith("http://") ||
    url.startsWith("https://") ||
    url.startsWith("blob:") ||
    url.startsWith("data:") ||
    url.startsWith("/presets/")
  ) {
    return url;
  }
  if (url.startsWith("/")) {
    return `${API_ORIGIN}${url}`;
  }
  return `${API_ORIGIN}/${url}`;
}

export function formatWaitDuration(seconds: number): string {
  const safeSeconds = Math.max(1, Math.ceil(seconds));
  if (safeSeconds < 60) {
    return `${safeSeconds} giây`;
  }
  const minutes = Math.floor(safeSeconds / 60);
  const remainSeconds = safeSeconds % 60;
  if (minutes < 60) {
    return remainSeconds > 0
      ? `${minutes} phút ${remainSeconds} giây`
      : `${minutes} phút`;
  }
  const hours = Math.floor(minutes / 60);
  const remainMinutes = minutes % 60;
  return remainMinutes > 0 ? `${hours} giờ ${remainMinutes} phút` : `${hours} giờ`;
}

function parseRetryAfterHeader(headerValue: string | null): number | null {
  if (!headerValue) {
    return null;
  }
  const trimmed = headerValue.trim();
  const asNumber = Number(trimmed);
  if (Number.isFinite(asNumber) && asNumber > 0) {
    return Math.ceil(asNumber);
  }
  const parsedDateMs = Date.parse(trimmed);
  if (!Number.isNaN(parsedDateMs)) {
    const diffSeconds = Math.ceil((parsedDateMs - Date.now()) / 1000);
    return diffSeconds > 0 ? diffSeconds : null;
  }
  return null;
}

function stripValidationFieldPrefix(message: string): string {
  // Chuyển "username: Tên đăng nhập..." từ MethodArgumentNotValidException thành câu thân thiện hơn
  const match = /^[a-zA-Z0-9_.]+\s*:\s*(.+)$/.exec(message.trim());
  return match ? match[1].trim() : message.trim();
}

function isLoginPath(path: string): boolean {
  const cleanPath = path.split("?")[0];
  return cleanPath === "/auth/login" || cleanPath === "auth/login";
}

function isLogoutPath(path: string): boolean {
  const cleanPath = path.split("?")[0];
  return cleanPath === "/auth/logout" || cleanPath === "auth/logout";
}

function isAccountLockedLoginMessage(message: string): boolean {
  const lower = message.toLowerCase();
  return (
    lower.includes("tạm khóa") ||
    lower.includes("khóa") ||
    lower.includes("tạm ngưng") ||
    lower.includes("suspended")
  );
}

/**
 * Việt hóa toàn bộ mã lỗi chuẩn từ Backend thành thông báo thân thiện, dễ hiểu với học sinh.
 */
export function buildFriendlyErrorMessage(params: {
  status: number;
  errorCode: string;
  serverMessage: string;
  retryAfterSeconds: number | null;
  path: string;
}): string {
  const { status, errorCode, serverMessage, retryAfterSeconds, path } = params;
  const trimmedServerMessage = serverMessage.trim();

  if (errorCode === "NETWORK_ERROR") {
    return "Không thể kết nối đến máy chủ ViKids. Bạn kiểm tra lại mạng rồi thử lại nhé.";
  }

  switch (errorCode) {
    case "VALIDATION_ERROR": {
      const cleaned = stripValidationFieldPrefix(trimmedServerMessage);
      return cleaned || "Thông tin bạn nhập chưa đúng, hãy kiểm tra lại nhé.";
    }
    case "UNAUTHORIZED": {
      if (isLoginPath(path)) {
        if (isAccountLockedLoginMessage(trimmedServerMessage)) {
          return trimmedServerMessage.toLowerCase() === "suspended"
            ? "Tài khoản của bạn hiện đang bị tạm khóa. Vui lòng liên hệ quản trị viên ViKids nhé."
            : trimmedServerMessage;
        }
        return "Tên đăng nhập hoặc mật khẩu chưa đúng. Bạn kiểm tra lại nhé.";
      }
      return "Phiên đăng nhập đã hết hạn hoặc tài khoản tạm ngưng. Vui lòng đăng nhập lại nhé.";
    }
    case "FORBIDDEN": {
      if (
        trimmedServerMessage &&
        trimmedServerMessage !== "Bạn không có quyền thực hiện thao tác này"
      ) {
        return trimmedServerMessage;
      }
      return "Bạn không có quyền xem hoặc thực hiện thao tác này.";
    }
    case "NOT_FOUND": {
      if (
        trimmedServerMessage &&
        trimmedServerMessage !== "Không tìm thấy tài nguyên yêu cầu"
      ) {
        return trimmedServerMessage;
      }
      return "Nội dung hoặc tài khoản bạn tìm không còn tồn tại hoặc đã bị ẩn.";
    }
    case "IDEMPOTENCY_CONFLICT":
      return "Yêu cầu này đã được gửi trước đó với nội dung khác. Bạn thử tải lại trang nhé.";
    case "CLAIM_CONFLICT":
      return "Mục này đang được kiểm duyệt viên khác xử lý. Bạn hãy chọn mục tiếp theo nhé.";
    case "CONFLICT":
      return (
        trimmedServerMessage ||
        "Dữ liệu vừa thay đổi hoặc bị trùng lặp. Bạn thử tải lại trang nhé."
      );
    case "PAYLOAD_TOO_LARGE":
      return "Ảnh bạn chọn vượt quá giới hạn cho phép (tối đa 20MB). Hãy chọn ảnh nhẹ hơn nhé.";
    case "UNSUPPORTED_MEDIA_TYPE":
      return "Định dạng tệp chưa được hỗ trợ. ViKids chỉ nhận ảnh JPG, PNG hoặc WebP nhé.";
    case "TOO_MANY_REQUESTS": {
      if (retryAfterSeconds !== null) {
        const waitText = formatWaitDuration(retryAfterSeconds);
        if (isLoginPath(path)) {
          return `Bạn nhập sai hơi nhiều lần rồi. Hãy chờ khoảng ${waitText} rồi đăng nhập lại nhé.`;
        }
        return `Bạn thao tác hơi nhanh rồi! Hãy chờ khoảng ${waitText} rồi thử lại nhé.`;
      }
      return (
        trimmedServerMessage ||
        "Bạn thao tác hơi nhanh rồi! Hãy chờ một lát rồi thử lại nhé."
      );
    }
    case "AI_SERVICE_UNAVAILABLE":
      return "Hệ thống kiểm duyệt thông minh đang bận tạm thời. Bạn chờ một chút rồi thử lại nhé.";
    case "INTERNAL_ERROR":
      return "Hệ thống ViKids đang gặp sự cố tạm thời. Bạn chờ một chút rồi thử lại nhé.";
    default: {
      if (status === 401) {
        if (isLoginPath(path)) {
          if (isAccountLockedLoginMessage(trimmedServerMessage)) {
            return trimmedServerMessage.toLowerCase() === "suspended"
              ? "Tài khoản của bạn hiện đang bị tạm khóa. Vui lòng liên hệ quản trị viên ViKids nhé."
              : trimmedServerMessage;
          }
          return "Tên đăng nhập hoặc mật khẩu chưa đúng. Bạn kiểm tra lại nhé.";
        }
        return "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại nhé.";
      }
      if (status === 403) {
        return "Bạn không có quyền xem hoặc thực hiện thao tác này.";
      }
      if (status === 404) {
        return "Nội dung hoặc tài khoản bạn tìm không còn tồn tại hoặc đã bị ẩn.";
      }
      if (status === 429) {
        return retryAfterSeconds !== null
          ? `Bạn thao tác hơi nhanh rồi! Hãy chờ khoảng ${formatWaitDuration(retryAfterSeconds)} rồi thử lại nhé.`
          : "Bạn thao tác hơi nhanh rồi! Hãy chờ một lát rồi thử lại nhé.";
      }
      if (status >= 500) {
        return "Hệ thống ViKids đang gặp sự cố tạm thời. Bạn chờ một chút rồi thử lại nhé.";
      }
      return (
        trimmedServerMessage ||
        "Đã có lỗi xảy ra. Bạn vui lòng thử lại sau nhé."
      );
    }
  }
}

export class ApiError extends Error {
  readonly status: number;
  readonly errorCode: string;
  readonly serverMessage: string;
  readonly friendlyMessage: string;
  readonly retryAfterSeconds: number | null;
  readonly timestamp: string | null;
  readonly requestId: string;

  constructor(params: {
    status: number;
    errorCode: string;
    serverMessage: string;
    friendlyMessage: string;
    retryAfterSeconds: number | null;
    timestamp: string | null;
    requestId: string;
  }) {
    super(params.friendlyMessage);
    this.name = "ApiError";
    this.status = params.status;
    this.errorCode = params.errorCode;
    this.serverMessage = params.serverMessage;
    this.friendlyMessage = params.friendlyMessage;
    this.retryAfterSeconds = params.retryAfterSeconds;
    this.timestamp = params.timestamp;
    this.requestId = params.requestId;
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}

export function getFriendlyErrorMessage(
  error: unknown,
  fallback = "Đã có lỗi xảy ra. Bạn vui lòng thử lại sau nhé."
): string {
  if (isApiError(error)) {
    return error.friendlyMessage;
  }
  if (error instanceof Error && error.message.trim()) {
    return error.message;
  }
  return fallback;
}

function buildUrl(path: string, query?: Record<string, QueryParamValue>): string {
  const normalizedPath = path.startsWith("/") ? path : `/${path}`;
  const baseUrl = `${API_V1_BASE}${normalizedPath}`;
  if (!query) {
    return baseUrl;
  }

  const searchParams = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value === undefined || value === null || value === "") {
      continue;
    }
    searchParams.set(key, String(value));
  }

  const queryString = searchParams.toString();
  return queryString ? `${baseUrl}?${queryString}` : baseUrl;
}

function parseErrorPayload(raw: unknown): Partial<ApiErrorBody> {
  if (!raw || typeof raw !== "object") {
    return {};
  }
  const record = raw as Record<string, unknown>;
  return {
    error: typeof record.error === "string" ? record.error : undefined,
    message: typeof record.message === "string" ? record.message : undefined,
    timestamp:
      typeof record.timestamp === "string" ? record.timestamp : undefined,
  };
}

function defaultErrorCodeForStatus(status: number): string {
  switch (status) {
    case 400:
      return "VALIDATION_ERROR";
    case 401:
      return "UNAUTHORIZED";
    case 403:
      return "FORBIDDEN";
    case 404:
      return "NOT_FOUND";
    case 409:
      return "CONFLICT";
    case 413:
      return "PAYLOAD_TOO_LARGE";
    case 415:
      return "UNSUPPORTED_MEDIA_TYPE";
    case 429:
      return "TOO_MANY_REQUESTS";
    case 503:
      return "AI_SERVICE_UNAVAILABLE";
    default:
      return status >= 500 ? "INTERNAL_ERROR" : "UNKNOWN_ERROR";
  }
}

export async function requestWithMeta<T>(
  path: string,
  options: ApiRequestOptions = {}
): Promise<ApiResponseWithMeta<T>> {
  const {
    method = "GET",
    query,
    body,
    idempotencyKey,
    token,
    skipAuth = false,
    headers: customHeaders,
    signal,
    cache = "no-store",
  } = options;

  const requestId = generateUuidV4();
  const headers = new Headers(customHeaders);
  headers.set("X-Request-Id", requestId);

  const effectiveToken =
    skipAuth ? null : token !== undefined ? token : getStoredAccessToken();
  if (effectiveToken) {
    headers.set("Authorization", `Bearer ${effectiveToken}`);
  }

  if (idempotencyKey) {
    headers.set("Idempotency-Key", idempotencyKey);
  }

  let fetchBody: BodyInit | undefined;
  const isFormData =
    typeof FormData !== "undefined" && body instanceof FormData;

  if (isFormData) {
    fetchBody = body;
    // Để trình duyệt tự đặt multipart/form-data kèm boundary
    headers.delete("Content-Type");
  } else if (body !== undefined) {
    if (!headers.has("Content-Type")) {
      headers.set("Content-Type", "application/json");
    }
    fetchBody = typeof body === "string" ? body : JSON.stringify(body);
  }

  const url = buildUrl(path, query);
  let response: Response;

  try {
    response = await fetch(url, {
      method,
      headers,
      body: fetchBody,
      signal,
      cache,
    });
  } catch (err) {
    if (err instanceof DOMException && err.name === "AbortError") {
      throw err;
    }
    const friendlyMessage = buildFriendlyErrorMessage({
      status: 0,
      errorCode: "NETWORK_ERROR",
      serverMessage: err instanceof Error ? err.message : "",
      retryAfterSeconds: null,
      path,
    });
    throw new ApiError({
      status: 0,
      errorCode: "NETWORK_ERROR",
      serverMessage: err instanceof Error ? err.message : "Network error",
      friendlyMessage,
      retryAfterSeconds: null,
      timestamp: new Date().toISOString(),
      requestId,
    });
  }

  const responseRequestId = response.headers.get("X-Request-Id") ?? requestId;
  const idempotencyReplayed =
    response.headers.get("Idempotency-Replayed") === "true";

  if (!response.ok) {
    let parsedPayload: Partial<ApiErrorBody> = {};
    const contentType = response.headers.get("Content-Type") ?? "";
    if (contentType.includes("application/json")) {
      try {
        parsedPayload = parseErrorPayload(await response.json());
      } catch {
        parsedPayload = {};
      }
    }

    const errorCode =
      parsedPayload.error || defaultErrorCodeForStatus(response.status);
    const serverMessage = parsedPayload.message ?? "";
    const retryAfterSeconds = parseRetryAfterHeader(
      response.headers.get("Retry-After")
    );
    const friendlyMessage = buildFriendlyErrorMessage({
      status: response.status,
      errorCode,
      serverMessage,
      retryAfterSeconds,
      path,
    });

    const apiError = new ApiError({
      status: response.status,
      errorCode,
      serverMessage,
      friendlyMessage,
      retryAfterSeconds,
      timestamp: parsedPayload.timestamp ?? null,
      requestId: responseRequestId,
    });

    // Tự dọn phiên khi 401 xảy ra trên phiên đã gắn JWT; không kích hoạt tại /auth/login hay /auth/logout
    if (
      response.status === 401 &&
      Boolean(effectiveToken) &&
      !isLoginPath(path) &&
      !isLogoutPath(path) &&
      unauthorizedHandler
    ) {
      unauthorizedHandler(apiError, path);
    }

    throw apiError;
  }

  if (response.status === 204) {
    return {
      data: undefined as T,
      status: response.status,
      requestId: responseRequestId,
      idempotencyReplayed,
    };
  }

  const responseText = await response.text();
  if (!responseText) {
    return {
      data: undefined as T,
      status: response.status,
      requestId: responseRequestId,
      idempotencyReplayed,
    };
  }

  const data = JSON.parse(responseText) as T;
  return {
    data,
    status: response.status,
    requestId: responseRequestId,
    idempotencyReplayed,
  };
}

export async function request<T>(
  path: string,
  options: ApiRequestOptions = {}
): Promise<T> {
  const result = await requestWithMeta<T>(path, options);
  return result.data;
}

export const apiClient = {
  request,
  requestWithMeta,
  get<T>(
    path: string,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "GET" });
  },
  post<T>(
    path: string,
    body?: unknown,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "POST", body });
  },
  patch<T>(
    path: string,
    body?: unknown,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "PATCH", body });
  },
  put<T>(
    path: string,
    body?: unknown,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "PUT", body });
  },
  delete<T = void>(
    path: string,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "DELETE" });
  },
  upload<T>(
    path: string,
    formData: FormData,
    options?: Omit<ApiRequestOptions, "method" | "body">
  ): Promise<T> {
    return request<T>(path, { ...options, method: "POST", body: formData });
  },
};
