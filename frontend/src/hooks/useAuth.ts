"use client";

import { useContext } from "react";
import {
  AuthContext,
  type AuthContextValue,
} from "@/components/providers/AuthProvider";

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error("useAuth chỉ được sử dụng bên trong AuthProvider.");
  }
  return context;
}
