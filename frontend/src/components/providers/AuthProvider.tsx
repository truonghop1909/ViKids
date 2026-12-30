"use client";

import {
  createContext,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { usePathname, useRouter } from "next/navigation";
import {
  AUTH_TOKEN_STORAGE_KEY,
  getStoredAccessToken,
  isApiError,
  registerUnauthorizedHandler,
  setStoredAccessToken,
} from "@/lib/api-client";
import { authApi } from "@/lib/endpoints";
import { getDefaultRouteForRole } from "@/lib/presets";
import type {
  AuthUserSummary,
  LoginRequest,
  MeResponse,
  RegisterRequest,
  Role,
} from "@/lib/types/auth";

export interface AuthContextValue {
  user: MeResponse | null;
  token: string | null;
  isAuthenticated: boolean;
  isLoading: boolean;
  login: (payload: LoginRequest) => Promise<MeResponse>;
  register: (payload: RegisterRequest) => Promise<MeResponse>;
  logout: () => Promise<void>;
  refreshMe: () => Promise<MeResponse | null>;
  getDefaultRouteForRole: (role: Role | null | undefined) => string;
}

export const AuthContext = createContext<AuthContextValue | null>(null);

function summaryToMeFallback(summary: AuthUserSummary): MeResponse {
  return {
    id: summary.id,
    username: summary.username,
    email: summary.email,
    displayName: summary.displayName,
    bio: null,
    avatarUrl: summary.avatarUrl,
    coverUrl: null,
    gradeLevel: null,
    gender: null,
    interests: [],
    role: summary.role,
    status: summary.status,
  };
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const router = useRouter();
  const pathname = usePathname();

  const [user, setUser] = useState<MeResponse | null>(null);
  const [token, setToken] = useState<string | null>(null);
  const [isLoading, setIsLoading] = useState<boolean>(true);

  const handlingUnauthorizedRef = useRef<boolean>(false);
  const pathnameRef = useRef<string>(pathname);
  pathnameRef.current = pathname;

  const clearLocalSession = useCallback(() => {
    setStoredAccessToken(null);
    setToken(null);
    setUser(null);
  }, []);

  const hydrateSessionFromToken = useCallback(
    async (candidateToken: string): Promise<MeResponse | null> => {
      try {
        const me = await authApi.getMe(candidateToken);
        // Fail-closed: tài khoản bị khóa (SUSPENDED) không được giữ phiên hoạt động (RULE-S01)
        if (me.status !== "ACTIVE") {
          clearLocalSession();
          return null;
        }
        handlingUnauthorizedRef.current = false;
        setToken(candidateToken);
        setUser(me);
        return me;
      } catch (err) {
        if (isApiError(err) && (err.status === 401 || err.status === 403)) {
          clearLocalSession();
        } else {
          // Khi mất kết nối tạm thời lúc khởi động, không tin cậy phiên chưa xác thực ở UI
          setToken(null);
          setUser(null);
        }
        return null;
      }
    },
    [clearLocalSession]
  );

  // Khởi tạo phiên thật từ Backend qua GET /api/v1/auth/me
  useEffect(() => {
    let active = true;

    async function bootstrap() {
      const storedToken = getStoredAccessToken();
      if (!storedToken) {
        if (active) {
          setToken(null);
          setUser(null);
          setIsLoading(false);
        }
        return;
      }

      try {
        const me = await authApi.getMe(storedToken);
        if (!active) return;
        if (me.status !== "ACTIVE") {
          clearLocalSession();
        } else {
          handlingUnauthorizedRef.current = false;
          setToken(storedToken);
          setUser(me);
        }
      } catch (err) {
        if (!active) return;
        if (isApiError(err) && (err.status === 401 || err.status === 403)) {
          clearLocalSession();
        } else {
          setToken(null);
          setUser(null);
        }
      } finally {
        if (active) {
          setIsLoading(false);
        }
      }
    }

    void bootstrap();
    return () => {
      active = false;
    };
  }, [clearLocalSession]);

  // Chỉ reset cờ khóa xử lý 401 khi đã điều hướng tới /login (hoặc khi thiết lập phiên mới)
  useEffect(() => {
    if (pathname === "/login") {
      handlingUnauthorizedRef.current = false;
    }
  }, [pathname]);

  // Đăng ký auto-logout khi bất kỳ API có Bearer nào trả 401 UNAUTHORIZED (JWT hết hạn/thu hồi/SUSPENDED)
  useEffect(() => {
    return registerUnauthorizedHandler(() => {
      const current = pathnameRef.current;
      if (current === "/login" || current === "/register") {
        clearLocalSession();
        return;
      }

      if (handlingUnauthorizedRef.current) {
        return;
      }
      handlingUnauthorizedRef.current = true;
      clearLocalSession();
      router.replace("/login?reason=session_expired");
    });
  }, [clearLocalSession, router]);

  // Đồng bộ đăng xuất hoặc đổi tài khoản/vai trò giữa nhiều tab trình duyệt
  useEffect(() => {
    if (typeof window === "undefined") {
      return;
    }

    const handleStorageChange = (event: StorageEvent) => {
      if (event.key !== null && event.key !== AUTH_TOKEN_STORAGE_KEY) {
        return;
      }

      const nextToken = event.newValue;
      if (!nextToken) {
        setToken(null);
        setUser(null);
        setIsLoading(false);
        return;
      }

      setIsLoading(true);
      void hydrateSessionFromToken(nextToken).finally(() => {
        setIsLoading(false);
      });
    };

    window.addEventListener("storage", handleStorageChange);
    return () => {
      window.removeEventListener("storage", handleStorageChange);
    };
  }, [hydrateSessionFromToken]);

  const establishSession = useCallback(
    async (
      accessToken: string,
      summary: AuthUserSummary
    ): Promise<MeResponse> => {
      if (summary.status !== "ACTIVE") {
        clearLocalSession();
        throw new Error("Tài khoản hiện đang tạm ngưng hoạt động.");
      }

      setStoredAccessToken(accessToken);
      setToken(accessToken);

      let me: MeResponse;
      try {
        me = await authApi.getMe(accessToken);
      } catch (err) {
        if (isApiError(err) && (err.status === 401 || err.status === 403)) {
          clearLocalSession();
          throw err;
        }
        // Giữ trải nghiệm mượt nếu /auth/me gặp lỗi mạng thoáng qua ngay sau login/register
        me = summaryToMeFallback(summary);
      }

      if (me.status !== "ACTIVE") {
        clearLocalSession();
        throw new Error("Tài khoản hiện đang tạm ngưng hoạt động.");
      }

      handlingUnauthorizedRef.current = false;
      setUser(me);
      return me;
    },
    [clearLocalSession]
  );

  const login = useCallback(
    async (payload: LoginRequest): Promise<MeResponse> => {
      const response = await authApi.login(payload);
      return establishSession(response.accessToken, response.user);
    },
    [establishSession]
  );

  const register = useCallback(
    async (payload: RegisterRequest): Promise<MeResponse> => {
      const response = await authApi.register(payload);
      return establishSession(response.accessToken, response.user);
    },
    [establishSession]
  );

  const logout = useCallback(async (): Promise<void> => {
    const activeToken = token ?? getStoredAccessToken();
    if (activeToken) {
      try {
        // Best-effort gọi /auth/logout để thu hồi JWT vào blacklist (và tự OFF_DUTY nếu là MODERATOR)
        await authApi.logout(activeToken);
      } catch {
        // Vẫn tiếp tục dọn sạch phiên cục bộ nếu token đã hết hạn hoặc mất mạng
      }
    }
    clearLocalSession();
    router.replace("/login");
  }, [clearLocalSession, router, token]);

  const refreshMe = useCallback(async (): Promise<MeResponse | null> => {
    const activeToken = token ?? getStoredAccessToken();
    if (!activeToken) {
      clearLocalSession();
      return null;
    }
    return hydrateSessionFromToken(activeToken);
  }, [clearLocalSession, hydrateSessionFromToken, token]);

  const value = useMemo<AuthContextValue>(
    () => ({
      user,
      token,
      isAuthenticated: Boolean(token && user),
      isLoading,
      login,
      register,
      logout,
      refreshMe,
      getDefaultRouteForRole,
    }),
    [user, token, isLoading, login, register, logout, refreshMe]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
